package com.mystipixel.royalgarden;

import com.mystipixel.royalgarden.hooks.GardenTriggers;
import com.mystipixel.royalgarden.garden.ProgressPlaceholders;
import com.mystipixel.royalgarden.garden.GardenVisits;
import com.mystipixel.royalgarden.command.CommandDesk;
import com.mystipixel.royalgarden.command.CommandGarden;
import com.mystipixel.royalgarden.command.CommandGardenIdle;
import com.mystipixel.royalgarden.composter.ComposterBlock;
import com.mystipixel.royalgarden.composter.ComposterConfig;
import com.mystipixel.royalgarden.composter.ComposterMenu;
import com.mystipixel.royalgarden.composter.ComposterService;
import com.mystipixel.royalgarden.composter.ComposterStore;
import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.garden.BuildQueue;
import com.mystipixel.royalgarden.garden.ClearingPlaceholders;
import com.mystipixel.royalgarden.garden.ClearingService;
import com.mystipixel.royalgarden.garden.CoopGardens;
import com.mystipixel.royalgarden.garden.GardenArchive;
import com.mystipixel.royalgarden.garden.GardenLayout;
import com.mystipixel.royalgarden.garden.GardenMenu;
import com.mystipixel.royalgarden.garden.GardenOwners;
import com.mystipixel.royalgarden.garden.GardenProtection;
import com.mystipixel.royalgarden.garden.GardenStore;
import com.mystipixel.royalgarden.garden.GardenWorlds;
import com.mystipixel.royalgarden.garden.PresetLibrary;
import com.mystipixel.royalgarden.garden.PresetService;
import com.mystipixel.royalgarden.garden.Purchases;
import com.mystipixel.royalgarden.garden.RewardCommands;
import com.mystipixel.royalgarden.garden.Sam;
import com.mystipixel.royalgarden.garden.UnlockService;
import com.mystipixel.royalgarden.garden.VisitorProtection;
import com.mystipixel.royalgarden.garden.YamlWriter;
import com.mystipixel.royalgarden.hooks.BazaarHook;
import com.mystipixel.royalgarden.hooks.ContestsHook;
import com.mystipixel.royalgarden.hooks.EconGuardHook;
import com.mystipixel.royalgarden.hooks.RoyalGardenExpansion;
import com.mystipixel.royalgarden.hooks.RoyalMayorsHook;
import com.mystipixel.royalgarden.level.GardenLevels;
import com.mystipixel.royalgarden.level.LevelConfig;
import com.mystipixel.royalgarden.level.LevelPlaceholders;
import com.mystipixel.royalgarden.milestone.MilestoneConfig;
import com.mystipixel.royalgarden.milestone.MilestoneListener;
import com.mystipixel.royalgarden.milestone.MilestoneMenu;
import com.mystipixel.royalgarden.milestone.MilestoneService;
import com.mystipixel.royalgarden.milestone.MilestoneStore;
import com.mystipixel.royalgarden.milestone.PlacedBlocks;
import com.mystipixel.royalgarden.pest.PestConfig;
import com.mystipixel.royalgarden.pest.PestHolders;
import com.mystipixel.royalgarden.pest.PestMenu;
import com.mystipixel.royalgarden.pest.PestService;
import com.mystipixel.royalgarden.pest.PestStore;
import com.mystipixel.royalgarden.storage.GardenRecords;
import com.mystipixel.royalgarden.garden.SharedGardens;
import com.mystipixel.royalgarden.garden.GardenHolds;
import com.mystipixel.royalgarden.garden.ServerSwitches;
import com.mystipixel.royalgarden.storage.GardenRow;
import com.mystipixel.royalgarden.storage.LocalRecords;
import com.mystipixel.royalgarden.storage.StorageMove;
import com.mystipixel.royalgarden.storage.StorageSettings;
import com.mystipixel.royalgarden.upgrade.UpgradeConfig;
import com.mystipixel.royalgarden.upgrade.UpgradeHolders;
import com.mystipixel.royalgarden.upgrade.UpgradeMenu;
import com.mystipixel.royalgarden.upgrade.UpgradeService;
import com.mystipixel.royalgarden.upgrade.UpgradeStore;
import com.mystipixel.royalgarden.visitor.PurchaseGuard;
import com.mystipixel.royalgarden.visitor.VisitorBazaar;
import com.mystipixel.royalgarden.visitor.VisitorConfig;
import com.mystipixel.royalgarden.visitor.VisitorMenu;
import com.mystipixel.royalgarden.visitor.VisitorNpcs;
import com.mystipixel.royalgarden.visitor.VisitorPlaceholders;
import com.mystipixel.royalgarden.visitor.VisitorService;
import com.mystipixel.royalgarden.visitor.VisitorStore;
import com.mystipixel.royalskyblock.RoyalSkyblockPlugin;
import com.mystipixel.royalskyblock.currency.CurrencyService;
import com.mystipixel.royalskyblock.data.Storage;
import com.mystipixel.royalskyblock.island.IslandManager;
import com.mystipixel.royalskyblock.world.IslandWorldService;
import com.willfp.eco.core.EcoPlugin;
import com.willfp.eco.core.command.impl.PluginCommand;
import com.willfp.eco.core.extensions.Extension;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.event.HandlerList;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.function.Supplier;

/**
 * The Garden, loaded as an eco extension of RoyalSkyblock so it reuses the host's worlds, storage, menus,
 * currencies and border. eco loads any jar in {@code plugins/RoyalSkyblock/extensions/} with an {@code
 * extension.yml}, and skips one without it silently. Config lives in {@code
 * plugins/RoyalSkyblock/extensions/RoyalGarden/}; the host's reload reloads it too.
 */
public final class RoyalGardenExtension extends Extension {

    private IslandManager islands;
    private IslandWorldService worlds;
    private Storage storage;
    private CurrencyService currency;

