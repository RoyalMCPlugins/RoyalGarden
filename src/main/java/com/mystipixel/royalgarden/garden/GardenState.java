package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.currency.Cost;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Everything remembered about one player's Garden besides its blocks: unlocked plots (the centre always),
 * each plot's last preset and rebuild time, unfinished rebuilds, and {@link Overgrowth} debris and
 * clearing progress. Plots are packed as {@code pz * grid + px}; the packing never leaves this class.
 *
 * <p>Changed on the main thread, but placeholders read it from PlaceholderAPI's threads, so the collections
 * are safe to read while they change.
 */
public final class GardenState {

    /** Money for a rebuild, and the profile that paid it; {@code profile} is null if that was not known. */
    public record Owed(UUID profile, Cost cost) {
    }

    private final UUID owner;
    // kept in unlock order; iterate it only while holding its lock (see plots())
    private final Set<Integer> unlocked = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Map<Integer, String> presets = new ConcurrentHashMap<>();
    private final Map<Integer, Long> lastApplied = new ConcurrentHashMap<>();
    private final Map<Integer, String> pending = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> overgrowth = new ConcurrentHashMap<>();
    private final Map<Integer, int[]> clearing = new ConcurrentHashMap<>();
    // what a player paid for a rebuild that has not finished, and what is owed for ones that never will
    private final Map<Integer, Owed> paid = new ConcurrentHashMap<>();
    private final List<Owed> owed = Collections.synchronizedList(new ArrayList<>());
    private final Set<String> debrisTypes = ConcurrentHashMap.newKeySet();
    private boolean legacyWallsCleared;
    private int barnVersion = 1;
    private String farmhouse;
    private long xp;
    private int levelPaid;
    private volatile String access;
    private final Map<UUID, String> friends = new LinkedHashMap<>();
    private boolean readOnly;

    public GardenState(UUID owner) {
        this.owner = owner;
        unlocked.add(key(GardenLayout.centre(), GardenLayout.centre()));
    }

    public UUID owner() {
        return owner;
    }

    private static int key(int px, int pz) {
        return pz * GardenLayout.grid() + px;
    }

    private static int[] unkey(int k) {
        return new int[]{k % GardenLayout.grid(), k / GardenLayout.grid()};
    }

    public boolean isUnlocked(int px, int pz) {
        return GardenLayout.inGrid(px, pz) && unlocked.contains(key(px, pz));
    }

    /** Farmhouse included. */
    public int unlockedCount() {
        return unlocked.size();
    }

    /** The farmhouse is free, so it does not count. */
    public int purchasedCount() {
        return unlocked.size() - 1;
    }

    /**
     * Locked, on the board, and orthogonally touching an owned plot. Not diagonally: a diagonal-only link
     * would leave a plot you can see and cannot walk to.
     */
    public boolean canUnlock(int px, int pz) {
        if (!GardenLayout.inGrid(px, pz) || isUnlocked(px, pz)) {
            return false;
        }
        return isUnlocked(px - 1, pz) || isUnlocked(px + 1, pz)
                || isUnlocked(px, pz - 1) || isUnlocked(px, pz + 1);
    }

    /**
     * Returns false if it was not a legal next purchase. A plot bought with debris starts being cleared
     * (see {@link #beginClearing}).
     */
    public boolean unlock(int px, int pz) {
        if (readOnly || !canUnlock(px, pz)) {
            return false;
        }
        unlocked.add(key(px, pz));
        beginClearing(px, pz);
        return true;
    }

    /** Ignores adjacency: for admins, and for reading from storage. */
    public boolean forceUnlock(int px, int pz) {
        return GardenLayout.inGrid(px, pz) && unlocked.add(key(px, pz));
    }

    /**
     * The farmhouse cannot be locked. A plot locked part-way through clearing keeps its remaining debris as
     * its overgrowth.
     */
    public boolean lock(int px, int pz) {
        if (!GardenLayout.inGrid(px, pz) || GardenLayout.isCentre(px, pz)) {
            return false;
        }
        if (!unlocked.remove(key(px, pz))) {
            return false;
        }
        int[] progress = clearing.remove(key(px, pz));
        if (progress != null && progress[0] > progress[1]) {
            overgrowth.put(key(px, pz), progress[0] - progress[1]);
        }
        return true;
    }

