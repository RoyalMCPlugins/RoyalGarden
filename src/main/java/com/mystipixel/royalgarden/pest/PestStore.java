package com.mystipixel.royalgarden.pest;

import com.mystipixel.royalgarden.storage.GardenRecords;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import com.mystipixel.royalgarden.garden.GardenLayout;
import com.mystipixel.royalgarden.garden.PeekCache;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Pests per player, one YAML per player under {@code pests/}: live pests and kills. The live record lets
 * counts and caps hold while chunks are unloaded; the world stays the judge, so an entity loading without
 * a record is adopted if there is room (removed if not), and a record whose chunk loads without its entity
 * is dropped. Saved on every change, on the writer thread; concurrent because placeholders read it off
 * the main thread. An unparseable file is copied aside and the player held read-only.
 */
public final class PestStore {

    /**
     * One pest alive in a Garden.
     *
     * @param plot    the plot it belongs to, packed {@code pz * grid + px}
     * @param crop    the crop being farmed when it came, or blank
     */
    public record Alive(String type, int plot, String crop, double x, double y, double z, long spawned) {
    }

    /** Mutable; save it through {@link #save} after changing it. */
    public static final class Data {
        private final Map<UUID, Alive> alive = new ConcurrentHashMap<>();
        private final Map<String, Long> killsByType = new ConcurrentHashMap<>();
        // plot -> when its spray wears off, and plot -> pests its trap can still catch
        private final Map<Integer, Long> sprayed = new ConcurrentHashMap<>();
        private final Map<Integer, Integer> traps = new ConcurrentHashMap<>();
        private volatile long kills;
        private volatile long lastSpawn;
        private volatile long clearedAt;

        /** By entity id. A live view: copy it to iterate while changing. */
        public Map<UUID, Alive> alive() {
            return alive;
        }

        public void addAlive(UUID entity, Alive pest) {
            alive.put(entity, pest);
        }

        public Alive removeAlive(UUID entity) {
            return alive.remove(entity);
        }

        public void clearAlive() {
            alive.clear();
        }

        public Map<Integer, Integer> counts() {
            Map<Integer, Integer> out = new HashMap<>();
            for (Alive pest : alive.values()) {
                out.merge(pest.plot(), 1, Integer::sum);
            }
            return out;
        }

        public int count(int plot) {
            int count = 0;
            for (Alive pest : alive.values()) {
                if (pest.plot() == plot) {
                    count++;
                }
            }
            return count;
        }

        public int total() {
            return alive.size();
        }

        public boolean isSprayed(int plot, long now) {
            return sprayedUntil(plot) > now;
        }

        /** Epoch milliseconds; 0 if never. */
        public long sprayedUntil(int plot) {
            return sprayed.getOrDefault(plot, 0L);
        }

        public void setSprayedUntil(int plot, long until) {
            if (until > 0) {
                sprayed.put(plot, until);
            } else {
                sprayed.remove(plot);
            }
        }

        /** Pests the trap on this plot can still catch; 0 if there is none. */
        public int traps(int plot) {
            return traps.getOrDefault(plot, 0);
        }

        public void setTraps(int plot, int catches) {
            if (catches > 0) {
                traps.put(plot, catches);
            } else {
                traps.remove(plot);
            }
        }

        public long kills() {
            return kills;
        }

        public long kills(String type) {
            return killsByType.getOrDefault(type, 0L);
        }

        public void recordKill(String type) {
            kills++;
            killsByType.merge(type, 1L, Long::sum);
        }

        public void resetStats() {
            kills = 0;
            killsByType.clear();
        }

        /** For the cooldown; 0 if none ever has. */
        public long lastSpawn() {
            return lastSpawn;
        }

        public void setLastSpawn(long when) {
            this.lastSpawn = when;
        }

        /** A tagged pest from before this is never taken back in. */
        public long clearedAt() {
            return clearedAt;
        }

        public void setClearedAt(long when) {
            this.clearedAt = when;
        }
    }

    private final GardenRecords records;
    private final Logger logger;
    private final Map<UUID, Data> cache = new ConcurrentHashMap<>();
    private final PeekCache<Data> peeked = new PeekCache<>();
    private final Set<UUID> unreadable = ConcurrentHashMap.newKeySet();