    private GardenConfig config;
    private com.mystipixel.royalgarden.garden.GardenUnloader unloader;
    private org.bukkit.scheduler.BukkitTask unloadTicker;
    private Messages messages;
    private PresetLibrary presets;
    private BuildQueue queue;
    private GardenWorlds gardens;
    private GardenMenu menu;
    private Sam sam;
    private GardenProtection protection;
    private VisitorProtection visitorProtection;
    private ClearingService clearing;
    private GardenVisits visits;
    private PluginCommand gardenCommand;
    private PluginCommand deskCommand;
    // /garden while idle: says why, does nothing else
    private PluginCommand idleCommand;
    // why start() left the Garden idle, for idleCommand; null when it started
    private String idleReason;
    private String gardenCommandName = "garden";
    private LevelConfig levelConfig;
    private MilestoneConfig milestoneConfig;
    private MilestoneStore milestoneStore;
    private MilestoneListener milestoneListener;
    private PlacedBlocks placedBlocks;
    private BukkitTask milestoneSaver;
    private BukkitTask milestoneSweeper;
    private VisitorConfig visitorConfig;
    private VisitorService visitors;
    private VisitorNpcs visitorNpcs;
    private BukkitTask visitorTicker;
    private Object expansion;
    private UpgradeConfig upgradeConfig;
    private UpgradeService upgrades;
    private UpgradeHolders upgradeHolders;
    private ComposterConfig composterConfig;
    private ComposterService composter;
    private ComposterBlock composterBlock;
    private BukkitTask composterTicker;
    private PestConfig pestConfig;
    private PestService pests;
    private PestHolders pestHolders;
    private BukkitTask pestConfiner;
    private GardenRecords records;
    // storage.type: mysql; null for files
    private SharedGardens shared;
    private BukkitTask sharedTicker;
    private org.bukkit.event.Listener serverSwitches;
    // storage.type is mysql, as this server started with it: the file may have been edited since for the next start
    private volatile boolean sharedType;
    private GardenOwners owners;
    private org.bukkit.event.Listener coopGardens;
    private org.bukkit.event.Listener purchaseGuard;
    private GardenArchive archive;
    // waits for the world backend, then runs the one-time move to a Garden per profile
    private BukkitTask profileMove;
    private volatile boolean moving;

    public RoyalGardenExtension(EcoPlugin plugin) {
        super(plugin);
    }

    /**
     * Runs inside the host's own enable, before its services exist. Keep this trivial: anything thrown here
     * disables RoyalSkyblock itself. Service resolution waits for {@link #onAfterLoad()}.
     */
    @Override
    protected void onEnable() {
        try {
            sharedType = StorageSettings.isMysql(dataDir());
        } catch (RuntimeException unknown) {
            getLogger().warning("Could not read storage.type yet: " + unknown);
        }
        getLogger().info("RoyalGarden " + getVersion() + " loaded.");
    }

    /**
     * Runs once the host has loaded. Services can still be absent (no Advanced Slime Paper leaves {@code
     * islandManager} null, and its accessors throw), so nothing here may escape: a Garden that cannot start
     * says so and leaves the server running.
     */
    @Override
    protected void onAfterLoad() {
        RoyalSkyblockPlugin host = RoyalSkyblockPlugin.Companion.get();
        if (!enabledByHost(host)) {
            getLogger().info("RoyalGarden is listed in extensions.disabled in RoyalSkyblock's config.yml, so it "
                    + "stays off.");
            return;
        }

        // The fields behind these accessors are private; the accessors are not, which is what lets this be
        // an extension without touching RoyalSkyblock.
        this.islands = resolve("island manager", host::islands);
        this.worlds = resolve("world service", host::worlds);
        this.storage = resolve("storage", host::storage);
        this.currency = resolve("currency service", host::currency);

        if (!isReady()) {
            getLogger().warning("RoyalGarden is loaded but idle: the host has no island services. "
                    + "Advanced Slime Paper is required for island worlds; on plain Paper "
                    + "RoyalSkyblock aborts before creating them.");
            registerIdleCommand("the island world backend is unavailable, see console");
            return;
        }

        getLogger().info("Host services resolved, world backend is "
                + this.worlds.getClass().getSimpleName() + ".");
        idleReason = null;
        try {
            start(host);
        } catch (Throwable failed) {
            // Throwable, not RuntimeException: a NoSuchMethodError after a host update must not escape into
            // eco's afterLoad loop, which would skip every later extension's onAfterLoad.
            getLogger().log(java.util.logging.Level.SEVERE, "RoyalGarden could not start; the host is "
                    + "unaffected.", failed);
            try {
                onDisable();                         // a partial start leaves listeners and tasks behind
            } catch (Throwable cleanup) {
                getLogger().log(java.util.logging.Level.WARNING, "Could not fully undo the failed start", cleanup);
            }
            idleReason = "it failed to start, see console";
        }
        if (idleReason != null) {
            registerIdleCommand(idleReason);
        }
    }

    // extensions.disabled in the host's config.yml. A host too old to have the check runs everything.
    private boolean enabledByHost(RoyalSkyblockPlugin host) {
        try {
            return host.extensionEnabled(getName());
        } catch (LinkageError | RuntimeException unknown) {
            return true;
        }
    }

