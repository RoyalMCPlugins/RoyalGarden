package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.api.ProfileDeleteEvent;
import com.mystipixel.royalskyblock.api.ProfileSwitchEvent;
import com.mystipixel.royalskyblock.api.RoyalSkyblockApi;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import org.bukkit.Bukkit;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Function;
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
    // player -> profile their pre-profile Garden (id = their UUID) was given to
    private final Map<UUID, UUID> legacy = new ConcurrentHashMap<>();
    // players whose pre-profile Garden has not been given to a profile yet
    private final Set<UUID> pending = ConcurrentHashMap.newKeySet();
    // player -> the Garden they were last on, for admin commands about players who are offline
    private final Map<UUID, UUID> last = new ConcurrentHashMap<>();
    private final Set<UUID> resolving = ConcurrentHashMap.newKeySet();

    private final List<BiConsumer<Player, UUID>> arrivals = new CopyOnWriteArrayList<>();
    private final List<BiConsumer<UUID, UUID>> departures = new CopyOnWriteArrayList<>();
    private final List<Function<UUID, java.util.concurrent.CompletableFuture<?>>> deletions = new CopyOnWriteArrayList<>();

    private Supplier<HostProfiles> host = () -> null;
    private boolean deleteWithProfile = true;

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
                    owners.put(garden, new Key(player, profile));
                }
            }
        }
        for (Map.Entry<UUID, Key> entry : owners.entrySet()) {
            if (entry.getKey().equals(entry.getValue().player())) {
                legacy.put(entry.getValue().player(), entry.getValue().profile());
            }
        }
        for (String raw : yaml.getStringList("pending")) {
            UUID player = uuid(raw);
            if (player != null && !legacy.containsKey(player)) {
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
     * move runs once. Each is given to a profile when that player next joins.
     */
    public void initialise(Collection<UUID> legacyOwners) {
        pending.addAll(legacyOwners);
        pending.removeAll(legacy.keySet());
        saveNow();
    }

    public void setHost(Supplier<HostProfiles> host) {
        this.host = host == null ? () -> null : host;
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

    /** Asked to delete a Garden whose profile was deleted. The future completes when it is gone. */
    public void onDelete(Function<UUID, java.util.concurrent.CompletableFuture<?>> action) {
        deletions.add(action);
    }

    public void activate() {
        instance = this;
        for (Player online : Bukkit.getOnlinePlayers()) {
            HostProfiles profiles = host.get();
            UUID profile = profiles == null ? null : profiles.activeProfile(online.getUniqueId());
            if (profile != null) {
                arrive(online, profile, 0);            // online across an extension reload
            }
        }
    }

    public void deactivate() {
        if (instance == this) {
            instance = null;
        }
        saveNow();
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
        return owners.pending.contains(player) || owners.legacy.containsKey(player) ? player : null;
    }

    /** Every Garden id recorded for this player, one per profile they have had a Garden on. */
    public static List<UUID> allOf(UUID player) {
        GardenOwners owners = instance;
        List<UUID> out = new ArrayList<>();
        if (owners == null || player == null) {
            return out;
        }
        for (Map.Entry<UUID, Key> entry : owners.owners.entrySet()) {
            if (entry.getValue().player().equals(player)) {
                out.add(entry.getKey());
            }
        }
        if (owners.pending.contains(player) && !out.contains(player)) {
            out.add(player);
        }
        return out;
    }

    /** The Garden id of (player, profile): the legacy one if that profile was given it, else derived. */
    public UUID gardenFor(UUID player, UUID profile) {
        UUID given = legacy.get(player);
        if (profile.equals(given)) {
            return player;
        }
        return derive(player, profile);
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

    @EventHandler(priority = EventPriority.MONITOR)
    public void onProfileDelete(ProfileDeleteEvent event) {
        List<UUID> gone = new ArrayList<>();
        for (Map.Entry<UUID, Key> entry : owners.entrySet()) {
            if (entry.getValue().profile().equals(event.getProfileId())) {
                gone.add(entry.getKey());
            }
        }
        if (gone.isEmpty()) {
            return;
        }
        if (!deleteWithProfile) {
            logger.info("Profile " + event.getProfileId() + " was deleted; its " + gone.size() + " Garden(s) are kept"
                    + " (profiles.delete-garden-with-profile is off): " + gone);
            return;
        }
        for (UUID garden : gone) {
            Key key = owners.get(garden);
            for (Function<UUID, java.util.concurrent.CompletableFuture<?>> delete : deletions) {
                delete.apply(garden).whenComplete((ignored, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    if (error != null) {
                        logger.log(Level.WARNING, "Could not delete Garden " + garden + " of deleted profile "
                                + event.getProfileId() + "; it is kept", error);
                        return;
                    }
                    if (owners.remove(garden, key)) {
                        if (key != null && garden.equals(key.player())) {
                            legacy.remove(key.player());
                        }
                        last.values().removeIf(garden::equals);
                        saveLater();
                    }
                }));
            }
        }
    }

    // ---- resolution ----

    private void arrive(Player player, UUID profile, int attempt) {
        UUID uuid = player.getUniqueId();
        if (!player.isOnline()) {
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
            owners.put(garden, new Key(uuid, profile));
            saveLater();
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
        legacy.put(player, profile);
        owners.put(player, new Key(player, profile));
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

    private boolean saveQueued;

    private void saveLater() {
        if (saveQueued || !plugin.isEnabled()) {
            if (!plugin.isEnabled()) {
                saveNow();
            }
            return;
        }
        saveQueued = true;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            saveQueued = false;
            saveNow();
        }, 20L);
    }

    /** Written atomically. Synchronized so a shutdown write and a queued one cannot interleave. */
    public synchronized void saveNow() {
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
        for (Map.Entry<UUID, UUID> entry : new java.util.TreeMap<>(last).entrySet()) {
            yaml.set("last." + entry.getKey(), entry.getValue().toString());
        }
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("could not create " + parent);
            }
            GardenStore.writeAtomically(file.toPath(), yaml.saveToString());
        } catch (IOException failed) {
            logger.log(Level.SEVERE, "Could not write " + FILE + "; Garden ownership changes since the last write"
                    + " are only in memory", failed);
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
