package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalskyblock.currency.Cost;
import com.mystipixel.royalskyblock.world.IslandWorldRules;
import com.mystipixel.royalskyblock.world.IslandWorldService;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * One Garden world per player and profile, created on first visit. "Owner" here is the Garden's id: which player
 * and profile that is, {@link GardenOwners} knows. Worlds come from RoyalSkyblock's name-based
 * {@link IslandWorldService}, so this gets ASP-backed worlds and save-on-shutdown without
 * importing an ASP type; {@link GardenUnloader} unloads empty ones. The world is named after the Garden's id.
 */
public final class GardenWorlds {

    // Distinct from RoyalSkyblock's island_ so the two never collide in a shared data source.
    private static final String PREFIX = "garden_";

    private final Plugin plugin;
    private final GardenConfig config;
    private final IslandWorldService worlds;
    private final GardenStore store;
    private final PresetLibrary presets;
    private final BuildQueue queue;
    private final Logger logger;

    // Opens in flight, so two requests for the same Garden share one load or one creation.
    private final Map<UUID, CompletableFuture<World>> opening = new ConcurrentHashMap<>();
    private BooleanSupplier backendReady = () -> true;

    // saves and unloads the unloader has in flight, by world name: an open or a reset waits for them
    private final Map<String, CompletableFuture<Void>> busy = new ConcurrentHashMap<>();

    // told whenever a Garden opens, so the unloader restarts its clock
    private Consumer<String> onOpened = name -> { };

    // owners whose state a placeholder asked for off the main thread, waiting for the main thread to read it
    private final java.util.Set<UUID> loadingForPeek = ConcurrentHashMap.newKeySet();

    private Consumer<UUID> onForget = owner -> { };
    // when Gardens are in a database other servers may share; null for files
    private GardenHolds holds;
    private Consumer<UUID> onOwed = owner -> { };