    // So an idle Garden answers /garden with a reason rather than "Unknown command". Never opens anything.
    private void registerIdleCommand(String reason) {
        if (idleCommand != null || gardenCommand != null) {
            return;
        }
        try {
            declare(CommandGarden.PERMISSION, PermissionDefault.TRUE, "Go to your Garden.");
            PluginCommand idle = new CommandGardenIdle(getPlugin(), gardenCommandName, reason);
            idle.register();
            this.idleCommand = idle;
        } catch (Throwable failed) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not register the idle /garden command", failed);
        }
    }

    /**
     * Re-reads every config file. Reached from the host's reload and {@code /garden reload}. The board's
     * shape does not change here (see {@link GardenConfig}).
     */
    @Override
    protected void onReload() {
        reloadFiles();
    }

    private java.util.List<String> reloadFiles() {
        if (config == null) {
            if (isReady()) {
                getLogger().warning("RoyalGarden is idle because a config file could not be read at startup;"
                        + " restart the server to apply the fixed file.");
            }
            return java.util.List.of();
        }
        com.mystipixel.royalgarden.config.Durations.forgetWarnings();
        java.util.List<String> failed = new java.util.ArrayList<>();
        try {
            step(failed, "config.yml", config::reload);
            step(failed, "the farmhouse", () -> com.mystipixel.royalgarden.garden.Farmhouse.configure(dataDir(),
                    config.yaml().getConfigurationSection("farmhouse"), getLogger()));
            step(failed, "messages.yml", messages::reload);
            step(failed, "presets.yml", presets::reload);
            step(failed, "milestones.yml", milestoneConfig::reload);
            step(failed, "levels.yml", levelConfig::reload);
            step(failed, "visitors.yml", visitorConfig::reload);
            step(failed, "upgrades.yml", upgradeConfig::reload);
            step(failed, "composter.yml", composterConfig::reload);   // after milestones.yml: its crops are organic matter
            step(failed, "pests.yml", pestConfig::reload);
            step(failed, "the desk menu", menu::reload);
            step(failed, "milestone saves", this::scheduleMilestoneSaves);
            step(failed, "visitors", () -> {
                scheduleVisitorArrivals();
                visitorNpcs.syncAll();
            });
            step(failed, "crop upgrade effects", () -> {
                upgradeHolders.compile();              // after milestones.yml too: crops come from there
                UpgradeHolders.refreshAll();
            });
            step(failed, "the Composter", () -> {
                scheduleComposter();
                composterBlock.ensureAll();
            });
            step(failed, "pests", () -> {
                schedulePests();
                pestHolders.compile();                 // after milestones.yml: %blocks% and %drops% come from there
                PestHolders.refreshAll();
            });
            // a changed farmhouse rebuilds loaded Gardens now, not on next load
            step(failed, "farmhouses", gardens::refreshFarmhouses);
            step(failed, "visiting", visits::recheckAll);
        } finally {
            restartTimers();
        }
        java.util.List<String> broken = new java.util.ArrayList<>();
        for (Object file : new Object[]{config, messages, milestoneConfig, levelConfig, visitorConfig, upgradeConfig,
                composterConfig, pestConfig}) {
            if (file instanceof com.mystipixel.royalgarden.config.YamlFile yaml && yaml.isBroken()) {
                broken.add(yaml.fileName());
            }
        }
        if (presets.isBroken()) {
            broken.add("presets.yml");
        }
        if (!failed.isEmpty()) {
            getLogger().warning("Reloaded, but not all of it: " + String.join(", ", failed) + " (see above).");
        }
        if (broken.isEmpty()) {
            getLogger().info("Reloaded config.yml, messages.yml, presets.yml, milestones.yml, levels.yml, "
                    + "visitors.yml, upgrades.yml, composter.yml and pests.yml.");
        } else {
            getLogger().warning("Reloaded, but " + String.join(", ", broken) + " could not be read: the last good"
                    + " copy of each stays in use until it is fixed (see the errors above).");
        }
        return broken;
    }

    // One part that fails must not stop the ones after it, nor the host's other extensions.
    private void step(java.util.List<String> failed, String what, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | LinkageError error) {
            failed.add(what);
            getLogger().log(java.util.logging.Level.SEVERE, "Reloading " + what + " failed", error);
        }
    }

    // A host reload cancels every task the host owns, ours included; start again the ones not rescheduled above.
    private void restartTimers() {
        if (milestoneListener != null && (milestoneSweeper == null || milestoneSweeper.isCancelled())) {
            milestoneSweeper = Bukkit.getScheduler().runTaskTimer(getPlugin(), milestoneListener::clearStale, 20L, 20L);
        }
        if (unloader != null && (unloadTicker == null || unloadTicker.isCancelled())) {
            unloadTicker = Bukkit.getScheduler().runTaskTimer(getPlugin(), unloader::tick, 20L, 20L);
        }
        if (clearing != null) {
            clearing.start();
        }
        if (queue != null) {
            queue.resume();
        }
        if (gardens != null) {
            gardens.resume();
        }
        if (owners != null) {
            owners.setDeleteWithProfile(config.deleteGardenWithProfile());
            owners.resume();
            openGardens();
        }
        if (visitorNpcs != null) {
            visitorNpcs.resume();
        }
    }

    // plugins/RoyalSkyblock/extensions/<name>/. Not getDataFolder(), which returns the host's folder.
    private File dataDir() {
        return new File(new File(getPlugin().getDataFolder(), "extensions"), getName());
    }

    // Moves data an earlier version wrote into the host's folder. Only moves a name we do not already have,
    // so it never overwrites current data.
    private void migrateStrayData(File target) {
        File host = getPlugin().getDataFolder();
        for (String name : new String[]{"gardens", "presets", "presets.yml"}) {
            File stray = new File(host, name);
            File proper = new File(target, name);
            if (!stray.exists() || proper.exists()) {
                continue;
            }
            if (stray.renameTo(proper)) {
                getLogger().info("Moved " + name + " out of the host's folder into " + target.getName() + "/.");
            } else {
                getLogger().warning("Could not move " + stray + " into " + target
                        + "; it will be read from neither. Move it by hand.");
            }
        }
    }

    // Only reached once the host's services are known to exist.
    private void start(RoyalSkyblockPlugin host) {
        File data = dataDir();
        if (!data.exists() && !data.mkdirs()) {
            getLogger().warning("Could not create " + data + "; Garden data will not persist.");
        }
        migrateStrayData(data);

        this.config = new GardenConfig(data, getLogger());
        if (config.isBroken()) {
            // Running on the shipped defaults would reshape every board (layout:) and reprice everything.
            getLogger().severe("RoyalGarden is idle: config.yml could not be read (see above). Fix it and restart;"
                    + " Gardens are untouched.");
            this.config = null;
            this.idleReason = "config.yml could not be read, see console";
            return;
        }
        this.gardenCommandName = config.commandName("garden", "garden");
        String layoutProblem = GardenLayout.configure(config.grid(), config.plotSize(), config.groundY());
        if (layoutProblem != null) {
            getLogger().severe(layoutProblem + "; using the default 5x5 board of 96-block plots.");
        }
        this.messages = new Messages(data, getLogger());
        com.mystipixel.royalgarden.garden.Farmhouse.configure(data, config.yaml().getConfigurationSection("farmhouse"),
                getLogger());

        if (!openRecords(host, data)) {
            this.config = null;
            return;
        }
        GardenStore store = new GardenStore(records, getLogger());
        this.presets = new PresetLibrary(data, messages, getLogger());
        if (presets.isBroken()) {
            // presets.yml has no defaults behind it: running now would show an empty catalogue
            getLogger().severe("RoyalGarden is idle: presets.yml could not be read (see above). Fix it and restart;"
                    + " Gardens are untouched.");
            this.config = null;
            this.presets = null;
            closeRecords();
            this.idleReason = "presets.yml could not be read, see console";
            return;
        }
        this.owners = new GardenOwners(getPlugin(), data, getLogger());
        if (shared == null && !owners.load()) {
            this.owners = null;
            this.config = null;
            closeRecords();
            this.idleReason = "profile-gardens.yml could not be read, see console";
            return;
        }
        this.queue = new BuildQueue(getPlugin(), config, getLogger());
        this.gardens = new GardenWorlds(getPlugin(), config, worlds, store, presets, queue, getLogger());
        gardens.setBackendReady(() -> {
            try {
                return host.isWorldBackendReady();
            } catch (LinkageError olderHost) {
                return true;
            }
        });

        this.archive = new GardenArchive(data, records, worlds, getLogger());
        if (shared != null) {
            shared.connect(getPlugin(), owners, gardens, archive, worlds, here(host));
            owners.setOnElsewhere((player, server) -> messages.send(player, "garden-elsewhere", "%server%", server));
        }
        owners.setHost(() -> hostProfiles(host));
        owners.setOnLoading(player -> messages.send(player, "garden-loading"));
        owners.setDeleteWithProfile(config.deleteGardenWithProfile());
        owners.setOnKept(player -> messages.send(player, "garden-kept-from-coop"));
        owners.activate();
        Bukkit.getPluginManager().registerEvents(owners, getPlugin());

        EconGuardHook econGuard = new EconGuardHook(getLogger());
        ContestsHook contests = new ContestsHook(getLogger(), (player, command) ->
                com.mystipixel.royalskyblock.listener.CommandGateListener.refuse(host, player, command));
        Purchases purchases = new Purchases(currency, host::purseBalance, econGuard, contests, messages, getLogger());
        if (shared != null && ServerSwitches.supported()) {
            this.serverSwitches = new ServerSwitches(purchases, owners::leavingFor);
            Bukkit.getPluginManager().registerEvents(serverSwitches, getPlugin());
        }
        RewardCommands.configure(player -> balance(host, player), econGuard,
                task -> Bukkit.getScheduler().runTask(getPlugin(), task));
        com.mystipixel.royalgarden.garden.ItemMoves moves = com.mystipixel.royalgarden.garden.ItemMoves.withHost();
        RewardCommands.onPaid(moves::save);
        purchases.onTaken(moves::save);
        UnlockService unlocks = new UnlockService(config, messages, purchases, gardens, getLogger());
        PresetService presetService = new PresetService(config, messages, purchases, gardens, getLogger());
        this.menu = new GardenMenu(config, messages, gardens, unlocks, presetService);
        menu.setContests(contests);
        GardenTriggers.register(getLogger());
        this.sam = new Sam(getPlugin(), config, menu);
        this.protection = new GardenProtection(gardens, config, messages);
        this.visitorProtection = new VisitorProtection(messages);
        Bukkit.getPluginManager().registerEvents(visitorProtection, getPlugin());
        gardens.onPrepared(sam::ensureWhenLoaded);
        Bukkit.getPluginManager().registerEvents(sam, getPlugin());
        Bukkit.getPluginManager().registerEvents(protection, getPlugin());

        this.clearing = new ClearingService(getPlugin(), config, messages, gardens);
        protection.setClearing(clearing);
        presetService.setClearing(clearing);
        menu.setClearing(clearing);
        Bukkit.getPluginManager().registerEvents(clearing, getPlugin());
        clearing.start();

        declare(CommandGarden.PERMISSION, PermissionDefault.TRUE, "Go to your Garden.");
        declare(CommandDesk.PERMISSION, PermissionDefault.TRUE, "Open the Garden desk.");
        declare(GardenProtection.BYPASS, PermissionDefault.OP, "Edit a Garden's protected blocks.");
        declare(PresetService.BYPASS_COOLDOWN, PermissionDefault.OP, "Skip the cooldown between plot rebuilds.");
        declare(CommandGarden.ADMIN, PermissionDefault.OP, "Manage presets and other players' Gardens.");

        this.milestoneConfig = new MilestoneConfig(data, getLogger());
        this.milestoneStore = new MilestoneStore(records, getLogger());
        MilestoneService milestones = new MilestoneService(milestoneConfig, milestoneStore, messages);
        this.placedBlocks = new PlacedBlocks(getPlugin(), milestoneConfig);
        this.milestoneListener = new MilestoneListener(milestones, placedBlocks);
        MilestoneMenu milestoneMenu = new MilestoneMenu(milestones, menu::open);
        menu.setMilestones(player -> {
            java.util.UUID garden = GardenOwners.ofOrTell(player);
            if (garden != null) {
                milestoneMenu.open(player, garden, player.getName());
            }
        });
        Bukkit.getPluginManager().registerEvents(placedBlocks, getPlugin());
        Bukkit.getPluginManager().registerEvents(milestoneListener, getPlugin());

        this.levelConfig = new LevelConfig(data, getLogger());
        GardenLevels levels = new GardenLevels(levelConfig, gardens, messages);
        milestones.onTier((player, crop, tier) ->
                levels.give(GardenOwners.of(player), levelConfig.milestoneXp(tier), "level-source-milestone"));
        unlocks.setLevels(new UnlockService.Levels() {
            @Override
            public int level(java.util.UUID owner) {
                return levels.level(owner);
            }

            @Override
            public void unlocked(org.bukkit.entity.Player player, int purchase) {
                levels.give(GardenOwners.of(player), levelConfig.unlockXp(purchase), "level-source-unlock");
            }
        });
        presetService.setLevels(levels::level);
        menu.setLevelPlaceholders(levels::placeholders);
        scheduleMilestoneSaves();
        this.milestoneSweeper = Bukkit.getScheduler().runTaskTimer(getPlugin(), milestoneListener::clearStale, 20L, 20L);
        this.unloader = new com.mystipixel.royalgarden.garden.GardenUnloader(getPlugin(), config, worlds, gardens, queue,
                getLogger());
        this.unloadTicker = Bukkit.getScheduler().runTaskTimer(getPlugin(), unloader::tick, 20L, 20L);

        this.visitorConfig = new VisitorConfig(data, getLogger());
        VisitorStore visitorStore = new VisitorStore(records, getLogger());
        this.visitors = new VisitorService(visitorConfig, visitorStore, messages, getLogger());
        visitors.setLevels(levels::level, (owner, amount) -> levels.give(owner, amount, "level-source-visitor"));
        visitors.setHasGarden(gardens::hasGarden);
        RoyalMayorsHook mayors = new RoyalMayorsHook(getLogger());
        visitors.setIntervalMultiplier(() -> mayors.serverMultiplier("garden_visitor_timer"));
        VisitorBazaar visitorBazaar = new VisitorBazaar(visitors, new BazaarHook(getLogger()), messages, getLogger());
        if (PurchaseGuard.supported()) {
            this.purchaseGuard = new PurchaseGuard(visitorBazaar, messages);
            Bukkit.getPluginManager().registerEvents(purchaseGuard, getPlugin());
        }
        VisitorMenu visitorMenu = new VisitorMenu(visitors, messages, menu::open, visitorBazaar);
        this.visitorNpcs = new VisitorNpcs(getPlugin(), visitors, messages, visitorMenu::openOffer);
        visitors.onChange(visitorNpcs::sync);
        menu.setVisitors(visitorMenu::open);
        Sam desk = sam;
        VisitorNpcs outside = visitorNpcs;
        Bukkit.getPluginManager().registerEvents(visitorNpcs, getPlugin());
        scheduleVisitorArrivals();
        visitorNpcs.syncAll();
        this.upgradeConfig = new UpgradeConfig(data, getLogger());
        this.upgrades = new UpgradeService(upgradeConfig, new UpgradeStore(records, getLogger()), milestoneConfig,
                messages, purchases);
        upgrades.setXp((owner, amount) -> levels.give(owner, amount, "level-source-upgrade"));
        upgrades.onChange(UpgradeHolders::refresh);
        UpgradeMenu upgradeMenu = new UpgradeMenu(upgrades, messages, menu::open);
        menu.setUpgrades(upgradeMenu::open);
        this.upgradeHolders = new UpgradeHolders(getPlugin(), upgrades);
        upgradeHolders.register();

        // The Composter runs while its owner is away and catches up when next touched.
        this.composterConfig = new ComposterConfig(data, getLogger(), milestoneConfig);
        this.composter = new ComposterService(composterConfig, new ComposterStore(records, getLogger()), messages,
                purchases, getLogger());
        if (shared != null) {
            // the player is saved after the Garden, which other servers read from the database
            GardenHolds holds = shared.holds();
            visitors.setGardenSaved(garden -> holds.onMain(holds.records().sent(garden)));
            composter.setGardenSaved(garden -> holds.onMain(holds.records().sent(garden)));
        }
        composter.setXp((owner, amount) -> levels.give(owner, amount, "level-source-composter"));
        ComposterMenu composterMenu = new ComposterMenu(composter, messages, menu::open);
        menu.setComposter(composterMenu::open);
        this.composterBlock = new ComposterBlock(getPlugin(), composterConfig, messages, composterMenu::open);
        protection.setMachines(composterBlock::isComposter);
        ComposterBlock barnComposter = composterBlock;
        gardens.onPrepared(world -> {
            desk.ensureWhenLoaded(world);
            outside.sync(world);
            barnComposter.ensure(world);
        });
        Bukkit.getPluginManager().registerEvents(composterBlock, getPlugin());
        composterBlock.ensureAll();
        scheduleComposter();

        this.pestConfig = new PestConfig(data, getLogger());
        this.pests = new PestService(getPlugin(), pestConfig, new PestStore(records, getLogger()), messages, gardens,
                getLogger());
        pests.setRateMultiplier(() -> mayors.serverMultiplier("garden_pest_rate"));
        VisitorService copperPayer = visitors;
        pests.setPayment(levels::level, (player, amount) -> levels.give(player, amount, "level-source-pest"),
                copperPayer::payCopper, visitorConfig::copperCurrency);
        pests.setCrops(milestoneConfig::crop);
        pests.setCurrency(purchases);
        pests.setMayEarnElsewhere(player -> !VisitorBazaar.blocked(player));
        visitorProtection.setMayFight(entity -> !pestConfig.ownerOnly() && pests != null && pests.typeOf(entity) != null);
        pests.onChange(PestHolders::refreshGarden);
        milestoneListener.onHarvest(pests::harvested);
        PestMenu pestMenu = new PestMenu(pests, gardens, messages, menu::open);
        menu.setPests(pestMenu::open);
        Bukkit.getPluginManager().registerEvents(pests, getPlugin());
        this.pestHolders = new PestHolders(getPlugin(), pests, milestoneConfig);
        Bukkit.getPluginManager().registerEvents(pestHolders, getPlugin());
        pestHolders.register();
        schedulePests();

        this.visits = new GardenVisits(config, messages, gardens, () -> evacuationPoint(host),
                task -> Bukkit.getScheduler().runTask(getPlugin(), task));
        followOwners(host, data, presetService, levels, milestones);
        openGardens();

        VisitorPlaceholders visitorPlaceholders = new VisitorPlaceholders(visitors);
        ProgressPlaceholders progress = new ProgressPlaceholders(gardens, milestones);
        UpgradeService upgradeLookup = upgrades;
        ComposterService composterLookup = composter;
        PestService pestLookup = pests;
        ClearingPlaceholders clearingLookup = new ClearingPlaceholders(gardens, clearing, messages);
        LevelPlaceholders levelPlaceholders = new LevelPlaceholders(levels);
        registerExpansion((player, key) -> {
            String value = levelPlaceholders.resolve(player, key);
            if (value == null) {
                value = visitorPlaceholders.resolve(player, key);
            }
            if (value == null) {
                value = upgradeLookup.resolve(player, key);
            }
            if (value == null) {
                value = composterLookup.resolve(player, key);
            }
            if (value == null) {
                value = progress.resolve(player, key);
            }
            if (value == null) {
                value = clearingLookup.resolve(player, key);
            }
            return value != null ? value : pestLookup.resolve(player, key);
        });

        CommandGarden garden = new CommandGarden(getPlugin(), gardenCommandName, gardens, owners,
                messages, this::reloadFiles, () -> evacuationPoint(host));
        garden.setMilestones(milestones, milestoneMenu);
        garden.setLevels(levels);
        garden.setVisitors(visitors, visitorMenu);
        garden.setUpgrades(upgrades, upgradeMenu);
        garden.setComposter(composter, composterMenu);
        garden.setPests(pests, pestMenu);
        garden.setClearing(clearing);
        garden.setVisits(visits);
        garden.setShared(shared);
        owners.setOnAwaited(garden::visit);
        this.gardenCommand = garden;
        this.deskCommand = new CommandDesk(getPlugin(), config.commandName("desk", "desk"), menu);
        gardenCommand.register();
        deskCommand.register();

        getLogger().info("Ready: /" + gardenCommand.getName() + ", /" + deskCommand.getName()
                + ", Sam at the desk, " + GardenLayout.grid() + "×" + GardenLayout.grid()
                + " plots of " + GardenLayout.plotSize() + ".");
    }

    // Local files or the database. False, with the reason for idleCommand, if neither can be used.
    private boolean openRecords(RoyalSkyblockPlugin host, File data) {
        StorageSettings settings;
        try {
            settings = StorageSettings.read(config.yaml(), host.conf(), data, getPlugin().getDataFolder());
        } catch (StorageSettings.InvalidException wrong) {
            getLogger().severe("RoyalGarden is idle: " + wrong.getMessage() + ". Fix it and restart.");
            this.idleReason = "the storage settings in config.yml can't be used, see console";
            return false;
        }
        sharedType = settings.database() != null;
        if (settings.database() == null) {
            if (StorageMove.isUnfinished(data)) {
                getLogger().severe("RoyalGarden is idle: the server stopped in the middle of moving Gardens into or out"
                        + " of a database. Set storage.type back to mysql and start once, so the move is finished; then"
                        + " change it to local again if that is what you want. (If that database is gone for good, delete "
                        + "storage-moving.txt in " + data + ": files without .migrated behind their name are the right"
                        + " ones.)");
                this.idleReason = "its Gardens were being moved when the server stopped, see console";
                return false;
            }
            if (StorageMove.movedAway(data)) {
                getLogger().severe("RoyalGarden is idle: this server's Gardens were moved to a database, but storage.type"
                        + " is local, so everyone would start on an empty Garden. Set storage.type back to mysql and"
                        + " restart. To go back to files for good, run /garden storage export there first. (If you want"
                        + " to start over with no Gardens, delete storage-moved.txt in " + data + ".)");
                this.idleReason = "its Gardens are in a database that is not set up, see console";
                return false;
            }
            this.records = new LocalRecords(data, getLogger(), new YamlWriter(getLogger()));
            return true;
        }
        try {
            this.shared = new SharedGardens(settings, data, getLogger());
        } catch (java.io.IOException inUse) {
            getLogger().severe("RoyalGarden is idle: " + inUse.getMessage());
            this.idleReason = "its folder can't be used, see console";
            return false;
        }
        this.records = shared.records();
        return true;
    }

    private void closeRecords() {
        if (records != null) {
            records.close();
            records = null;
        }
        if (shared != null) {
            shared.disconnect(worlds);
            shared = null;
        }
    }

    /**
     * Whether several servers can share these Gardens. RoyalSkyblock asks by reflection before it lets players change
     * server, possibly before this has started.
     */
    public boolean sharedBetweenServers() {
        return sharedType;
    }

    private void tickShared() {
        if (shared != null) {
            gardens.saveAgain();
            shared.tick();
        }
    }

    private GardenHolds.Here here(RoyalSkyblockPlugin host) {
        return new GardenHolds.Here() {
            @Override
            public boolean needs(java.util.UUID garden) {
                return hasOwner(garden) || hasWorld(garden) || gardens.isOpening(garden);
            }

            @Override
            public boolean hasOwner(java.util.UUID garden) {
                return GardenOwners.onlineOwner(garden) != null;
            }

            @Override
            public boolean hasPlayers(java.util.UUID garden) {
                org.bukkit.World world = Bukkit.getWorld(GardenWorlds.worldName(garden));
                return world != null && !world.getPlayers().isEmpty();
            }

            @Override
            public boolean hasWorld(java.util.UUID garden) {
                return gardens.hasWorld(garden);
            }

            @Override
            public boolean isOpening(java.util.UUID garden) {
                return gardens.isOpening(garden);
            }

            @Override
            public void closeWorld(java.util.UUID garden, boolean save) {
                gardens.close(garden, save, evacuationPoint(host));
            }

            @Override
            public void drop(java.util.UUID garden) {
                clearing.save(garden);
                letGo(garden);
                gardens.drop(garden);
            }

            @Override
            public void lost(java.util.UUID garden) {
                owners.lost(garden);
            }

            @Override
            public void changed(java.util.List<GardenRow> rows) {
                owners.changed(rows);
            }
        };
    }

    // NaN when it can't be told
    private static double balance(RoyalSkyblockPlugin host, org.bukkit.OfflinePlayer player) {
        try {
            return host.vault().isReady() ? host.vault().balance(player) : Double.NaN;
        } catch (LinkageError olderHost) {             // 2026.52 can only tell for online players
            return player instanceof org.bukkit.entity.Player online ? host.purseBalance(online)
                    : player.getPlayer() != null ? host.purseBalance(player.getPlayer()) : Double.NaN;
        }
    }

    // RoyalSkyblock's profile manager, or null while the host has none
    private static GardenOwners.HostProfiles hostProfiles(RoyalSkyblockPlugin host) {
        com.mystipixel.royalskyblock.profile.ProfileManager profiles;
        try {
            profiles = host.profiles();
        } catch (RuntimeException absent) {
            return null;
        }
        return new GardenOwners.HostProfiles() {
            @Override
            public java.util.List<com.mystipixel.royalskyblock.profile.Profile> peekProfiles(java.util.UUID player) {
                return profiles.peekProfiles(player);
            }

            @Override
            public java.util.concurrent.CompletableFuture<java.util.List<com.mystipixel.royalskyblock.api.ProfileInfo>>
                    readProfiles(java.util.UUID player) {
                try {
                    return com.mystipixel.royalskyblock.api.RoyalSkyblockApi.profilesOf(player);
                } catch (LinkageError olderHost) {     // Gardens are then listed without their profiles' names
                    return java.util.concurrent.CompletableFuture.completedFuture(java.util.List.of());
                }
            }

            @Override
            public java.util.UUID activeProfile(java.util.UUID player) {
                return com.mystipixel.royalskyblock.api.RoyalSkyblockApi.activeProfileId(player);
            }
        };
    }

    // Everything kept per Garden is loaded as its player arrives on it and let go as they leave.
    private void followOwners(RoyalSkyblockPlugin host, File data, PresetService presetService,
                              GardenLevels levels, MilestoneService milestones) {
        owners.onArrive((player, garden) -> {
            // a chest boat or minecart of the Garden just left opens from the saddle
            if (GardenWorlds.isGarden(player.getWorld()) && !GardenOwners.owns(player, player.getWorld())) {
                player.leaveVehicle();
            }
            levels.arrived(garden);
            milestones.arrived(garden);
            visits.check(player);
            visitors.welcome(garden);
            pests.arrived(garden);
            presetService.settle(player, garden);
            composter.settle(player);
            visitors.settle(player);
            UpgradeHolders.refresh(player);             // the crop upgrades of the profile they are on now
        });
        owners.onDepart((player, garden) -> {
            milestoneListener.left(garden);
            visitors.left(garden);
            upgrades.left(garden);
            composter.left(garden);
            pests.left(garden);
            clearing.left(garden);
            visits.recheck(garden);
            visits.left(player);
        });
        // an id is recorded for every profile someone plays, so ask whether anything was done with it
        GardenRecords saved = records;
        owners.setInUse(garden -> gardens.isInUse(garden)
                || saved.exists(GardenRecords.Kind.MILESTONES, garden)
                || saved.exists(GardenRecords.Kind.UPGRADES, garden)
                || !composter.store().peek(garden).untouched()
                || visitors.store().peek(garden).served() > 0
                || pests.store().peek(garden).kills() > 0);
        gardens.onForget(this::letGo);
        gardens.onOwed(garden -> presetService.settle(GardenOwners.onlineOwner(garden), garden));
        GardenArchive copies = archive;
        int days = config.keepDeletedDays();
        owners.onDelete((garden, why) -> {
            letGo(garden);
            String player = GardenOwners.nameOf(garden) + " (" + GardenOwners.playerOf(garden) + "), profile "
                    + GardenOwners.profileOf(garden);
            return gardens.delete(garden, evacuationPoint(host), () -> {
                File kept = copies.keep(garden, player, why);
                copies.removeRecords(garden);
                getLogger().info("A copy of Garden " + garden + " of " + player + " is in deleted/" + kept.getName()
                        + "/.");
            });
        });
        gardens.async(() -> copies.prune(days));
        if (CoopGardens.supported()) {
            this.coopGardens = new CoopGardens(owners, com.mystipixel.royalgarden.garden.ItemMoves.withHost());
            Bukkit.getPluginManager().registerEvents(coopGardens, getPlugin());
        }
    }

    // Drops what is cached for a Garden, so its files are current and nothing writes them again.
    private void letGo(java.util.UUID garden) {
        milestoneListener.left(garden);
        visitors.store().unload(garden);
        upgrades.left(garden);
        composter.store().unload(garden);
        pests.left(garden);
    }

    /**
     * Opens Gardens to players. The first start with a Garden per profile records who had one before (each is
     * given to a profile as its player joins), after copying them all; Gardens stay closed until that is done.
     * Safe to call again: it does nothing once open or while the move runs.
     */
    private void openGardens() {
        if (shared != null) {
            restartShared();
            return;
        }
        if (moving) {
            return;
        }
        if (owners.initialised()) {
            owners.open();
        }
        if (profileMove != null) {
            profileMove.cancel();
        }
        profileMove = Bukkit.getScheduler().runTaskTimer(getPlugin(), () -> {
            if (gardens.backendReady()) {
                profileMove.cancel();
                if (owners.isOpen()) {
                    owners.retryDeletes();
                } else {
                    moveToProfiles();
                }
            }
        }, 1L, 20L);
    }

    // The ticker opens the database once the worlds can be read.
    private void restartShared() {
        if (sharedTicker == null || sharedTicker.isCancelled()) {
            sharedTicker = Bukkit.getScheduler().runTaskTimer(getPlugin(), this::tickShared, 1L, 20L);
        }
    }

    private void moveToProfiles() {
        moving = true;
        GardenOwners moved = owners;
        GardenArchive copies = archive;
        boolean backUp = config.backupBeforeMove();
        java.util.Set<java.util.UUID> before = new java.util.HashSet<>();
        gardens.async(() -> {
            java.util.Set<java.util.UUID> withWorlds = copies.worldIds();
            before.addAll(copies.storedIds());
            before.addAll(withWorlds);
            if (before.isEmpty()) {
                return;
            }
            if (backUp) {
                getLogger().info("Every profile now has its own Garden. Copying " + before.size() + " existing"
                        + " Garden(s) before they are given to profiles; /garden is closed until that is done.");
                getLogger().info("Copied them to " + copies.backUp(withWorlds) + ".");
            }
        }).whenComplete((ignored, error) -> {
            moving = false;
            if (!getPlugin().isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(getPlugin(), () -> {
                if (owners != moved) {
                    return;                              // the extension was reloaded meanwhile
                }
                if (error != null) {
                    getLogger().log(java.util.logging.Level.SEVERE, "Could not copy the existing Gardens, so they have"
                            + " not been given to profiles and /garden stays closed. Nothing was changed. Fix the"
                            + " cause and run /garden reload, or set profiles.backup-before-move: false in"
                            + " config.yml if you have your own backup.", error);
                    return;
                }
                if (!moved.initialise(before)) {
                    return;                              // logged; not written, so not opened either
                }
                if (!before.isEmpty()) {
                    getLogger().info("Each of the " + before.size() + " existing Garden(s) goes to its player's"
                            + " oldest profile that is not Ironman when they next join.");
                }
                moved.open();
            });
        });
    }

    private void scheduleMilestoneSaves() {
        if (milestoneSaver != null) {
            milestoneSaver.cancel();
        }
        long period = milestoneConfig.saveIntervalSeconds() * 20L;
        milestoneSaver = Bukkit.getScheduler().runTaskTimer(getPlugin(), milestoneStore::saveAll, period, period);
    }

    private void scheduleComposter() {
        if (composterTicker != null) {
            composterTicker.cancel();
        }
        long period = composterConfig.checkTicks();
        composterTicker = Bukkit.getScheduler().runTaskTimer(getPlugin(), composter::tickAll, period, period);
    }

    private void schedulePests() {
        if (pestConfiner != null) {
            pestConfiner.cancel();
        }
        long period = pestConfig.confineTicks();
        pestConfiner = Bukkit.getScheduler().runTaskTimer(getPlugin(), pests::confineAll, period, period);
    }

    // The expansion extends a PlaceholderAPI type, so it is only touched behind the enabled check and held
    // as an Object. A failure costs the placeholders, never the extension.
    private void registerExpansion(java.util.function.BiFunction<org.bukkit.OfflinePlayer, String, String> resolver) {
        if (!Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            getLogger().info("PlaceholderAPI not found; %royalgarden_...% placeholders are off.");
            return;
        }
        try {
            RoyalGardenExpansion created = new RoyalGardenExpansion(getVersion(), resolver);
            if (created.register()) {
                this.expansion = created;
            } else {
                getLogger().warning("PlaceholderAPI refused the royalgarden expansion.");
            }
        } catch (LinkageError unusable) {
            getLogger().warning("Could not register %royalgarden_...% placeholders: " + unusable);
        }
    }

    private void scheduleVisitorArrivals() {
        if (visitorTicker != null) {
            visitorTicker.cancel();
        }
        long period = visitorConfig.checkTicks();
        visitorTicker = Bukkit.getScheduler().runTaskTimer(getPlugin(), visitors::tickAll, period, period);
    }

    // Where players standing in a Garden go when it is deleted.
    private Location evacuationPoint(RoyalSkyblockPlugin host) {
        String name = config.evacuateWorld();
        if (name == null || name.isBlank()) {
            name = host.conf().getString("spawn.world", "world");
        }
        World world = name == null ? null : Bukkit.getWorld(name);
        if (world == null) {
            world = Bukkit.getWorlds().get(0);
        }
        return world.getSpawnLocation();
    }

    // An extension has no plugin.yml, and Bukkit treats an undeclared node as OP-only, so nodes are
    // declared here for default: true to mean anything.
    private void declare(String node, PermissionDefault fallback, String description) {
        PluginManager plugins = Bukkit.getPluginManager();
        if (plugins.getPermission(node) != null) {
            return;                          // a reload re-runs start(); adding twice throws
        }
        plugins.addPermission(new Permission(node, description, fallback));
    }

    // An absent host service is reported, not thrown.
    private <T> T resolve(String what, Supplier<T> accessor) {
        try {
            return accessor.get();
        } catch (RuntimeException absent) {
            getLogger().warning("Host " + what + " unavailable: " + absent);
            return null;
        }
    }

    /** Whether every host service this extension needs is present. */
    public boolean isReady() {
        return islands != null && worlds != null && storage != null && currency != null;
    }

    /**
     * Commands, listeners and tasks are registered against the host plugin, so they must be removed here or
     * a reload stacks a second copy. Garden worlds are not unloaded: the host's world service owns and saves
     * them. Rebuilds cut short here resume on the next visit.
     */
    @Override
    protected void onDisable() {
        if (idleCommand != null) {
            idleCommand.unregister();
            idleCommand = null;
        }
        if (gardenCommand != null) {
            gardenCommand.unregister();
            gardenCommand = null;
        }
        if (deskCommand != null) {
            deskCommand.unregister();
            deskCommand = null;
        }
        if (queue != null) {
            queue.shutdown();
            queue = null;
        }
        if (milestoneSaver != null) {
            milestoneSaver.cancel();
            milestoneSaver = null;
        }
        if (milestoneSweeper != null) {
            milestoneSweeper.cancel();
            milestoneSweeper = null;
        }
        if (unloadTicker != null) {
            unloadTicker.cancel();
            unloadTicker = null;
        }
        unloader = null;
        if (milestoneStore != null) {
            milestoneStore.saveAll();
            milestoneStore = null;
        }
        if (milestoneListener != null) {
            HandlerList.unregisterAll(milestoneListener);
            milestoneListener = null;
        }
        if (placedBlocks != null) {
            HandlerList.unregisterAll(placedBlocks);
            placedBlocks = null;
        }
        if (visitorTicker != null) {
            visitorTicker.cancel();
            visitorTicker = null;
        }
        if (upgradeHolders != null) {
            upgradeHolders.disable();
            upgradeHolders = null;
        }
        if (upgrades != null) {
            upgrades = null;
        }
        if (composterTicker != null) {
            composterTicker.cancel();
            composterTicker = null;
        }
        if (composter != null) {
            composter.shutdown();
            composter = null;
        }
        if (composterBlock != null) {
            HandlerList.unregisterAll(composterBlock);
            composterBlock = null;
        }
        if (pestConfiner != null) {
            pestConfiner.cancel();
            pestConfiner = null;
        }
        if (pestHolders != null) {
            pestHolders.disable();
            HandlerList.unregisterAll(pestHolders);
            pestHolders = null;
        }
        if (pests != null) {
            pests.store().saveAll();
            HandlerList.unregisterAll(pests);
            pests = null;
        }
        if (expansion != null) {
            // persist() keeps it across PlaceholderAPI reloads, so it must be removed by hand here or an
            // extension reload would leave the old one answering from a dead service.
            try {
                ((RoyalGardenExpansion) expansion).unregister();
            } catch (LinkageError ignored) {
                // PlaceholderAPI went away first; nothing is left to unregister from
            }
            expansion = null;
        }
        if (visitors != null) {
            visitors.shutdown();
            visitors = null;
        }
        if (visitorNpcs != null) {
            visitorNpcs.shutdown();
            HandlerList.unregisterAll(visitorNpcs);
            visitorNpcs = null;
        }
        if (sam != null) {
            HandlerList.unregisterAll(sam);
            sam = null;
        }
        if (protection != null) {
            HandlerList.unregisterAll(protection);
            HandlerList.unregisterAll(visitorProtection);
            protection = null;
        }
        if (clearing != null) {
            HandlerList.unregisterAll(clearing);
            clearing.shutdown();
            clearing = null;
        }
        if (profileMove != null) {
            profileMove.cancel();
            profileMove = null;
        }
        if (coopGardens != null) {
            HandlerList.unregisterAll(coopGardens);
            coopGardens = null;
        }
        if (purchaseGuard != null) {
            HandlerList.unregisterAll(purchaseGuard);
            purchaseGuard = null;
        }
        if (owners != null) {
            HandlerList.unregisterAll(owners);
            owners.deactivate();                     // after every save above, which looks Gardens up by player
            owners = null;
        }
        if (sharedTicker != null) {
            sharedTicker.cancel();
            sharedTicker = null;
        }
        if (serverSwitches != null) {
            HandlerList.unregisterAll(serverSwitches);
            serverSwitches = null;
        }
        closeRecords();                              // after every save above
        PluginManager plugins = Bukkit.getPluginManager();
        plugins.removePermission(CommandGarden.PERMISSION);
        plugins.removePermission(CommandDesk.PERMISSION);
        plugins.removePermission(GardenProtection.BYPASS);
        plugins.removePermission(PresetService.BYPASS_COOLDOWN);
        plugins.removePermission(CommandGarden.ADMIN);
        this.config = null;
        this.menu = null;
        if (gardens != null) {
            gardens.shutdown();
        }
        this.gardens = null;
        this.islands = null;
        this.worlds = null;
        this.storage = null;
        this.currency = null;
    }

    public IslandManager islands() {
        return islands;
    }

    /** How a Garden world is created and unloaded. */
    public IslandWorldService worlds() {
        return worlds;
    }

    public Storage storage() {
        return storage;
    }

    /** Null when the host had no island services. */
    public GardenWorlds gardens() {
        return gardens;
    }
}
