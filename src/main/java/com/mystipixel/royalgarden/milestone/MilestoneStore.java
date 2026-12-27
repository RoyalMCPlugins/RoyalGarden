package com.mystipixel.royalgarden.milestone;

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
import java.util.logging.Logger;

/**
 * Each player's lifetime harvest per crop, one YAML per player under {@code milestones/}. Totals change in
 * memory and dirty players are written on a timer, on quit and on shutdown, on the writer thread. A file that does not parse is copied aside and that player is held read-only.
 */
public final class MilestoneStore {

    private final GardenRecords records;
    private final Logger logger;
    private final Map<UUID, Map<String, Long>> totals = new ConcurrentHashMap<>();
    private final PeekCache<Map<String, Long>> peeked = new PeekCache<>();
    // player -> crop -> highest tier paid, so changed tiers pay none twice and skip none
    private final Map<UUID, Map<String, Integer>> paid = new ConcurrentHashMap<>();
    // concurrent: a failed write marks its player dirty again from the writer thread
    private final Set<UUID> dirty = ConcurrentHashMap.newKeySet();
    private final Set<UUID> unreadable = ConcurrentHashMap.newKeySet();

    public MilestoneStore(GardenRecords records, Logger logger) {
        this.records = records;
        this.logger = logger;
    }

    /** Read from disk the first time. */
    public Map<String, Long> totals(UUID player) {
        Map<String, Long> loaded = totals.get(player);
        if (loaded != null) {
            return loaded;
        }
        // not kept: another server may have it, so what is read later must be fresh
        return records.ready(player) ? totals.computeIfAbsent(player, id -> read(id, true)) : new ConcurrentHashMap<>();
    }

    /**
     * Read-only view for placeholders: the loaded totals, else a copy read from the file at most 30 seconds ago.
     * Safe from any thread.
     */
    public Map<String, Long> peek(UUID player) {
        Map<String, Long> loaded = totals.get(player);
        if (loaded != null) {
            return loaded;
        }
        return records.known(player) ? peeked.get(player, id -> read(id, false)) : Map.of();
    }

    public long total(UUID player, String crop) {
        return totals(player).getOrDefault(crop, 0L);
    }

    /** Whether anything may be paid out for it now; see {@link GardenRecords#mayPay}. */
    public boolean mayPay(UUID player) {
        return records.mayPay(player);
    }

    /** Returns the new total. */
    public long add(UUID player, String crop, long amount) {
        long now = totals(player).merge(crop, amount, Long::sum);
        dirty.add(player);
        return now;
    }

    /** The highest tier paid for, or {@code ifUnknown} if none was recorded yet. */
    public int paidTier(UUID player, String crop, int ifUnknown) {
        totals(player);
        Map<String, Integer> tiers = paid.get(player);
        return tiers == null ? ifUnknown : tiers.getOrDefault(crop, ifUnknown);
    }

    public void setPaidTier(UUID player, String crop, int tier) {
        totals(player);
        Integer before = paid.computeIfAbsent(player, ignored -> new ConcurrentHashMap<>()).put(crop, tier);
        if (before == null || before != tier) {
            dirty.add(player);
        }
    }

    /** A correction. What was paid is up to the caller: see {@link MilestoneService#correct}. */
    public void set(UUID player, String crop, long amount) {
        totals(player).put(crop, Math.max(0, amount));
        dirty.add(player);
    }

    /** The file is moved aside, not deleted. */
    public void reset(UUID player) {
        if (!records.ready(player)) {
            return;
        }
        totals.put(player, new ConcurrentHashMap<>());
        paid.remove(player);
        unreadable.remove(player);
        records.reset(Kind.MILESTONES, player);
        dirty.add(player);
    }

    // keep: for good, rather than for a look at them
    private Map<String, Long> read(UUID player, boolean keep) {
        Map<String, Long> out = new ConcurrentHashMap<>();
        YamlConfiguration yaml;
        try {
            yaml = GardenRecords.parse(keep ? records.load(Kind.MILESTONES, player) : records.peek(Kind.MILESTONES, player));
            if (yaml == null) {
                return out;
            }
        } catch (IOException | InvalidConfigurationException broken) {
            if (!keep) {
                return out;
            }
            String aside = records.keepBroken(Kind.MILESTONES, player);
            logger.severe("Milestones for " + player + " could not be read (" + broken.getMessage() + "); a copy "
                    + "is at " + aside + " and they will not be saved until fixed or reset.");
            unreadable.add(player);
            return out;
        }
        ConfigurationSection crops = yaml.getConfigurationSection("crops");
        if (crops != null) {
            for (String crop : crops.getKeys(false)) {
                out.put(crop, Math.max(0, crops.getLong(crop)));
            }
        }
        ConfigurationSection tiers = yaml.getConfigurationSection("tiers-paid");
        if (tiers != null && keep) {
            Map<String, Integer> reached = new ConcurrentHashMap<>();
            for (String crop : tiers.getKeys(false)) {
                reached.put(crop, Math.max(0, tiers.getInt(crop)));
            }
            paid.put(player, reached);
        }
        return out;
    }

    /** Only if they have unsaved progress. */
    public void save(UUID player) {
        if (dirty.remove(player)) {
            String text = text(player);
            if (text != null) {
                records.write(Kind.MILESTONES, player, text, () -> dirty.add(player));
            }
        }
    }

    /** Before something is paid. Returns false, with everything still to be saved, if it couldn't be. */
    public boolean saveNow(UUID player) {
        String text = text(player);
        if (text == null) {
            return false;
        }
        try {
            records.writeNow(Kind.MILESTONES, player, text);
            dirty.remove(player);
            return true;
        } catch (IOException failed) {
            logger.warning("Milestones for " + player + " could not be saved: " + failed.getMessage());
            return false;
        }
    }

    // null if there is nothing that may be saved
    private String text(UUID player) {
        Map<String, Long> values = totals.get(player);
        if (values == null || unreadable.contains(player)) {
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<String, Long> entry : values.entrySet()) {
            yaml.set("crops." + entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, Integer> entry : paid.getOrDefault(player, Map.of()).entrySet()) {
            yaml.set("tiers-paid." + entry.getKey(), entry.getValue());
        }
        return yaml.saveToString();
    }

    public void saveAll() {
        for (UUID player : Set.copyOf(dirty)) {
            save(player);
        }
    }

    public void unload(UUID player) {
        save(player);
        totals.remove(player);
        peeked.forget(player);
        paid.remove(player);
        unreadable.remove(player);
    }
}
