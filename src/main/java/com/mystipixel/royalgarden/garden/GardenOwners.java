package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.api.ProfileDeleteEvent;
import com.mystipixel.royalskyblock.api.ProfileSwitchEvent;
import com.mystipixel.royalskyblock.api.RoyalSkyblockApi;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Which Garden belongs to whom. A Garden belongs to one player on one RoyalSkyblock profile, so every profile
 * has its own Garden (Ironman ones included), and each member of a coop has their own on that coop profile:
 * a coop shares the island, not the Garden.
 *
 * <p>Everything else in the extension is keyed by a <b>Garden id</b>: the world is {@code garden_<id>} and every
 * store file is {@code <id>.yml}. A Garden made before profiles counted keeps the player's own UUID as its id,
 * so nothing on disk moves when it is given to a profile. A new Garden's id is derived from the player and
 * the profile. {@code profile-gardens.yml} records both, and which legacy Gardens still wait to be given to a
 * profile (see {@link #pickProfile}).
 */
public final class GardenOwners implements Listener {

    private static final String FILE = "profile-gardens.yml";
    // how many times a join waits for the host's profile list before giving up until the next join or switch
    private static final int LIST_ATTEMPTS = 20;

    private static volatile GardenOwners instance;

    private final Plugin plugin;
    private final File file;
    private final Logger logger;

    // player -> Garden id of the profile they are on now; set when their profile has loaded
    private final Map<UUID, UUID> current = new ConcurrentHashMap<>();
    // Garden id -> (player, profile)
    private final Map<UUID, Key> owners = new ConcurrentHashMap<>();
    // the same, the other way round
    private final Map<Key, UUID> ids = new ConcurrentHashMap<>();
    // players whose pre-profile Garden has not been given to a profile yet
    private final Set<UUID> pending = ConcurrentHashMap.newKeySet();
    // player -> the Garden they were last on, for admin commands about players who are offline
    private final Map<UUID, UUID> last = new ConcurrentHashMap<>();
    // Garden id -> why it is being deleted; on file, so a delete cut short is finished on the next start
    private final Map<UUID, String> deleting = new ConcurrentHashMap<>();
    private final Set<UUID> deletingNow = ConcurrentHashMap.newKeySet();
    private final Set<UUID> resolving = ConcurrentHashMap.newKeySet();

    private final List<BiConsumer<Player, UUID>> arrivals = new CopyOnWriteArrayList<>();
    private final List<BiConsumer<UUID, UUID>> departures = new CopyOnWriteArrayList<>();
    private BiFunction<UUID, String, CompletableFuture<?>> deletion = (garden, why) ->
            CompletableFuture.completedFuture(null);

    private Supplier<HostProfiles> host = () -> null;
    private boolean deleteWithProfile = true;
    // false until the one-time move has been recorded: nobody may be given a Garden before it is known
    private volatile boolean open;
    // whether anything was ever built or saved for a Garden id; an id alone is recorded on every arrival
    private Predicate<UUID> inUse = garden -> true;
    private Consumer<Player> onLoading = player -> { };

    /** Where the player's profiles come from; the host's profile manager outside tests. */
    public interface HostProfiles {
        /** As RoyalSkyblock's {@code peekProfiles}: null while the list is being read. Main thread. */
        @Nullable List<Profile> peekProfiles(UUID player);

        /** The active profile of a player whose profile is loaded here, or null. */
        @Nullable UUID activeProfile(UUID player);
    }

    public record Key(UUID player, UUID profile) {
    }

    public GardenOwners(Plugin plugin, File dataFolder, Logger logger) {
        this.plugin = plugin;
        this.file = new File(dataFolder, FILE);
        this.logger = logger;
    }

    // ---- lifecycle ----

    /** Reads {@code profile-gardens.yml}. Returns false (and logs) if it exists and cannot be read. */
    public boolean load() {
        if (!file.exists()) {
            return true;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (IOException | InvalidConfigurationException error) {
            logger.severe(FILE + " could not be read: " + error.getMessage() + ". Gardens stay closed until it is "
                    + "fixed, so nobody is given the wrong Garden.");
            return false;
        }
        ConfigurationSection gardens = yaml.getConfigurationSection("gardens");
        if (gardens != null) {
            for (String id : gardens.getKeys(false)) {
                UUID garden = uuid(id);
                UUID player = uuid(gardens.getString(id + ".player"));
                UUID profile = uuid(gardens.getString(id + ".profile"));
                if (garden != null && player != null && profile != null) {
                    Key key = new Key(player, profile);
                    if (yaml.contains("deleting." + id)) {
                        owners.put(garden, key);       // nobody's any more, but its files are still there
                        continue;
                    }
                    if (ids.containsKey(key)) {
                        logger.warning(FILE + " gives " + player + " two Gardens on profile " + profile + ": "
                                + ids.get(key) + " is used and " + garden + " is ignored.");
                        continue;
                    }
                    record(garden, key);
                }
            }
        }
        ConfigurationSection going = yaml.getConfigurationSection("deleting");
        if (going != null) {
            for (String raw : going.getKeys(false)) {
                UUID garden = uuid(raw);
                Key key = garden == null ? null : owners.get(garden);
                if (key != null) {
                    deleting.put(garden, going.getString(raw, ""));
                }
            }
        }
        for (String raw : yaml.getStringList("pending")) {
            UUID player = uuid(raw);
            if (player != null && !owners.containsKey(player)) {
                pending.add(player);
            }
        }
        ConfigurationSection lastOn = yaml.getConfigurationSection("last");
        if (lastOn != null) {
            for (String raw : lastOn.getKeys(false)) {
                UUID player = uuid(raw);
                UUID garden = uuid(lastOn.getString(raw));
                if (player != null && garden != null) {
                    last.put(player, garden);
                }
            }
        }
        return true;
    }

    /** Whether the one-time move to per-profile Gardens has run on this server (the file exists). */
    public boolean initialised() {
        return file.exists();
    }

    /**
     * Records the players who had a Garden before Gardens belonged to profiles, and writes the file, so the
     * move runs once. Each is given to a profile when that player next joins. Returns whether it was written.
     */
    public boolean initialise(Collection<UUID> legacyOwners) {
        pending.addAll(legacyOwners);
        pending.removeAll(owners.keySet());
        if (!saveNow()) {
            pending.clear();
            return false;
        }
        return true;
    }

    private void record(UUID garden, Key key) {
        owners.put(garden, key);
        ids.put(key, garden);
    }

    private void forget(UUID garden) {
        Key key = owners.remove(garden);
        if (key != null) {
            ids.remove(key, garden);
        }
        last.values().removeIf(garden::equals);
        deleting.remove(garden);
    }

    public void setHost(Supplier<HostProfiles> host) {
        this.host = host == null ? () -> null : host;
    }

    /** Tells a Garden with something in it from an id that was only ever recorded. */
    public void setInUse(Predicate<UUID> inUse) {
        this.inUse = inUse == null ? garden -> true : inUse;
    }

    /** Told a player who asked for their Garden before it is known which one it is. */
    public void setOnLoading(Consumer<Player> onLoading) {
        this.onLoading = onLoading == null ? player -> { } : onLoading;
    }

    public void setDeleteWithProfile(boolean delete) {
        this.deleteWithProfile = delete;
    }

    /** Told when a player is on a Garden: on join once their profile has loaded, and after a profile switch. */
    public void onArrive(BiConsumer<Player, UUID> action) {
        arrivals.add(action);
    }

    /** Told (player, Garden id) when a player leaves a Garden's profile: on quit, and before a switch. */
    public void onDepart(BiConsumer<UUID, UUID> action) {
        departures.add(action);
    }

    /** Asked to delete a Garden (its id, and why). The future completes when it is gone. */
    public void onDelete(BiFunction<UUID, String, CompletableFuture<?>> action) {
        deletion = action;
    }

    public boolean isOpen() {
        return open;
    }

    /** Lookups answer from now on; every Garden stays unknown until {@link #open}. */
    public void activate() {
        instance = this;
    }

    /** The index is complete: everyone online is put on their Garden, and joins from now on are too. */
    public void open() {
        if (open) {
            return;
        }
        open = true;
        for (Player online : Bukkit.getOnlinePlayers()) {
            HostProfiles profiles = host.get();
            UUID profile = profiles == null ? null : profiles.activeProfile(online.getUniqueId());
            if (profile != null) {
                arrive(online, profile, 0);            // online across an extension reload
            }
        }
    }

    /** After a host reload, which cancels every task of the host's, ours included. */
    public void resume() {
        resolving.clear();
        if (saveQueued) {
            saveQueued = false;
            saveNow();
        }
    }

    public void deactivate() {
        if (instance == this) {
            instance = null;
        }
        if (open) {
            saveNow();                                 // before that there is nothing to record, and no file may exist
        }
    }

    // ---- static lookups used across the extension ----

    /** The Garden of the profile the player is on now, or null while their profile loads. */
    public static @Nullable UUID of(@Nullable Player player) {
        return player == null ? null : of(player.getUniqueId());
    }

    /** As {@link #of(Player)} for an online player's UUID. */
    public static @Nullable UUID of(@Nullable UUID player) {
        GardenOwners owners = instance;
        return owners == null || player == null ? null : owners.current.get(player);
    }

    /**
     * As {@link #of(Player)} for something the player asked for: while their Garden is not known yet they are
     * told so, and it is looked up again.
     */
    public static @Nullable UUID ofOrTell(Player player) {
        UUID garden = of(player);
        GardenOwners owners = instance;
        if (garden == null && owners != null) {
            owners.retry(player);
            garden = of(player);
            if (garden == null) {
                owners.onLoading.accept(player);
            }
        }
        return garden;
    }

    /**
     * For placeholders, which may ask about anyone from any thread: the Garden they are on, or were last on.
     * Never null, so stores can be asked: a player with no Garden gets an id that has nothing saved.
     */
    public static UUID peek(OfflinePlayer player) {
        UUID garden = forAdmin(player.getUniqueId());
        return garden != null ? garden : player.getUniqueId();
    }

    /** Whether {@code world} is the Garden of the profile the player is on now. */
    public static boolean owns(@Nullable Player player, @Nullable World world) {
        UUID garden = of(player);
        return garden != null && garden.equals(GardenWorlds.ownerOf(world));
    }

    /** The player a Garden belongs to; for a Garden id this server never recorded, the id itself. */
    public static UUID playerOf(UUID garden) {
        GardenOwners owners = instance;
        Key key = owners == null || garden == null ? null : owners.owners.get(garden);
        return key != null ? key.player() : garden;
    }

    /** Its player's name, or their UUID if this server never saw them. */
    public static String nameOf(UUID garden) {
        UUID player = playerOf(garden);
        String name = Bukkit.getOfflinePlayer(player).getName();
        return name == null ? player.toString() : name;
    }

    /** The profile a Garden belongs to, or null if it was never recorded (or is still waiting for one). */
    public static @Nullable UUID profileOf(UUID garden) {
        GardenOwners owners = instance;
        Key key = owners == null || garden == null ? null : owners.owners.get(garden);
        return key == null ? null : key.profile();
    }

    /**
     * The player a Garden belongs to, if they are online <b>and on that Garden's profile</b>: messages and
     * action bars about a Garden go only to someone playing it.
     */
    public static @Nullable Player onlineOwner(UUID garden) {
        if (garden == null) {
            return null;
        }
        Player player = Bukkit.getPlayer(playerOf(garden));
        return player != null && garden.equals(of(player)) ? player : null;
    }

    /**
     * For admin commands: the Garden of the profile the player is on, or for a player who is offline, of the
     * profile they last played; a pre-profile Garden not yet given to a profile is found by their UUID.
     */
    public static @Nullable UUID forAdmin(UUID player) {
        GardenOwners owners = instance;
        if (owners == null || player == null) {
            return null;
        }
        UUID now = owners.current.get(player);
        if (now != null) {
            return now;
        }
        UUID before = owners.last.get(player);
        if (before != null) {
            return before;
        }
        return owners.pending.contains(player) || owners.owners.containsKey(player) ? player : null;
    }

    /** Every Garden id recorded for this player, one per profile they have had a Garden on. */
    public static List<UUID> allOf(UUID player) {
        GardenOwners owners = instance;
        List<UUID> out = new ArrayList<>();
        if (owners == null || player == null) {
            return out;
        }
        for (Map.Entry<UUID, Key> entry : owners.owners.entrySet()) {
            if (entry.getValue().player().equals(player) && !owners.deleting.containsKey(entry.getKey())) {
                out.add(entry.getKey());
            }
        }
        if (owners.pending.contains(player) && !out.contains(player)) {
            out.add(player);
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    /**
     * One of a player's profiles and the Garden on it.
     *
     * @param name     null when the host did not have it at hand (an offline player, a deleted profile)
     * @param gamemode as RoyalSkyblock names it; null with {@code name}
     * @param garden   null if none was recorded there
     */
    public record Held(UUID profile, @Nullable String name, @Nullable String gamemode, @Nullable UUID garden,
                       boolean current) {

        public String shortId() {
            return profile.toString().substring(0, 8);
        }
    }

    /** Whether the host is still reading the player's profiles, so {@link #heldBy} has no names yet. */
    public static boolean listing(UUID player) {
        HostProfiles profiles = instance == null ? null : instance.host.get();
        return profiles != null && profiles.peekProfiles(player) == null;
    }

    /** For admins: the player's profiles, oldest first, then Gardens on profiles the host did not list. */
    public static List<Held> heldBy(UUID player) {
        GardenOwners owners = instance;
        List<Held> out = new ArrayList<>();
        if (owners == null) {
            return out;
        }
        HostProfiles profiles = owners.host.get();
        List<Profile> listed = profiles == null ? null : profiles.peekProfiles(player);
        UUID now = owners.current.get(player);
        Set<UUID> seen = new HashSet<>();
        if (listed != null) {
            listed.stream().sorted(Comparator.comparingLong(p -> since(player, p))).forEach(p -> {
                UUID garden = owners.ids.get(new Key(player, p.id()));
                seen.add(p.id());
                out.add(new Held(p.id(), p.name(), p.gamemode().key(), garden, garden != null && garden.equals(now)));
            });
        }
        for (UUID garden : allOf(player)) {
            UUID profile = profileOf(garden);
            if (profile != null && seen.add(profile)) {
                out.add(new Held(profile, null, null, garden, garden.equals(now)));
            }
        }
        return out;
    }

    /** One of {@link #heldBy}, by profile name (spaces as underscores work) or the start of the profile's id. */
    public static @Nullable Held find(UUID player, String which) {
        List<Held> all = heldBy(player);
        for (Held held : all) {
            if (held.name() != null && (held.name().equalsIgnoreCase(which)
                    || held.name().replace(' ', '_').equalsIgnoreCase(which))) {
                return held;
            }
        }
        List<Held> byId = which.length() < 4 ? List.of() : all.stream()
                .filter(held -> held.profile().toString().startsWith(which.toLowerCase(java.util.Locale.ROOT))).toList();
        return byId.size() == 1 ? byId.getFirst() : null;
    }

    /**
     * The Garden id of (player, profile): the recorded one, else derived. A derived id already in use (its
     * Garden was moved to another profile) is replaced by a random one, so two profiles never share a Garden.
     */
    public UUID gardenFor(UUID player, UUID profile) {
        UUID recorded = ids.get(new Key(player, profile));
        if (recorded != null) {
            return recorded;
        }
        UUID derived = derive(player, profile);
        return owners.containsKey(derived) ? UUID.randomUUID() : derived;
    }

    /**
     * Gives a player's Garden to another of their profiles; if that profile has one already the two trade
     * places. Nothing on disk moves. Someone online on either profile leaves and arrives again.
     *
     * @return whether there was such a Garden to give
     */
    public boolean assign(UUID garden, UUID player, UUID profile) {
        Key from = owners.get(garden);
        if (from != null && !from.player().equals(player)) {
            return false;
        }
        Key to = new Key(player, profile);
        if (from == null && (ids.containsKey(to) || !garden.equals(player) || !pending.remove(garden))) {
            return false;
        }
        if (to.equals(from)) {
            return true;
        }
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            online.closeInventory();                   // an open menu shows the Garden they are leaving
        }
        UUID was = current.remove(player);
        if (was != null) {
            depart(player, was);
        }
        UUID other = ids.get(to);
        if (from != null) {
            ids.remove(from, garden);
        }
        record(garden, to);
        if (other != null) {
            record(other, from);                     // from is set: a waiting Garden is refused above
        }
        last.remove(player);
        saveNow();
        HostProfiles profiles = host.get();
        UUID active = online == null || profiles == null ? null : profiles.activeProfile(player);
        if (active != null) {
            arrive(online, active, 0);
        } else {
            last.put(player, garden);
        }
        return true;
    }

    /** Stable across restarts and servers, never equal to a player's UUID (it is a version 3 UUID). */
    public static UUID derive(UUID player, UUID profile) {
        return UUID.nameUUIDFromBytes(("royalgarden:" + player + ":" + profile).getBytes(StandardCharsets.UTF_8));
    }

    // ---- events ----

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSwitch(ProfileSwitchEvent event) {
        Player player = event.getPlayer();
        UUID was = current.remove(player.getUniqueId());
        if (was != null && !event.isJoin()) {
            depart(player.getUniqueId(), was);
        }
        arrive(player, event.getTo(), 0);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID player = event.getPlayer().getUniqueId();
        UUID was = current.remove(player);
        if (was != null) {
            depart(player, was);
        }
    }

    /**
     * Deletes the owner's Garden with their profile. Coop members removed by the delete keep theirs until
     * {@link #paidOut} says which profile it goes to.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onProfileDelete(ProfileDeleteEvent event) {
        delete(event.getOwner(), event.getProfileId(), "their profile was deleted");
    }

    /**
     * A removed coop member was given what they had on the coop, on another of their profiles: their Garden
     * goes with it, unless that profile already has one. Safe to repeat.
     */
    public void paidOut(UUID player, UUID from, UUID to) {
        UUID garden = ids.get(new Key(player, from));
        if (garden == null || from.equals(to)) {
            return;
        }
        if (!inUse.test(garden)) {
            forget(garden);
            saveLater();
            return;
        }
        UUID there = ids.get(new Key(player, to));
        if (there != null && inUse.test(there)) {
            logger.info("Garden " + garden + " of " + player + " on coop profile " + from + " is kept but not moved: "
                    + "their profile " + to + " already has a Garden.");
            return;
        }
        assign(garden, player, to);
        UUID empty = ids.get(new Key(player, from));
        if (empty != null) {
            forget(empty);
            saveLater();
        }
        logger.info("Moved the Garden of " + player + " from coop profile " + from + " to their profile " + to + ".");
    }

    /** Deletes the Garden of one player on one profile, if there is one and the config allows it. */
    public void delete(UUID player, UUID profile, String why) {
        Key key = new Key(player, profile);
        UUID garden = ids.get(key);
        if (garden == null) {
            return;
        }
        if (!deleteWithProfile) {
            logger.info("Garden " + garden + " of " + player + " is kept although " + why
                    + " (profiles.delete-garden-with-profile is off).");
            return;
        }
        if (current.remove(player, garden)) {
            depart(player, garden);                   // the switch away from it has yet to come
        }
        if (!inUse.test(garden)) {
            forget(garden);
            saveLater();
            return;
        }
        // from here it is nobody's: the same player on the same profile again starts a new one
        ids.remove(key, garden);
        last.values().removeIf(garden::equals);
        deleting.put(garden, why);
        saveNow();
        runDelete(garden, why);
    }

    /** Finishes deletes that failed or were cut short. Only once worlds can be read. */
    public void retryDeletes() {
        for (Map.Entry<UUID, String> entry : Map.copyOf(deleting).entrySet()) {
            runDelete(entry.getKey(), entry.getValue());
        }
    }

    private void runDelete(UUID garden, String why) {
        if (!deletingNow.add(garden)) {
            return;
        }
        UUID player = playerOf(garden);
        deletion.apply(garden, why).whenComplete((ignored, error) -> {
            deletingNow.remove(garden);
            Runnable finish = () -> {
                if (error != null) {
                    logger.log(Level.WARNING, "Could not delete Garden " + garden + " of " + player + " (" + why
                            + "); it is tried again on the next start or reload", error);
                    return;
                }
                forget(garden);
                saveNow();
                logger.info("Deleted Garden " + garden + " of " + player + ": " + why + ".");
            };
            if (Bukkit.isPrimaryThread()) {
                finish.run();
            } else if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, finish);
            }
        });
    }

    // ---- resolution ----

    // the profile list may only have been readable after the join gave up on it
    private void retry(Player player) {
        HostProfiles profiles = host.get();
        UUID profile = profiles == null ? null : profiles.activeProfile(player.getUniqueId());
        if (profile != null && !resolving.contains(player.getUniqueId())) {
            arrive(player, profile, 0);
        }
    }

    private void arrive(Player player, UUID profile, int attempt) {
        UUID uuid = player.getUniqueId();
        if (!open || !player.isOnline()) {
            return;
        }
        HostProfiles profiles = host.get();
        if (profiles != null && !profile.equals(profiles.activeProfile(uuid))) {
            return;                                    // switched again while we waited
        }
        if (pending.contains(uuid)) {
            if (profiles == null) {
                return;
            }
            List<Profile> list = profiles.peekProfiles(uuid);
            if (list == null) {
                if (attempt < LIST_ATTEMPTS && resolving.add(uuid)) {
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        resolving.remove(uuid);
                        arrive(player, profile, attempt + 1);
                    }, 10L);
                } else if (attempt >= LIST_ATTEMPTS) {
                    logger.warning("Could not read " + player.getName() + "'s profiles to give their Garden to one;"
                            + " trying again when they next join or switch profile.");
                }
                return;
            }
            UUID chosen = pickProfile(uuid, list);
            if (chosen == null) {
                return;                                // no profile yet; their Garden waits for one
            }
            assignLegacy(uuid, chosen, player.getName());
        }
        UUID garden = gardenFor(uuid, profile);
        if (!owners.containsKey(garden)) {
            record(garden, new Key(uuid, profile));
            if (garden.equals(derive(uuid, profile))) {
                saveLater();
            } else {
                saveNow();                             // a random id is only known from the file
            }
        }
        current.put(uuid, garden);
        if (!garden.equals(last.put(uuid, garden))) {
            saveLater();
        }
        for (BiConsumer<Player, UUID> action : arrivals) {
            try {
                action.accept(player, garden);
            } catch (RuntimeException failed) {
                logger.log(Level.WARNING, "A Garden arrival step failed for " + player.getName(), failed);
            }
        }
    }

    private void depart(UUID player, UUID garden) {
        for (BiConsumer<UUID, UUID> action : departures) {
            try {
                action.accept(player, garden);
            } catch (RuntimeException failed) {
                logger.log(Level.WARNING, "A Garden departure step failed for " + player, failed);
            }
        }
    }

    private void assignLegacy(UUID player, UUID profile, String name) {
        pending.remove(player);
        record(player, new Key(player, profile));
        logger.info("Gave " + name + "'s Garden (made before Gardens belonged to profiles) to their profile " + profile
                + "; their other profiles start with a new Garden.");
        saveNow();
    }

    /**
     * Which of a player's profiles gets the Garden they had before Gardens belonged to profiles: the oldest one
     * that is not Ironman, or the oldest one if all are Ironman. A profile's age, for this player, is when they
     * joined it (coop members) or when it was made (its owner). Null if they have none.
     */
    public static @Nullable UUID pickProfile(UUID player, List<Profile> profiles) {
        Comparator<Profile> oldest = Comparator.comparingLong((Profile p) -> since(player, p))
                .thenComparing(p -> p.id().toString());
        Profile best = profiles.stream().filter(p -> p.gamemode() != Gamemode.IRONMAN).min(oldest)
                .orElseGet(() -> profiles.stream().min(oldest).orElse(null));
        return best == null ? null : best.id();
    }

    private static long since(UUID player, Profile profile) {
        if (player.equals(profile.owner())) {
            return profile.createdAt();
        }
        ProfileMember member = profile.member(player);
        return member != null && member.joinedAt() > 0 ? Math.max(member.joinedAt(), profile.createdAt())
                : profile.createdAt();
    }

    // ---- persistence ----

    private volatile boolean saveQueued;

    // off the main thread: the file has a line for everyone who ever played
    private void saveLater() {
        if (saveQueued || !plugin.isEnabled()) {
            if (!plugin.isEnabled()) {
                saveNow();
            }
            return;
        }
        saveQueued = true;
        Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> {
            saveQueued = false;
            saveNow();
        }, 100L);
    }

    /** Written atomically. Synchronized so a shutdown write and a queued one cannot interleave. */
    public synchronized boolean saveNow() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(List.of(
                "Which Garden belongs to which player and profile. Written by RoyalGarden; do not edit while the",
                "server runs. A Garden whose id is the player's own UUID is the one they had before Gardens",
                "belonged to profiles. 'pending' lists those not yet given to a profile (done when they join)."));
        for (Map.Entry<UUID, Key> entry : new java.util.TreeMap<>(owners).entrySet()) {
            yaml.set("gardens." + entry.getKey() + ".player", entry.getValue().player().toString());
            yaml.set("gardens." + entry.getKey() + ".profile", entry.getValue().profile().toString());
        }
        List<String> waiting = new ArrayList<>();
        for (UUID player : new java.util.TreeSet<>(pending)) {
            waiting.add(player.toString());
        }
        yaml.set("pending", waiting);
        for (Map.Entry<UUID, String> entry : new java.util.TreeMap<>(deleting).entrySet()) {
            yaml.set("deleting." + entry.getKey(), entry.getValue());
        }
        for (Map.Entry<UUID, UUID> entry : new java.util.TreeMap<>(last).entrySet()) {
            yaml.set("last." + entry.getKey(), entry.getValue().toString());
        }
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("could not create " + parent);
            }
            GardenStore.writeAtomically(file.toPath(), yaml.saveToString());
            return true;
        } catch (IOException failed) {
            logger.log(Level.SEVERE, "Could not write " + FILE + "; Garden ownership changes since the last write"
                    + " are only in memory", failed);
            return false;
        }
    }

    // ---- used by the one-time move ----

    /** Players with a pre-profile Garden still waiting to be given to a profile. */
    public Set<UUID> pending() {
        return Set.copyOf(pending);
    }

    private static @Nullable UUID uuid(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }

    /** UUIDs named by {@code <uuid>.yml} files in {@code dir}, for finding pre-profile data. */
    public static Set<UUID> idsIn(File dir) {
        Set<UUID> out = new HashSet<>();
        File[] files = dir.listFiles((d, name) -> name.endsWith(".yml"));
        if (files != null) {
            for (File f : files) {
                UUID id = uuid(f.getName().substring(0, f.getName().length() - 4));
                if (id != null) {
                    out.add(id);
                }
            }
        }
        return out;
    }
}
