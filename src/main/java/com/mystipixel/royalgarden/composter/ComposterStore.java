package com.mystipixel.royalgarden.composter;

import com.mystipixel.royalgarden.storage.GardenRecords;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import com.mystipixel.royalgarden.garden.PeekCache;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Each player's Composter, one YAML per player under {@code composter/}. Per player, not per Garden, so
 * {@code /garden reset} never takes paid upgrades. Written on every change: inserting and collecting move
 * items, and a lost write would duplicate or lose them. Concurrent because placeholders read it off the
 * main thread. An unparseable file is copied aside and the player held read-only.
 */
public final class ComposterStore {

    /** Items on their way in or out: see {@link com.mystipixel.royalgarden.garden.ItemMoves}. */
    record Move(What what, double amount, UUID profile) {
        enum What { MATTER, FUEL, COLLECT }
    }

    /** Mutable; save it through {@link #save} after changing it. */
    public static final class Data {
        private volatile double matter;
        private volatile double fuel;
        private volatile long stored;
        private volatile long progress;
        private volatile long lastTick;
        private volatile long made;
        private volatile long collected;
        private final Map<String, Integer> upgrades = new ConcurrentHashMap<>();
        private final Map<String, Move> moves = new LinkedHashMap<>();
        // the moves made since this was loaded
        private final Set<String> begun = new HashSet<>();
        int saving;

        /** Moves of items that may not be saved with the player yet, oldest first. */
        Map<String, Move> moves() {
            return moves;
        }

        Set<String> begun() {
            return begun;
        }

        /** Nothing in it, made by it or bought for it. */
        public boolean untouched() {
            return matter <= 0 && fuel <= 0 && stored <= 0 && made <= 0 && moves.isEmpty()
                    && upgrades.values().stream().allMatch(n -> n <= 0);
        }

        public ComposterMath.State state() {
            return new ComposterMath.State(matter, fuel, stored, progress);
        }

        public void apply(ComposterMath.State state) {
            this.matter = state.matter();
            this.fuel = state.fuel();
            this.stored = state.stored();
            this.progress = state.progress();
        }

        public double matter() {
            return matter;
        }

        public void setMatter(double matter) {
            this.matter = Math.max(0, matter);
        }

        public double fuel() {
            return fuel;
        }

        public void setFuel(double fuel) {
            this.fuel = Math.max(0, fuel);
        }

        public long stored() {
            return stored;
        }

        public void setStored(long stored) {
            this.stored = Math.max(0, stored);
        }

        /** When the Composter was last caught up, or 0 if never. */
        public long lastTick() {
            return lastTick;
        }

        public void setLastTick(long when) {
            this.lastTick = when;
        }

        /** Bonus included. */
        public long made() {
            return made;
        }

        public void addMade(long amount) {
            this.made += Math.max(0, amount);
        }

        public long collected() {
            return collected;
        }

        public void setCollected(long collected) {
            this.collected = Math.max(0, collected);
        }

        public int level(String upgrade) {
            return upgrades.getOrDefault(upgrade, 0);
        }

        public void setLevel(String upgrade, int level) {
            if (level <= 0) {
                upgrades.remove(upgrade);
            } else {
                upgrades.put(upgrade, level);
            }
        }
    }

    private final GardenRecords records;
    private final Logger logger;
    private final Map<UUID, Data> cache = new ConcurrentHashMap<>();
    private final PeekCache<Data> peeked = new PeekCache<>();
    private final Set<UUID> unreadable = ConcurrentHashMap.newKeySet();

