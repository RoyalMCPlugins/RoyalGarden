package com.mystipixel.royalgarden.upgrade;

import com.mystipixel.royalgarden.storage.GardenRecords;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import com.mystipixel.royalgarden.garden.PeekCache;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Each player's crop upgrade levels, one YAML per player under {@code upgrades/}. Per player, not per
 * Garden, so {@code /garden reset} never takes them. Written on every change; concurrent because
 * placeholders read it off the main thread.
 */
public final class UpgradeStore {

    private final GardenRecords records;
    private final Logger logger;
    private final Map<UUID, Map<String, Integer>> cache = new ConcurrentHashMap<>();
    private final PeekCache<Map<String, Integer>> peeked = new PeekCache<>();
    private final Set<UUID> unreadable = ConcurrentHashMap.newKeySet();

    public UpgradeStore(GardenRecords records, Logger logger) {
        this.records = records;
        this.logger = logger;
    }

    private Map<String, Integer> levels(UUID player) {
        Map<String, Integer> cached = cache.get(player);
        if (cached != null) {
            return cached;
        }
        // not kept: another server may have it, so what is read later must be fresh
        return records.ready(player) ? cache.computeIfAbsent(player, id -> read(id, true)) : new ConcurrentHashMap<>();
    }

    /** A crop's upgrade level for a player; 0 if never upgraded. */
    public int level(UUID player, String crop) {
        return levels(player).getOrDefault(crop, 0);
    }

    /** {@link #level} without loading an offline player; their file is read at most every 30 seconds. */
    public int peek(UUID player, String crop) {
        Map<String, Integer> cached = cache.get(player);
        if (cached == null) {
            cached = records.known(player) ? peeked.get(player, id -> read(id, false)) : Map.of();
        }
        return cached.getOrDefault(crop, 0);
    }

    /** True if this player's file could not be read, so their levels must not change. */
    public boolean readOnly(UUID player) {
        if (!records.ready(player)) {
            return true;
        }
        levels(player);
        return unreadable.contains(player);
    }

    /**
     * Set a level and save. Returns false if the player's file is unreadable, or if it could not be written,
     * in which case the level is put back as it was.
     */
    public boolean set(UUID player, String crop, int level) {
        if (readOnly(player)) {
            return false;
        }
        Map<String, Integer> levels = levels(player);
        Integer before = levels.get(crop);
        if (level <= 0) {
            levels.remove(crop);
        } else {
            levels.put(crop, level);
        }
        if (!save(player)) {
            if (before == null) {
                levels.remove(crop);
            } else {
                levels.put(crop, before);
            }
            return false;
        }
        return true;
    }

    /** Whether anything may be charged for it now; see {@link GardenRecords#mayPay}. */
    public boolean mayPay(UUID player) {
        return records.mayPay(player);
    }

    /** The file is moved aside, not deleted. */
    public void reset(UUID player) {
        if (!records.ready(player)) {
            return;
        }
        cache.put(player, new ConcurrentHashMap<>());
        unreadable.remove(player);
        peeked.forget(player);
        records.reset(Kind.UPGRADES, player);
    }

    private Map<String, Integer> read(UUID player, boolean keep) {
        Map<String, Integer> out = new ConcurrentHashMap<>();
        YamlConfiguration yaml;
        try {
            yaml = GardenRecords.parse(keep ? records.load(Kind.UPGRADES, player) : records.peek(Kind.UPGRADES, player));
            if (yaml == null) {
                return out;
            }
        } catch (IOException | InvalidConfigurationException broken) {
            if (!keep) {
                return out;
            }
            String aside = records.keepBroken(Kind.UPGRADES, player);
            logger.severe("Crop upgrades for " + player + " could not be read (" + broken.getMessage()
                    + "); a copy is at " + aside + " and they will not change until it is fixed.");
            unreadable.add(player);
            return out;
        }
        ConfigurationSection crops = yaml.getConfigurationSection("levels");
        if (crops != null) {
            for (String crop : crops.getKeys(false)) {
                int level = crops.getInt(crop);
                if (level > 0) {
                    out.put(crop, level);
                }
            }
        }
        return out;
    }

    // false if the file was not written
    private boolean save(UUID player) {
        Map<String, Integer> values = cache.get(player);
        if (values == null || unreadable.contains(player)) {
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<String, Integer> entry : values.entrySet()) {
            yaml.set("levels." + entry.getKey(), entry.getValue());
        }
        try {
            records.writeNow(Kind.UPGRADES, player, yaml.saveToString());
            return true;
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Could not save crop upgrades for " + player, e);
            return false;
        }
    }

    public void unload(UUID player) {
        cache.remove(player);
        unreadable.remove(player);
        peeked.forget(player);
    }
}
