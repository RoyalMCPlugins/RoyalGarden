package com.mystipixel.royalgarden.visitor;

import com.mystipixel.royalgarden.storage.GardenRecords;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import com.mystipixel.royalgarden.garden.PeekCache;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Each player's visitors, one YAML per player under {@code visitors/}. Every change is written straight
 * away: accepting takes items, and a lost write would let the same visitor be paid twice. An unparseable
 * file is copied aside and the player held read-only.
 */
public final class VisitorStore {

    /** A visitor who got their items but has not paid yet: see {@link com.mystipixel.royalgarden.garden.ItemMoves}. */
    record Taken(Offer offer, UUID profile) {
    }

    /** Mutable; save it through {@link #save} after changing it. */
    public static final class Data {
        private final LinkedHashMap<String, Offer> queue = new LinkedHashMap<>();
        private final Map<String, Long> servedBy = new ConcurrentHashMap<>();
        private final Map<String, Taken> taken = new LinkedHashMap<>();
        // the ones since this was loaded
        private final Set<String> begun = new HashSet<>();
        int saving;
        private long lastArrival;
        private long lastSeen;
        private long served;
        private long refused;
        private long copper;

        Map<String, Taken> taken() {
            return taken;
        }

        Set<String> begun() {
            return begun;
        }

        /** In arrival order. */
        public List<Offer> queue() {
            return List.copyOf(queue.values());
        }

        public int queued() {
            return queue.size();
        }

        public Offer offer(String id) {
            return id == null ? null : queue.get(id);
        }

        public boolean waiting(String visitor) {
            for (Offer offer : queue.values()) {
                if (offer.visitor().equals(visitor)) {
                    return true;
                }
            }
            return false;
        }

        public void add(Offer offer) {
            queue.put(offer.id(), offer);
        }

        public Offer remove(String id) {
            return queue.remove(id);
        }

        public void clearQueue() {
            queue.clear();
        }

        public long lastArrival() {
            return lastArrival;
        }

        public void setLastArrival(long when) {
            this.lastArrival = when;
        }

        /** When the player last left, or 0 while they are online. */
        public long lastSeen() {
            return lastSeen;
        }

        public void setLastSeen(long when) {
            this.lastSeen = when;
        }

        public long served() {
            return served;
        }

        public long served(String visitor) {
            return servedBy.getOrDefault(visitor, 0L);
        }

        /** Visitors served at least once. */
        public int unique() {
            return servedBy.size();
        }

        public long refused() {
            return refused;
        }

        public long copper() {
            return copper;
        }

        public void recordServed(String visitor, long copperPaid) {
            served++;
            servedBy.merge(visitor, 1L, Long::sum);
            copper += Math.max(0, copperPaid);
        }

        void unrecordServed(String visitor, long copperPaid) {
            served--;
            servedBy.computeIfPresent(visitor, (id, count) -> count <= 1 ? null : count - 1);
            copper -= Math.max(0, copperPaid);
        }

        public void recordRefused() {
            refused++;
        }

        /** Admin: clears the counts; the queue and clock are left alone. */
        public void resetStats() {
            served = 0;
            refused = 0;
            copper = 0;
            servedBy.clear();
        }
    }

    private final GardenRecords records;
    private final Logger logger;
    // Concurrent: placeholders are often asked for off the main thread (scoreboards, tab lists).
    private final Map<UUID, Data> cache = new ConcurrentHashMap<>();
    private final PeekCache<Data> peeked = new PeekCache<>();
    private final Set<UUID> unreadable = ConcurrentHashMap.newKeySet();

    public VisitorStore(GardenRecords records, Logger logger) {
        this.records = records;
        this.logger = logger;
    }

    /** Whether anything may be charged or paid out for it now; see {@link GardenRecords#mayPay}. */
    public boolean mayPay(UUID player) {
        return records.mayPay(player);
    }

    /** Read from disk the first time. */
    public Data get(UUID player) {
        Data cached = cache.get(player);
        if (cached != null) {
            return cached;
        }
        // not kept: another server may have it, so what is read later must be fresh
        return records.ready(player) ? cache.computeIfAbsent(player, id -> read(id, true)) : new Data();
    }

    /**
     * Read-only view for placeholders about offline players: the cached copy, or a copy read from disk at most
     * 30 seconds ago. Never write through it.
     */
    public Data peek(UUID player) {
        Data cached = cache.get(player);
        if (cached != null) {
            return cached;
        }
        return records.known(player) ? peeked.get(player, id -> read(id, false)) : new Data();
    }

    /** True if theirs could not be read, or another server has their Garden, so nothing of theirs may change. */
    public boolean readOnly(UUID player) {
        if (!records.ready(player)) {
            return true;
        }
        get(player);
        return unreadable.contains(player);
    }