    // work waiting for the main thread; a host reload cancels tasks, and one lost here would hang its future
    private final java.util.Queue<Runnable> forMain = new java.util.concurrent.ConcurrentLinkedQueue<>();
    // file and world-store work, on a thread of our own for the same reason
    private final java.util.concurrent.ExecutorService io = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "RoyalGarden-Archive");
        thread.setDaemon(true);
        return thread;
    });

    // Run on every Garden once it is prepared; this is how Sam gets to the desk.
    private Consumer<World> onPrepared = world -> { };

    public GardenWorlds(Plugin plugin, GardenConfig config, IslandWorldService worlds, GardenStore store,
                        PresetLibrary presets, BuildQueue queue, Logger logger) {
        this.plugin = plugin;
        this.config = config;
        this.worlds = worlds;
        this.store = store;
        this.presets = presets;
        this.queue = queue;
        this.logger = logger;
        queue.setSaver(this::saveWorld);
    }

    /** Gardens are in a database: one must be this server's before it is opened. */
    public void setHolds(GardenHolds holds) {
        this.holds = holds;
    }

    /** See {@link GardenStore#mayPay}: ask before taking or giving anything for a Garden. */
    public boolean mayPay(UUID owner) {
        return store.mayPay(owner);
    }

    /** See {@link GardenStore#saveAgain}. */
    public void saveAgain() {
        store.saveAgain();
    }

    /** Drops a Garden's cached state, whoever is on it. */
    public void drop(UUID owner) {
        store.unload(owner);
    }

    /** Whether its world is loaded, or a save or unload of it still running. */
    public boolean hasWorld(UUID owner) {
        return isLoaded(owner) || isBusy(worldName(owner));
    }

    /**
     * Sends everyone out of a Garden and unloads it now. Does nothing while it is being opened, saved or unloaded;
     * ask again then.
     */
    public void close(UUID owner, boolean save, Location evacuateTo) {
        String name = worldName(owner);
        World world = Bukkit.getWorld(name);
        if (world == null || opening.containsKey(owner) || isBusy(name)) {
            return;
        }
        queue.cancel(name);                            // rebuilds stay pending and go on after the next load
        for (Player player : world.getPlayers()) {
            if (player.isDead()) {
                player.spigot().respawn();             // can't be moved from the death screen
            }
            player.leaveVehicle();
            player.teleport(evacuateTo);
        }
        track(name, worlds.unloadIsland(name, save).whenComplete((ignored, error) -> {
            if (error != null) {
                logger.warning("Could not close Garden '" + name + "': " + error.getMessage() + "; trying again.");
            }
            if (holds != null) {
                holds.onMain(() -> holds.releaseUnused(owner));      // another server may be waiting for it
            }
        }));
    }

    /** Saves a loaded Garden's world, after any save still running, where opens and resets can wait for it. */
    public void saveWorld(String name) {
        track(name, idle(name).thenCompose(ignored -> worlds.saveIsland(name)).whenComplete((ignored, error) -> {
            if (error != null) {
                logger.warning("Could not save Garden '" + name + "': " + error.getMessage());
            }
        }));
    }

    /** Whether anything was ever saved or built for this Garden; unlike {@link #hasGarden}, not just looked at. */
    public boolean isInUse(UUID owner) {
        return store.isSaved(owner) || isLoaded(owner) || isOpening(owner);
    }

    /** Told a Garden's id once its world has unloaded and its owner is not on it, so caches can let go of it. */
    public void onForget(Consumer<UUID> action) {
        this.onForget = action == null ? owner -> { } : action;
    }

    /** Told a player's Garden id when they are owed for a rebuild that failed. */
    public void onOwed(Consumer<UUID> action) {
        this.onOwed = action == null ? owner -> { } : action;
    }

    public PresetLibrary presets() {
        return presets;
    }

    /** Whether an open of this owner's Garden is in flight. */
    public boolean isOpening(UUID owner) {
        return opening.containsKey(owner);
    }

    /** Told the world name each time a Garden is opened. */
    public void onOpened(Consumer<String> action) {
        this.onOpened = action == null ? name -> { } : action;
    }

    /** A save or unload of {@code name} that opens and resets must wait for. */
    public void track(String name, CompletableFuture<?> work) {
        CompletableFuture<Void> done = work.handle((ignored, error) -> null);
        busy.put(name, done);
        done.whenComplete((ignored, error) -> busy.remove(name, done));
    }

    /** Whether a tracked save or unload of {@code name} is still running. */
    public boolean isBusy(String name) {
        CompletableFuture<Void> work = busy.get(name);
        return work != null && !work.isDone();
    }

    // completes (on the main thread) once nothing tracked is running on the world
    private CompletableFuture<Void> idle(String name) {
        CompletableFuture<Void> work = busy.get(name);
        if (work == null || work.isDone()) {
            return CompletableFuture.completedFuture(null);
        }
        return work.thenCompose(ignored -> onMain(() -> null));
    }

    /** Run on every Garden after {@link #prepare}. */
    public void onPrepared(Consumer<World> action) {
        this.onPrepared = action == null ? world -> { } : action;
    }

    public static String worldName(UUID owner) {
        return PREFIX + owner;
    }

    public static boolean isGarden(World world) {
        return world != null && world.getName().startsWith(PREFIX);
    }

    /** Null if it is not a Garden. */
    public static UUID ownerOf(World world) {
        return world == null ? null : idOf(world.getName());
    }

    /** The Garden id in a world's name, or null if it is not a Garden's. */
    public static UUID idOf(String worldName) {
        if (!worldName.startsWith(PREFIX)) {
            return null;
        }
        try {
            return UUID.fromString(worldName.substring(PREFIX.length()));
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }

    /** A generated plot rather than a captured one. */
    public static boolean isBuiltIn(String id) {
        return id == null
                || id.equalsIgnoreCase(GardenBuilder.Base.FLAT.name())
                || id.equalsIgnoreCase(GardenBuilder.Base.BEDROCK.name());
    }

    private static String label(String id) {
        return id == null ? "flat" : id.toLowerCase(Locale.ROOT);
    }

    /** Null if it is not a Garden. */
    public GardenState stateOf(World world) {
        UUID owner = ownerOf(world);
        return owner == null ? null : store.get(owner);
    }

    public GardenState state(UUID owner) {
        return store.get(owner);
    }

    /** See {@link GardenStore#summary}. */
    public GardenStore.Summary summary(UUID owner) {
        return store.summary(owner);
    }

    /**
     * For placeholders, which scoreboard plugins may resolve off the main thread: the cached state, else read
     * on the main thread (now when already on it, or on the next tick, returning null meanwhile).
     */
    public GardenState peekState(UUID owner) {
        GardenState cached = store.peek(owner);
        if (cached != null) {
            return cached;
        }
        if (!store.ready(owner)) {
            return store.view(owner);
        }
        if (Bukkit.isPrimaryThread()) {
            return store.get(owner);
        }
        if (plugin.isEnabled() && loadingForPeek.add(owner)) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                loadingForPeek.remove(owner);
                if (GardenOwners.onlineOwner(owner) != null) {
                    store.get(owner);
                }
            });
        }
        return null;
    }

    /** Drop an owner's cached state when their Garden is not loaded, e.g. once they leave. Main thread. */
    public void forget(UUID owner) {
        if (!isLoaded(owner) && !opening.containsKey(owner)) {
            store.unload(owner);
            if (GardenOwners.onlineOwner(owner) == null) {
                onForget.accept(owner);
            }
        }
    }

    /** For a state changed from outside (admin commands). Returns false if it could not be written. */
    public boolean save(GardenState state) {
        return store.save(state);
    }

    /** Saved on the writer thread; for changes nothing was paid for. */
    public void saveLater(GardenState state) {
        store.saveLater(state);
    }

    /**
     * Records and persists the unlock. Nothing is generated: every plot is built with the Garden, so this
     * only changes where the player may go. Returns false if it was not a legal purchase, or if it could
     * not be written to disk, in which case it is undone so memory and disk agree.
     */
    public boolean unlock(UUID owner, int px, int pz) {
        GardenState state = store.get(owner);
        if (!state.unlock(px, pz)) {
            return false;
        }
        if (!store.save(state)) {
            state.lock(px, pz);                      // puts any debris back as overgrowth, as before the unlock
            return false;
        }
        return true;
    }

    /** So looking at a Garden does not create it. */
    public boolean hasGarden(UUID owner) {
        return store.exists(owner) || worlds.isLoaded(worldName(owner));
    }

    public boolean isLoaded(UUID owner) {
        return worlds.isLoaded(worldName(owner));
    }

    /** Nothing already built changes; applying a preset is a separate, destructive act. */
    public PlotTemplate capture(World world, int px, int pz, String id) throws IOException {
        PlotTemplate captured = PlotTemplate.capture(world, px, pz, config.maxTemplateHeight());
        presets.save(id, captured);
        logger.info("Captured plot " + GardenLayout.plotName(px, pz) + " as preset '" + id + "' ("
                + captured.height() + " layers).");
        return captured;
    }

    public boolean isBuilding(World world, int px, int pz) {
        return queue.isBuilding(world.getName(), px, pz);
    }

    /**
     * Rebuilds one plot from a preset, or from {@code flat} / {@code bedrock}, overwriting it completely.
     * Recorded as pending first, so a rebuild cut short by an unload resumes in {@link #prepare}.
     *
     * @param paced whether to take the slow, visible pace ({@code generation.paste-ticks-per-row})
     * @return false if the plot is already being written, or the preset could not be read
     */
    public boolean rebuild(World world, int px, int pz, String id, boolean paced) {
        return rebuild(world, px, pz, id, paced, null);
    }

    /**
     * As {@link #rebuild(World, int, int, String, boolean)}, recording what was paid for it: if the build fails,
     * or can never be resumed after an unload or restart, that is owed back (see {@link GardenState#owed}).
     */
    public boolean rebuild(World world, int px, int pz, String id, boolean paced, Cost paid) {
        if (queue.isBuilding(world.getName(), px, pz)) {
            // A second paste over a plot already being written would interleave rows with the first.
            return false;
        }
        GardenBuilder.Base base = GardenBuilder.Base.BEDROCK.name().equalsIgnoreCase(id)
                ? GardenBuilder.Base.BEDROCK
                : GardenBuilder.Base.FLAT;
        PlotTemplate preset = null;
        if (!isBuiltIn(id)) {
            preset = presets.get(id);
            if (preset == null) {
                return false;
            }
        }
        String label = label(id);
        UUID owner = ownerOf(world);
        if (owner != null) {
            GardenState state = store.get(owner);
            state.setPending(px, pz, label);
            if (paid != null) {
                state.setPaid(px, pz, new GardenState.Owed(GardenOwners.profileOf(owner), paid));
            }
            if (!store.save(state) && paid != null) {
                state.setPending(px, pz, null);
                state.setPaid(px, pz, null);
                return false;                          // what was paid for must outlive a crash
            }
        }
        logger.info("Garden '" + world.getName() + "': applying '" + label + "' to plot "
                + GardenLayout.plotName(px, pz) + ".");
        queue.submit(new BuildQueue.Job(world.getName(), px, pz, preset, base, palette(), pasteRules(),
                true, GardenBuilder.ceiling(config.maxTemplateHeight()),
                paced ? config.pasteTicksPerRow() : 0L,
                outcome -> {
                    if (owner == null || outcome == BuildQueue.Outcome.UNLOADED
                            || outcome == BuildQueue.Outcome.CANCELLED) {
                        return;                      // stays pending; resumed on the next load, unless reset
                    }
                    GardenState now = store.get(owner);
                    now.setPending(px, pz, null);
                    boolean owes = outcome == BuildQueue.Outcome.FAILED && now.owePaid(px, pz);
                    if (outcome == BuildQueue.Outcome.DONE) {
                        now.setPaid(px, pz, null);
                        now.setPresetOn(px, pz, label);
                        now.forgetDebris(px, pz);   // a rebuild clears everything above the ground
                    }
                    store.save(now);
                    if (owes) {
                        onOwed.accept(owner);
                    }
                }));
        return true;
    }

    private GardenBuilder.Palette palette() {
        return new GardenBuilder.Palette(config.surface(), config.rim(), config.subsoil(), config.floor());
    }

    private PlotTemplate.PasteRules pasteRules() {
        return new PlotTemplate.PasteRules(config.resetCropAge(), config.neverPaste());
    }

    /**
     * A player's Garden, built on first request. Completes <b>on the main thread</b> with a prepared world,
     * unlike the host service, so callers can teleport straight in. Concurrent opens of the same Garden
     * share one future, so a double-click cannot create it twice.
     */
    public CompletableFuture<World> open(UUID owner) {
        CompletableFuture<World> result = new CompletableFuture<>();
        CompletableFuture<World> inFlight = opening.putIfAbsent(owner, result);
        if (inFlight != null) {
            return inFlight;
        }
        String name = worldName(owner);
        try {
            if (!backendReady.getAsBoolean()) {
                throw new IllegalStateException("the host's world backend is not ready");
            }
            // an unload in flight would pull the world out from under us; once it is done, load reads its save
            (holds == null ? idle(name) : holds.require(owner).thenCompose(ignored -> idle(name)))
                    .thenCompose(ignored -> load(name))
                    .thenCompose(world -> {
                        if (world != null) {
                            return CompletableFuture.completedFuture(world);
                        }
                        if (holds != null && holds.records().hadWorld(owner)) {
                            // an empty Garden in its place would soon be saved over whatever went wrong
                            throw new IllegalStateException("its world '" + name + "' is not in the world storage."
                                    + " If world.slime-data-source was changed, copy the worlds with /is admin worlds"
                                    + " copy; to give the player a new Garden, use /garden reset <player> world");
                        }
                        return create(name);
                    })
                    .thenCompose(world -> onMain(() -> {
                        if (holds != null) {
                            if (!holds.records().ready(owner)) {
                                track(name, worlds.unloadIsland(name, false));
                                throw new IllegalStateException("another server took the Garden while it was opened");
                            }
                            holds.records().worldSaved(owner);
                        }
                        prepare(world);
                        return world;
                    }))
                    .whenComplete((world, error) -> {
                        opening.remove(owner, result);
                        try {
                            onOpened.accept(name);
                        } finally {
                            if (error != null) {
                                result.completeExceptionally(error);
                            } else {
                                result.complete(world);
                            }
                        }
                    });
        } catch (Throwable failed) {
            // Thrown before the chain could take over: without this the entry would stay in opening and every
            // later /garden would get the same future, which never completes, until a restart.
            opening.remove(owner, result);
            result.completeExceptionally(failed);
        }
        return result;
    }

    /** Whether the host can load and store worlds yet. */
    public boolean backendReady() {
        return backendReady.getAsBoolean();
    }

    /** Checked before each open, so a Garden is not opened against a world backend that failed to start. */
    public void setBackendReady(BooleanSupplier ready) {
        this.backendReady = ready == null ? () -> true : ready;
    }

    // Completes with null if there is no Garden yet. The host has no exists() call, so absence is read
    // from loadIsland's failure by exception class name, to avoid compiling against the ASP API.
    private CompletableFuture<World> load(String name) {
        return worlds.loadIsland(name)
                .handle((world, error) -> {
                    if (error == null) {
                        return CompletableFuture.completedFuture(world);
                    }
                    if (isUnknownWorld(error)) {
                        return CompletableFuture.<World>completedFuture(null);
                    }
                    return CompletableFuture.<World>failedFuture(error);
                })
                .thenCompose(future -> future);
    }

    // Builds the centre plot and persists the world before handing it back.
    private CompletableFuture<World> create(String name) {
        logger.info("Creating Garden world '" + name + "'.");
        return worlds.createIsland(name)
                .thenCompose(this::buildCentre)
                .thenCompose(world -> onMain(() -> {
                    long started = System.nanoTime();
                    Farmhouse.current().build(world, logger);
                    UUID owner = ownerOf(world);
                    if (owner != null) {
                        // A new world has no old walls to clear; recording that saves the first prepare a board-wide walk.
                        GardenState state = store.get(owner);
                        state.setLegacyWallsCleared(true);
                        state.setBarnVersion(GardenBuilder.BARN_VERSION);
                        state.setFarmhouse(Farmhouse.current().id());
                        store.save(state);
                    }
                    logger.info("Built Garden '" + name + "' in "
                            + (System.nanoTime() - started) / 1_000_000 + "ms.");
                    return world;
                }))
                // Persist before returning: a crash before the first save would leave an empty world that loads as
                // finished.
                .thenCompose(world -> worlds.saveIsland(name).thenApply(ignored -> world));
    }

    // The centre plot's ground through the build queue, so Gardens created together share the per-tick budget.
    // Completes once it is down, so nobody is sent into the world before there is ground to stand on.
    private CompletableFuture<World> buildCentre(World world) {
        CompletableFuture<World> built = new CompletableFuture<>();
        onMain(() -> {
            int centre = GardenLayout.centre();
            queue.submit(new BuildQueue.Job(world.getName(), centre, centre, null, GardenBuilder.Base.FLAT,
                    palette(), pasteRules(), false, 0, 0L, outcome -> {
                        if (outcome == BuildQueue.Outcome.DONE) {
                            built.complete(world);
                        } else {
                            built.completeExceptionally(new IllegalStateException(
                                    "the centre plot of " + world.getName() + " was not built: " + outcome));
                        }
                    }));
            return null;
        }).exceptionally(error -> {
            built.completeExceptionally(error);
            return null;
        });
        return built;
    }

    /**
     * Settings a Garden should always have, applied on every load. Idempotent: world properties come from
     * the host's island config, so anything the Garden needs differently is re-asserted here.
     */
    public void prepare(World world) {
        applyRules(world);
        world.setSpawnLocation(GardenBuilder.spawn(world));

        GardenState state = stateOf(world);
        if (state != null && !state.legacyWallsCleared() && !state.readOnly()) {
            if (config.clearLegacyWalls()) {
                GardenBuilder.clearLegacyWalls(world);
            }
            state.setLegacyWallsCleared(true);
            store.save(state);
        }

        if (state != null && !state.readOnly() && state.hasDebris() && state.debrisTypes().isEmpty()) {
            rememberDebris(state);                    // grown before the types were recorded
            store.save(state);
        }

        refreshFarmhouse(world, state);

        sync(world);
        resumePending(world, state);
        onPrepared.accept(world);
    }

    // An older built-in barn is renovated in place. Any other change (schematic added, changed or removed)
    // clears and rebuilds the farmhouse plot, which is read-only to players, so nothing of theirs is lost.
    private void refreshFarmhouse(World world, GardenState state) {
        if (state == null || state.readOnly()) {
            return;
        }
        String want = Farmhouse.current().id();
        String have = state.farmhouse();
        if (want.equals(have)) {
            return;
        }
        if (want.startsWith("generated-") && have.startsWith("generated-")) {
            GardenBuilder.renovate(world, state.barnVersion());
            logger.info("Garden '" + world.getName() + "': renovated the barn from version "
                    + state.barnVersion() + " to " + GardenBuilder.BARN_VERSION + ".");
            state.setBarnVersion(GardenBuilder.BARN_VERSION);
            state.setFarmhouse(want);
            store.save(state);
            return;
        }
        int centre = GardenLayout.centre();
        if (queue.isBuilding(world.getName(), centre, centre)) {
            return;                                   // already being rebuilt
        }
        logger.info("Garden '" + world.getName() + "': rebuilding the farmhouse plot (" + have + " -> " + want + ").");
        int ceiling = Math.max(GardenBuilder.ceiling(config.maxTemplateHeight()), Farmhouse.current().top() + 8);
        queue.submit(new BuildQueue.Job(world.getName(), centre, centre, null, GardenBuilder.Base.FLAT, palette(),
                pasteRules(), true, ceiling, 0L, outcome -> {
                    if (outcome != BuildQueue.Outcome.DONE) {
                        return;                       // not recorded, so the next load tries again
                    }
                    Farmhouse farmhouse = Farmhouse.current();
                    farmhouse.build(world, logger);
                    GardenState now = stateOf(world);
                    if (now != null) {
                        now.setFarmhouse(farmhouse.id());
                        store.save(now);
                    }
                    for (Player player : world.getPlayers()) {
                        if (GardenLayout.isCentre(GardenLayout.plotAt(player.getLocation().getBlockX()),
                                GardenLayout.plotAt(player.getLocation().getBlockZ()))) {
                            player.teleport(GardenBuilder.spawn(world));   // not left inside a new wall
                        }
                    }
                    onPrepared.accept(world);          // Sam, the Composter and visitors to their new spots
                }));
    }

    /** Sam, the Composter and the visitors back to their spots in every loaded Garden, after a spot moved. */
    public void refreshSpots() {
        for (World world : Bukkit.getWorlds()) {
            if (isGarden(world)) {
                world.setSpawnLocation(GardenBuilder.spawn(world));
                onPrepared.accept(world);
            }
        }
    }

    /** {@link #refreshFarmhouse} for every loaded Garden, after a reload changed the farmhouse. */
    public void refreshFarmhouses() {
        for (World world : Bukkit.getWorlds()) {
            if (isGarden(world)) {
                refreshFarmhouse(world, stateOf(world));
            }
        }
    }

    /** Border, difficulty and gamerules, from {@code world:} in the config. */
    public void applyRules(World world) {
        WorldBorder border = world.getWorldBorder();
        border.setCenter(0.0, 0.0);
        border.setSize(GardenLayout.span());
        border.setWarningDistance((int) config.borderWarningDistance());
        border.setDamageAmount(config.borderDamageAmount());
        border.setDamageBuffer(config.borderDamageBuffer());

        world.setDifficulty(config.difficulty());
        ConfigurationSection rules = config.gamerules();
        if (rules != null) {
            for (String key : rules.getKeys(false)) {
                applyGameRule(world, key, rules);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void applyGameRule(World world, String key, ConfigurationSection rules) {
        // The host's resolver: it accepts both 26.2 ids and the classic camelCase names.
        GameRule<?> rule = IslandWorldRules.resolveRule(GameRuleAliases.id(key));
        if (rule == null) {
            rule = IslandWorldRules.resolveRule(key);
        }
        if (rule == null) {
            logger.warning("world.gamerules: unknown gamerule '" + key + "'; skipped.");
            return;
        }
        try {
            if (rule.getType() == Boolean.class) {
                world.setGameRule((GameRule<Boolean>) rule, rules.getBoolean(key));
            } else if (rule.getType() == Integer.class) {
                int value = GameRuleAliases.isFireTick(key) && rules.isBoolean(key)
                        ? GameRuleAliases.fireTickRadius(rules.getBoolean(key)) : rules.getInt(key);
                world.setGameRule((GameRule<Integer>) rule, value);
            }
        } catch (RuntimeException rejected) {
            logger.warning("world.gamerules: could not set '" + key + "': " + rejected.getMessage());
        }
    }

    /**
     * Removes vanilla mobs as each chunk's entities load (older Gardens saved some into the slime file).
     * Called from {@code EntitiesLoadEvent}, since Paper loads entities after blocks. A {@code Mob} with an
     * empty persistent data container is vanilla; Sam and EcoMobs tag theirs. Non-mobs are left alone.
     */
    public void sweepMobs(World world, Iterable<Entity> entities) {
        if (!config.sweepVanillaMobs()) {
            return;
        }
        int removed = 0;
        for (Entity entity : entities) {
            if (entity instanceof Mob mob && mob.getPersistentDataContainer().isEmpty()) {
                mob.remove();
                removed++;
            }
        }
        if (removed > 0) {
            logger.info("Garden '" + world.getName() + "': removed " + removed + " vanilla mob(s).");
        }
    }

    /**
     * Generates every plot, locked or not, so the board never shows holes. Plots already queued are skipped,
     * so reopening a Garden mid-generation does not double the work.
     */
    public void sync(World world) {
        PlotTemplate fill = presets.defaultPreset();
        int queued = 0;
        for (int px = 0; px < GardenLayout.grid(); px++) {
            for (int pz = 0; pz < GardenLayout.grid(); pz++) {
                if (queue.isBuilding(world.getName(), px, pz)) {
                    continue;
                }
                int firstRow = GardenBuilder.firstMissingRow(world, px, pz);
                if (firstRow >= GardenLayout.plotSize()) {
                    continue;
                }
                // The farmhouse plot is never templated: stamping a farm over it would delete the barn,
                // the desk and Sam.
                PlotTemplate preset = GardenLayout.isCentre(px, pz) ? null : fill;
                queue.submit(new BuildQueue.Job(world.getName(), px, pz, preset, GardenBuilder.Base.FLAT,
                        palette(), pasteRules(), false, GardenBuilder.ceiling(config.maxTemplateHeight()),
                        0L, null).from(firstRow));
                queued++;
            }
        }
        if (queued > 0) {
            logger.info("Garden '" + world.getName() + "': generating " + queued + " plot(s).");
        }
        overgrow(world);
    }

    private void rememberDebris(GardenState state) {
        for (org.bukkit.Material material : config.clearing().materials()) {
            state.debrisTypes().add(material.name());
        }
    }

    // Grows debris on every locked plot that has none yet. Never on bought plots. Writes only into air, so
    // it can queue behind the job generating the same plot's ground.
    private void overgrow(World world) {
        Overgrowth.Settings settings = config.clearing();
        UUID owner = ownerOf(world);
        GardenState state = owner == null ? null : store.get(owner);
        if (!settings.enabled() || state == null || state.readOnly()) {
            return;
        }
        int queued = 0;
        for (int px = 0; px < GardenLayout.grid(); px++) {
            for (int pz = 0; pz < GardenLayout.grid(); pz++) {
                if (GardenLayout.isCentre(px, pz) || state.isUnlocked(px, pz) || state.isOvergrown(px, pz)
                        || queue.isGrowing(world.getName(), px, pz)) {
                    continue;
                }
                Overgrowth.Plan plan = Overgrowth.plan(Overgrowth.seed(owner, px, pz), GardenLayout.plotSize(),
                        GardenLayout.groundY(), settings);
                int plotX = px;
                int plotZ = pz;
                queue.submit(new BuildQueue.Job(world.getName(), px, pz, plan, outcome -> {
                    if (outcome != BuildQueue.Outcome.DONE) {
                        return;                     // not recorded, so the next load grows it again
                    }
                    GardenState now = store.get(owner);
                    now.setOvergrowth(plotX, plotZ, plan.present());
                    rememberDebris(now);
                    store.save(now);
                }));
                queued++;
            }
        }
        if (queued > 0) {
            logger.info("Garden '" + world.getName() + "': growing debris on " + queued + " locked plot(s).");
        }
    }

    // Restart rebuilds that were cut short by the world unloading.
    private void resumePending(World world, GardenState state) {
        if (state == null || state.readOnly()) {
            return;
        }
        for (Map.Entry<int[], String> entry : state.pending().entrySet()) {
            int[] plot = entry.getKey();
            if (queue.isBuilding(world.getName(), plot[0], plot[1])) {
                continue;
            }
            if (!rebuild(world, plot[0], plot[1], entry.getValue(), false)) {
                logger.warning("Garden '" + world.getName() + "': could not resume '" + entry.getValue()
                        + "' on plot " + GardenLayout.plotName(plot[0], plot[1]) + "; leaving it as it is.");
                state.setPending(plot[0], plot[1], null);
                boolean owes = state.owePaid(plot[0], plot[1]);
                store.save(state);
                if (owes) {
                    onOwed.accept(state.owner());
                }
            }
        }
    }

    /**
     * Forgets a Garden's unlocks and presets. With {@code wipeWorld}, occupants go to {@code evacuateTo},
     * queued builds are dropped and the world is deleted, so the next {@code /garden} builds a new one.
     */
    public CompletableFuture<Void> reset(UUID owner, boolean wipeWorld, Location evacuateTo) {
        String name = worldName(owner);
        if (wipeWorld) {
            queue.cancel(name);                        // fails an open that is still building the centre plot
            CompletableFuture<World> inFlight = opening.get(owner);
            if (inFlight != null) {
                return afterOpen(inFlight, () -> reset(owner, true, evacuateTo));
            }
        }
        List<GardenState.Owed> owed = store.get(owner).everythingOwed();
        store.reset(owner);
        if (!owed.isEmpty()) {                         // money is not part of what a reset takes away
            GardenState fresh = store.get(owner);
            fresh.setOwed(owed);
            store.save(fresh);
            onOwed.accept(owner);
        }
        if (!wipeWorld) {
            return CompletableFuture.completedFuture(null);
        }
        World world = Bukkit.getWorld(name);
        if (world != null) {
            for (Player player : world.getPlayers()) {
                player.teleport(evacuateTo);
            }
        }
        // a save still landing after the delete would bring the old world back
        CompletableFuture<Void> work = idle(name)
                .thenCompose(ignored -> worlds.isLoaded(name)
                        ? worlds.unloadIsland(name, false)
                        : CompletableFuture.completedFuture(null))
                .thenCompose(ignored -> holds == null ? CompletableFuture.completedFuture(null)
                        : holds.records().worldGoing(owner))
                .thenCompose(ignored -> deleteStored(name));
        track(name, work);
        return work;
    }

    // Runs next on the main thread once an open has finished, however it went.
    private CompletableFuture<Void> afterOpen(CompletableFuture<World> open, Supplier<CompletableFuture<Void>> next) {
        return open.handle((world, error) -> null)
                .thenCompose(ignored -> onMain(() -> null))
                .thenCompose(ignored -> next.get());
    }

    /**
     * Deletes a Garden for good: occupants go to {@code evacuateTo}, the world is saved and unloaded, then
     * {@code archive} runs off the main thread (it copies the Garden and removes its files), and the world is
     * deleted last. If {@code archive} fails nothing has been deleted. An open waits until this is done.
     */
    public CompletableFuture<Void> delete(UUID owner, Location evacuateTo, IoAction archive) {
        String name = worldName(owner);
        CompletableFuture<World> inFlight = opening.get(owner);
        if (inFlight != null) {
            // an admin is on the way in: let the open finish, then take it down
            return afterOpen(inFlight, () -> delete(owner, evacuateTo, archive));
        }
        queue.cancel(name);
        World world = Bukkit.getWorld(name);
        if (world != null) {
            for (Player player : world.getPlayers()) {
                player.teleport(evacuateTo);
            }
        }
        CompletableFuture<Void> work = idle(name)
                .thenCompose(ignored -> worlds.isLoaded(name)
                        ? worlds.unloadIsland(name, true)
                        : CompletableFuture.completedFuture(null))
                .thenCompose(ignored -> onMain(() -> {
                    store.unload(owner);
                    return null;
                }))
                .thenCompose(ignored -> async(archive))
                .thenCompose(ignored -> deleteStored(name));
        track(name, work);
        return work;
    }

    // Not having it is as good as deleted.
    private CompletableFuture<Void> deleteStored(String name) {
        return worlds.deleteIsland(name)
                .handle((done, error) -> error == null || isUnknownWorld(error)
                        ? CompletableFuture.<Void>completedFuture(null)
                        : CompletableFuture.<Void>failedFuture(error))
                .thenCompose(future -> future);
    }

    /** Something that blocks on files or the world store. */
    public interface IoAction {
        void run() throws Exception;
    }

    /** Runs {@code action} off the main thread. */
    public CompletableFuture<Void> async(IoAction action) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        io.execute(() -> {
            try {
                action.run();
                done.complete(null);
            } catch (Throwable failed) {
                done.completeExceptionally(failed);
            }
        });
        return done;
    }

    // Walks an async failure's cause chain looking for ASP's "no such world" signal.
    private static boolean isUnknownWorld(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t.getClass().getSimpleName().equals("UnknownWorldException")) {
                return true;
            }
            if (t.getCause() == t) {
                break;                       // self-referential cause; stop rather than spin
            }
        }
        return false;
    }

    // Completes the returned future on the main thread.
    private <T> CompletableFuture<T> onMain(Supplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                future.complete(supplier.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        };
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            forMain.add(task);
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, this::drainMain);
            }
        }
        return future;
    }

    private void drainMain() {
        for (Runnable task = forMain.poll(); task != null; task = forMain.poll()) {
            task.run();
        }
    }

    /** After a host reload, which cancels every task of the host's, ours included. Main thread. */
    public void resume() {
        drainMain();
    }

    /** Lets file work under way finish on its own thread; nothing new is taken. */
    public void shutdown() {
        io.shutdown();
    }
}