    public PestStore(GardenRecords records, Logger logger) {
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
            yaml = GardenRecords.parse(keep ? records.load(Kind.PESTS, player) : records.peek(Kind.PESTS, player));
            if (yaml == null) {
                return data;
            }
        } catch (IOException | InvalidConfigurationException broken) {
            if (!keep) {
                return data;
            }
            String aside = records.keepBroken(Kind.PESTS, player);
            logger.severe("The pests of " + player + " could not be read (" + broken.getMessage()
                    + "); a copy is at " + aside + " and they will not change until it is fixed.");
            unreadable.add(player);
            return data;
        }
        data.kills = Math.max(0, yaml.getLong("stats.kills", 0));
        ConfigurationSection byType = yaml.getConfigurationSection("stats.by-type");
        if (byType != null) {
            for (String type : byType.getKeys(false)) {
                long count = byType.getLong(type);
                if (count > 0) {
                    data.killsByType.put(type, count);
                }
            }
        }
        data.lastSpawn = yaml.getLong("last-spawn", 0);
        data.clearedAt = yaml.getLong("cleared-at", 0);
        for (String tool : new String[]{"sprayed", "traps"}) {
            ConfigurationSection plots = yaml.getConfigurationSection(tool);
            if (plots == null) {
                continue;
            }
            for (String name : plots.getKeys(false)) {
                int[] plot = GardenLayout.parsePlot(name);
                if (plot == null) {
                    continue;
                }
                if (tool.equals("traps")) {
                    data.setTraps(pack(plot[0], plot[1]), plots.getInt(name));
                } else if (plots.getLong(name) > System.currentTimeMillis()) {
                    data.setSprayedUntil(pack(plot[0], plot[1]), plots.getLong(name));
                }
            }
        }
        ConfigurationSection alive = yaml.getConfigurationSection("alive");
        if (alive != null) {
            for (String key : alive.getKeys(false)) {
                ConfigurationSection pest = alive.getConfigurationSection(key);
                int[] plot = pest == null ? null : GardenLayout.parsePlot(pest.getString("plot"));
                UUID entity;
                try {
                    entity = UUID.fromString(key);
                } catch (IllegalArgumentException notAnId) {
                    continue;
                }
                if (plot == null) {
                    continue;                      // a plot the board no longer has
                }
                data.alive.put(entity, new Alive(pest.getString("type", ""), pack(plot[0], plot[1]),
                        pest.getString("crop", ""), pest.getDouble("x"), pest.getDouble("y"), pest.getDouble("z"),
                        pest.getLong("spawned", 0)));
            }
        }
        return data;
    }

    /** Queued on the writer thread. Returns false if there is nothing that may be saved. */
    public boolean save(UUID player) {
        String contents = snapshot(player);
        if (contents == null) {
            return false;
        }
        records.write(Kind.PESTS, player, contents, null);
        return true;
    }

    /** Written before it returns, for a change a reward is paid on. Returns false if it could not be written. */
    public boolean saveNow(UUID player) {
        String contents = snapshot(player);
        if (contents == null) {
            return false;
        }
        try {
            records.writeNow(Kind.PESTS, player, contents);
            return true;
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Could not save the pests of " + player, e);
            return false;
        }
    }

    // the file's new text, or null when there is nothing that may be saved
    private String snapshot(UUID player) {
        Data data = cache.get(player);
        if (data == null || unreadable.contains(player)) {
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("stats.kills", data.kills);
        for (Map.Entry<String, Long> entry : data.killsByType.entrySet()) {
            yaml.set("stats.by-type." + entry.getKey(), entry.getValue());
        }
        yaml.set("last-spawn", data.lastSpawn);
        yaml.set("cleared-at", data.clearedAt);
        data.sprayed.forEach((plot, until) -> yaml.set("sprayed." + plotName(plot), until));
        data.traps.forEach((plot, catches) -> yaml.set("traps." + plotName(plot), catches));
        for (Map.Entry<UUID, Alive> entry : data.alive.entrySet()) {
            Alive pest = entry.getValue();
            String path = "alive." + entry.getKey();
            yaml.set(path + ".type", pest.type());
            yaml.set(path + ".plot", plotName(pest.plot()));
            yaml.set(path + ".crop", pest.crop());
            yaml.set(path + ".x", pest.x());
            yaml.set(path + ".y", pest.y());
            yaml.set(path + ".z", pest.z());
            yaml.set(path + ".spawned", pest.spawned());
        }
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

    /** Skipped while their Garden is still loaded, since its pests are still being watched. */
    public void unload(UUID player) {
        save(player);
        cache.remove(player);
        unreadable.remove(player);
        peeked.forget(player);
    }

    public static int pack(int px, int pz) {
        return pz * GardenLayout.grid() + px;
    }

    public static int px(int plot) {
        return plot % GardenLayout.grid();
    }

    public static int pz(int plot) {
        return plot / GardenLayout.grid();
    }

    public static String plotName(int plot) {
        return GardenLayout.plotName(px(plot), pz(plot));
    }
}