    // keep: whether the result will be cached. Only then is a broken file copied aside and marked
    // read-only, so repeated peeks copy nothing.
    private Data read(UUID player, boolean keep) {
        Data data = new Data();
        YamlConfiguration yaml;
        try {
            yaml = GardenRecords.parse(keep ? records.load(Kind.VISITORS, player) : records.peek(Kind.VISITORS, player));
            if (yaml == null) {
                return data;
            }
        } catch (IOException | InvalidConfigurationException broken) {
            if (!keep) {
                return data;
            }
            String aside = records.keepBroken(Kind.VISITORS, player);
            logger.severe("Visitors for " + player + " could not be read (" + broken.getMessage() + "); a copy "
                    + "is at " + aside + " and they will not change until it is fixed.");
            unreadable.add(player);
            return data;
        }
        data.lastArrival = yaml.getLong("last-arrival", 0);
        data.lastSeen = yaml.getLong("last-seen", 0);
        data.served = yaml.getLong("stats.served", 0);
        data.refused = yaml.getLong("stats.refused", 0);
        data.copper = yaml.getLong("stats.copper", 0);
        ConfigurationSection by = yaml.getConfigurationSection("stats.by-visitor");
        if (by != null) {
            for (String visitor : by.getKeys(false)) {
                data.servedBy.put(visitor, by.getLong(visitor));
            }
        }
        ConfigurationSection queue = yaml.getConfigurationSection("queue");
        if (queue != null) {
            for (String id : queue.getKeys(false)) {
                Offer offer = read(player, id, queue.getConfigurationSection(id));
                if (offer != null) {
                    data.add(offer);
                }
            }
        }
        ConfigurationSection taken = yaml.getConfigurationSection("taken");
        if (taken != null) {
            for (String id : taken.getKeys(false)) {
                Offer offer = read(player, taken.getString(id + ".id"), taken.getConfigurationSection(id));
                try {
                    if (offer != null) {
                        data.taken.put(id, new Taken(offer, UUID.fromString(taken.getString(id + ".profile"))));
                    }
                } catch (RuntimeException malformed) {
                    logger.warning("Visitors for " + player + ": ignoring malformed entry '" + id + "'.");
                }
            }
        }
        return data;
    }

    private Offer read(UUID player, String id, ConfigurationSection o) {
        if (id == null || o == null || o.getString("visitor") == null) {
            return null;
        }
        List<Offer.Wanted> items = new ArrayList<>();
        // "amount|item|name": items can hold ':' and '.', which YAML keys cannot.
        for (String line : o.getStringList("items")) {
            String[] parts = line.split("\\|", 3);
            try {
                items.add(new Offer.Wanted(parts[1], Long.parseLong(parts[0]), parts.length > 2 ? parts[2] : ""));
            } catch (RuntimeException malformed) {
                logger.warning("Visitors for " + player + ": ignoring malformed item '" + line + "'.");
            }
        }
        return items.isEmpty() ? null : new Offer(id, o.getString("visitor"), List.copyOf(items), o.getLong("copper"),
                o.getLong("xp"), o.getLong("arrived"));
    }

    private static void write(YamlConfiguration yaml, String path, Offer offer) {
        yaml.set(path + ".visitor", offer.visitor());
        yaml.set(path + ".arrived", offer.arrived());
        yaml.set(path + ".copper", offer.copper());
        yaml.set(path + ".xp", offer.xp());
        List<String> items = new ArrayList<>();
        for (Offer.Wanted wanted : offer.items()) {
            items.add(wanted.amount() + "|" + wanted.item() + "|" + wanted.name());
        }
        yaml.set(path + ".items", items);
    }

    /** As {@link #save}, for a caller that takes its change back: false if it could not be written. */
    public boolean saveNow(UUID player) {
        String contents = snapshot(player);
        if (contents == null) {
            return false;
        }
        try {
            records.writeNow(Kind.VISITORS, player, contents);
            return true;
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Could not save visitors for " + player, e);
            return false;
        }
    }

    /** Written before it returns, as serving a visitor pays out right after. */
    public void save(UUID player) {
        String contents = snapshot(player);
        if (contents == null) {
            return;
        }
        try {
            records.writeNow(Kind.VISITORS, player, contents);
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Could not save visitors for " + player, e);
            records.write(Kind.VISITORS, player, contents, null);     // no caller takes its change back
        }
    }

    /** Queued on the writer thread; for arrivals and other changes nothing is paid on. */
    public void saveLater(UUID player) {
        String contents = snapshot(player);
        if (contents != null) {
            records.write(Kind.VISITORS, player, contents, null);
        }
    }

    // the file's new text, or null when there is nothing that may be saved
    private String snapshot(UUID player) {
        Data data = cache.get(player);
        if (data == null || unreadable.contains(player)) {
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("last-arrival", data.lastArrival);
        yaml.set("last-seen", data.lastSeen);
        for (Offer offer : data.queue.values()) {
            write(yaml, "queue." + offer.id(), offer);
        }
        data.taken.forEach((id, taken) -> {
            write(yaml, "taken." + id, taken.offer());
            yaml.set("taken." + id + ".id", taken.offer().id());
            yaml.set("taken." + id + ".profile", String.valueOf(taken.profile()));
        });
        yaml.set("stats.served", data.served);
        yaml.set("stats.refused", data.refused);
        yaml.set("stats.copper", data.copper);
        for (Map.Entry<String, Long> entry : data.servedBy.entrySet()) {
            yaml.set("stats.by-visitor." + entry.getKey(), entry.getValue());
        }
        return yaml.saveToString();
    }

    public void saveAll() {
        for (UUID player : Set.copyOf(cache.keySet())) {
            save(player);
        }
    }

    public void unload(UUID player) {
        saveLater(player);
        cache.remove(player);
        unreadable.remove(player);
        peeked.forget(player);
    }
}