    /** As {@code {px, pz}} pairs, in unlock order. */
    public List<int[]> plots() {
        List<int[]> out = new ArrayList<>();
        synchronized (unlocked) {
            for (int k : unlocked) {
                out.add(unkey(k));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Null if it still has what it was generated with. */
    public String presetOn(int px, int pz) {
        return presets.get(key(px, pz));
    }

    public void setPresetOn(int px, int pz, String id) {
        if (id == null) {
            presets.remove(key(px, pz));
        } else {
            presets.put(key(px, pz), id);
        }
    }

    /** Epoch milliseconds; 0 if never. */
    public long lastApplied(int px, int pz) {
        return lastApplied.getOrDefault(key(px, pz), 0L);
    }

    public void setLastApplied(int px, int pz, long when) {
        lastApplied.put(key(px, pz), when);
    }

    /** Records a rebuild that has started and not yet finished. */
    public void setPending(int px, int pz, String id) {
        if (id == null) {
            pending.remove(key(px, pz));
        } else {
            pending.put(key(px, pz), id);
        }
    }

    /** As {@code plot -> preset id}. */
    public Map<int[], String> pending() {
        Map<int[], String> out = new HashMap<>();
        pending.forEach((k, id) -> out.put(unkey(k), id));
        return out;
    }

    /** What was paid for the rebuild under way on this plot; null for nothing. */
    public void setPaid(int px, int pz, Owed payment) {
        if (payment == null || payment.cost().isFree()) {
            paid.remove(key(px, pz));
        } else {
            paid.put(key(px, pz), payment);
        }
    }

    /**
     * The rebuild on this plot will never finish: what was paid for it is owed, and the plot may be rebuilt
     * again at once. Returns whether anything was paid.
     */
    public boolean owePaid(int px, int pz) {
        Owed payment = paid.remove(key(px, pz));
        if (payment == null) {
            return false;
        }
        owed.add(payment);
        lastApplied.remove(key(px, pz));
        return true;
    }

    public List<Owed> owed() {
        synchronized (owed) {
            return List.copyOf(owed);
        }
    }

    /** What is owed, and what was paid for rebuilds still under way. */
    public List<Owed> everythingOwed() {
        List<Owed> all = new ArrayList<>(owed());
        all.addAll(paid.values());
        return all;
    }

    public void setOwed(List<Owed> payments) {
        synchronized (owed) {
            owed.clear();
            owed.addAll(payments);
        }
    }

    Map<Integer, Owed> paidByKey() {
        return paid;
    }

    /**
     * Every block type debris was ever grown from here, so a type taken out of the config later still counts as
     * debris where it already stands.
     */
    public Set<String> debrisTypes() {
        return debrisTypes;
    }

    /** Whether any plot has debris on it. */
    public boolean hasDebris() {
        return !overgrowth.isEmpty() || !clearing.isEmpty();
    }

    /** Whether a locked plot has had its debris generated. */
    public boolean isOvergrown(int px, int pz) {
        return overgrowth.containsKey(key(px, pz));
    }

    /** If the plot was bought while its debris was still being laid, clearing starts now instead. */
    public void setOvergrowth(int px, int pz, int blocks) {
        int k = key(px, pz);
        if (unlocked.contains(k)) {
            if (!clearing.containsKey(k) && blocks > 0) {
                clearing.put(k, new int[]{blocks, 0});
            }
            return;
        }
        overgrowth.put(k, Math.max(0, blocks));
    }

    /**
     * Returns true if the plot now needs clearing. A plot with no debris is ready to build on at once.
     */
    public boolean beginClearing(int px, int pz) {
        int k = key(px, pz);
        Integer blocks = overgrowth.remove(k);
        if (blocks == null || blocks <= 0 || !unlocked.contains(k)) {
            return false;
        }
        clearing.put(k, new int[]{blocks, 0});
        return true;
    }

    /** Below or above the threshold. */
    public boolean isClearing(int px, int pz) {
        return clearing.containsKey(key(px, pz));
    }

    /** 0 if it is not being cleared. */
    public int clearingTotal(int px, int pz) {
        int[] progress = clearing.get(key(px, pz));
        return progress == null ? 0 : progress[0];
    }

    /** 0 if it is not being cleared. */
    public int clearingDone(int px, int pz) {
        int[] progress = clearing.get(key(px, pz));
        return progress == null ? 0 : progress[1];
    }

    /** Held between none and all of it. */
    public void setClearingDone(int px, int pz, int done) {
        int[] progress = clearing.get(key(px, pz));
        if (progress != null) {
            progress[1] = Math.clamp(done, 0, progress[0]);
        }
    }

    /** 0-100, rounded down; 100 when it is not being cleared. */
    public int clearingPercent(int px, int pz) {
        int[] progress = clearing.get(key(px, pz));
        return progress == null ? 100 : percent(progress[1], progress[0]);
    }

    /** Rounded down so 89.9% never reads as 90. */
    public static int percent(int done, int total) {
        return total <= 0 ? 100 : (int) Math.min(100, (long) done * 100 / total);
    }

    /** Returns false if it was not being cleared. */
    public boolean finishClearing(int px, int pz) {
        return clearing.remove(key(px, pz)) != null;
    }

    /** For a plot that has just been rebuilt over, locked or bought. */
    public void forgetDebris(int px, int pz) {
        overgrowth.remove(key(px, pz));
        clearing.remove(key(px, pz));
    }

    /** The level is worked out from it; it is never spent. */
    public long xp() {
        return xp;
    }

    public void setXp(long xp) {
        this.xp = Math.max(0, xp);
    }

    /** Who may visit, as its owner set it; null if they never did. See {@link GardenVisits.Access}. */
    public String access() {
        return access;
    }

    public void setAccess(String access) {
        this.access = access;
    }

    /** Players its owner lets in whatever {@link #access} says, by UUID, with their name when they were added. */
    public Map<UUID, String> friends() {
        return friends;
    }

    /** The highest level paid for, so a changed level curve pays none twice and skips none; 0 if not recorded yet. */
    public int levelPaid() {
        return levelPaid;
    }

    public void setLevelPaid(int level) {
        this.levelPaid = Math.max(0, level);
    }

    /** Which {@link GardenBuilder#BARN_VERSION} this Garden's barn was built or last renovated to. */
    public int barnVersion() {
        return barnVersion;
    }

    public void setBarnVersion(int version) {
        this.barnVersion = version;
    }

    /**
     * Which {@link Farmhouse#id} the farmhouse plot was built with. Older Gardens have none and read as the
     * built-in barn at their {@link #barnVersion}.
     */
    public String farmhouse() {
        return farmhouse != null ? farmhouse : "generated-" + barnVersion;
    }

    public void setFarmhouse(String id) {
        this.farmhouse = id;
    }

    public boolean legacyWallsCleared() {
        return legacyWallsCleared;
    }

    public void setLegacyWallsCleared(boolean cleared) {
        this.legacyWallsCleared = cleared;
    }

    /**
     * True if this state could not be read from disk. Saving it would overwrite the file with an empty
     * Garden, so it refuses changes until an admin resets it or fixes the file.
     */
    public boolean readOnly() {
        return readOnly;
    }

    void markReadOnly() {
        this.readOnly = true;
    }

    Map<Integer, String> presetsByKey() {
        return presets;
    }

    Map<Integer, Long> appliedByKey() {
        return lastApplied;
    }

    Map<Integer, String> pendingByKey() {
        return pending;
    }

    Map<Integer, Integer> overgrowthByKey() {
        return overgrowth;
    }

    Map<Integer, int[]> clearingByKey() {
        return clearing;
    }

    static int keyOf(int px, int pz) {
        return key(px, pz);
    }

    static int[] plotOf(int k) {
        return unkey(k);
    }
}