    public ComposterStore(GardenRecords records, Logger logger) {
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

    private Data read(UUID player, boolean keep) {
        Data data = new Data();
        YamlConfiguration yaml;
        try {
            yaml = GardenRecords.parse(keep ? records.load(Kind.COMPOSTER, player) : records.peek(Kind.COMPOSTER, player));
            if (yaml == null) {
                return data;
            }
        } catch (IOException | InvalidConfigurationException broken) {
            if (!keep) {
                return data;
            }
            String aside = records.keepBroken(Kind.COMPOSTER, player);
            logger.severe("The Composter of " + player + " could not be read (" + broken.getMessage()
                    + "); a copy is at " + aside + " and it will not change until it is fixed.");
            unreadable.add(player);
            return data;
        }
        data.matter = Math.max(0, yaml.getDouble("organic-matter", 0));
        data.fuel = Math.max(0, yaml.getDouble("fuel", 0));
        data.stored = Math.max(0, yaml.getLong("stored", 0));
        data.progress = Math.max(0, yaml.getLong("progress", 0));
        data.lastTick = yaml.getLong("last-tick", 0);
        data.made = yaml.getLong("stats.made", 0);
        data.collected = yaml.getLong("stats.collected", 0);
        ConfigurationSection levels = yaml.getConfigurationSection("upgrades");
        if (levels != null) {
            for (String upgrade : levels.getKeys(false)) {
                data.setLevel(upgrade, levels.getInt(upgrade));
            }
        }
        ConfigurationSection moves = yaml.getConfigurationSection("moves");
        if (moves != null) {
            for (String id : moves.getKeys(false)) {
                try {
                    data.moves.put(id, new Move(Move.What.valueOf(moves.getString(id + ".what")),
                            moves.getDouble(id + ".amount"), UUID.fromString(moves.getString(id + ".profile"))));
                } catch (RuntimeException malformed) {
                    logger.warning("The Composter of " + player + ": ignoring malformed move '" + id + "'.");
                }
            }
        }
        return data;
    }

    /** Written before it returns. Returns false if it could not be written, so the caller can undo. */
    public boolean save(UUID player) {
        String contents = snapshot(player);
        if (contents == null) {
            return false;
        }
        try {
            records.writeNow(Kind.COMPOSTER, player, contents);
            return true;
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Could not save the Composter of " + player, e);
            return false;
        }
    }

    /** Queued on the writer thread; for the timed Compost run, where nothing is paid or taken. */
    public void saveLater(UUID player) {
        String contents = snapshot(player);
        if (contents != null) {
            records.write(Kind.COMPOSTER, player, contents, null);
        }
    }

    // the file's new text, or null when there is nothing that may be saved
    private String snapshot(UUID player) {
        Data data = cache.get(player);
        if (data == null || unreadable.contains(player)) {
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("organic-matter", data.matter);
        yaml.set("fuel", data.fuel);
        yaml.set("stored", data.stored);
        yaml.set("progress", data.progress);
        yaml.set("last-tick", data.lastTick);
        yaml.set("stats.made", data.made);
        yaml.set("stats.collected", data.collected);
        for (Map.Entry<String, Integer> entry : data.upgrades.entrySet()) {
            yaml.set("upgrades." + entry.getKey(), entry.getValue());
        }
        data.moves.forEach((id, move) -> {
            yaml.set("moves." + id + ".what", move.what().name());
            yaml.set("moves." + id + ".amount", move.amount());
            yaml.set("moves." + id + ".profile", String.valueOf(move.profile()));
        });
        return yaml.saveToString();
    }

    public void saveAll() {
        for (UUID player : Set.copyOf(cache.keySet())) {
            save(player);
        }
    }

    public Set<UUID> loaded() {
        return Set.copyOf(cache.keySet());
    }

    /** Admin: empties the Composter and its upgrades. The file is moved aside, not deleted. */
    public void reset(UUID player) {
        if (!records.ready(player)) {
            return;
        }
        cache.put(player, new Data());
        unreadable.remove(player);
        peeked.forget(player);
        records.reset(Kind.COMPOSTER, player);
    }

    public void unload(UUID player) {
        saveLater(player);
        cache.remove(player);
        unreadable.remove(player);
        peeked.forget(player);
    }
}
