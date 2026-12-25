package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.currency.Cost;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Garden state: one YAML per Garden in the extension's own folder. Not in the host's {@code Storage}
 * (island/profile/bank-shaped, no generic key-value) and not in world PDC (whether it survives ASP's
 * SlimeWorld serialisation is unknown). Saves go through a temp file moved into place; a file that does
 * not parse is copied aside and its Garden held read-only.
 */
public final class GardenStore {

    private final File dir;
    private final Logger logger;
    private final YamlWriter writer;
    // concurrent: placeholders peek at it from scoreboard threads
    private final Map<UUID, GardenState> cache = new ConcurrentHashMap<>();

    public GardenStore(File dataFolder, Logger logger, YamlWriter writer) {
        this.dir = new File(dataFolder, "gardens");
        this.logger = logger;
        this.writer = writer;
        if (!dir.exists() && !dir.mkdirs()) {
            logger.warning("Could not create " + dir + "; Garden unlocks will not persist.");
        }
    }

    /** Read from disk the first time and cached after. */
    public GardenState get(UUID owner) {
        return cache.computeIfAbsent(owner, this::read);
    }

    /** The cached state, or null; never reads the file. Safe from any thread. */
    public GardenState peek(UUID owner) {
        return cache.get(owner);
    }

    /** What placeholders show of a Garden. {@code plots} are the farmable ones. */
    public record Summary(int plots, long xp, int levelPaid) {
    }

    private final PeekCache<Optional<Summary>> peeked = new PeekCache<>();

    /**
     * For placeholders: from the file if this Garden is not loaded, without loading it. Null when nothing
     * readable was saved for it. Safe from any thread.
     */
    public Summary summary(UUID owner) {
        GardenState cached = cache.get(owner);
        return cached != null ? new Summary(cached.purchasedCount(), cached.xp(), cached.levelPaid())
                : peeked.get(owner, this::readSummary).orElse(null);
    }

    private Optional<Summary> readSummary(UUID owner) {
        GardenState counted = new GardenState(owner);
        File file = fileFor(owner);
        if (!writer.exists(file)) {
            return Optional.empty();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            writer.load(yaml, file);
        } catch (IOException | InvalidConfigurationException unreadable) {
            return Optional.empty();                            // reported when the Garden itself is loaded
        }
        for (String entry : yaml.getStringList("unlocked")) {
            int[] plot = parsePair(entry);
            if (plot != null) {
                counted.forceUnlock(plot[0], plot[1]);
            }
        }
        return Optional.of(new Summary(counted.purchasedCount(), yaml.getLong("xp", 0),
                yaml.getInt("level-paid", 0)));
    }

    /** Forget the cached copy; every change is already saved or queued, so the next {@link #get} reads it back. */
    public void unload(UUID owner) {
        peeked.forget(owner);
        cache.remove(owner);
    }

    public boolean exists(UUID owner) {
        return cache.containsKey(owner) || isSaved(owner);
    }

    /** Whether anything was saved for it, not only looked at. */
    public boolean isSaved(UUID owner) {
        return writer.exists(fileFor(owner));
    }

    private File fileFor(UUID owner) {
        return new File(dir, owner + ".yml");
    }

    private GardenState read(UUID owner) {
        GardenState state = new GardenState(owner);
        File file = fileFor(owner);
        if (!writer.exists(file)) {
            return state;                       // brand-new Garden: centre plot only
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            writer.load(yaml, file);
        } catch (IOException | InvalidConfigurationException unreadable) {
            File aside = new File(dir, owner + ".yml.broken-" + System.currentTimeMillis());
            try {
                Files.copy(file.toPath(), aside.toPath());
            } catch (IOException copyFailed) {
                logger.log(Level.WARNING, "Could not copy " + file + " aside", copyFailed);
            }
            logger.severe("Garden " + owner + " could not be read (" + unreadable.getMessage() + "). A copy "
                    + "is at " + aside.getName() + ". The Garden is read-only until it is fixed or reset "
                    + "with /garden reset.");
            state.markReadOnly();
            return state;
        }

        for (String entry : yaml.getStringList("unlocked")) {
            int[] plot = parsePair(entry);
            if (plot == null) {
                logger.warning("Garden " + owner + ": ignoring malformed plot '" + entry + "'.");
                continue;
            }
            state.forceUnlock(plot[0], plot[1]);
        }
        readMap(yaml.getConfigurationSection("presets"), (k, v) -> state.presetsByKey().put(k, v.toString()));
        readMap(yaml.getConfigurationSection("applied"), (k, v) -> {
            if (v instanceof Number n) {
                state.appliedByKey().put(k, n.longValue());
            }
        });
        readMap(yaml.getConfigurationSection("pending"), (k, v) -> state.pendingByKey().put(k, v.toString()));
        readMap(yaml.getConfigurationSection("overgrowth"), (k, v) -> {
            if (v instanceof Number n) {
                state.overgrowthByKey().put(k, n.intValue());
            }
        });
        readMap(yaml.getConfigurationSection("clearing"), (k, v) -> {
            if (v instanceof ConfigurationSection progress) {
                int total = Math.max(0, progress.getInt("total"));
                state.clearingByKey().put(k, new int[]{total, Math.clamp(progress.getInt("cleared"), 0, total)});
            }
        });
        readMap(yaml.getConfigurationSection("paid"), (k, v) -> {
            if (v instanceof ConfigurationSection cost && cost.getDouble("amount") > 0) {
                state.paidByKey().put(k, new GardenState.Owed(profile(cost.getString("profile")),
                        new Cost(cost.getString("currency", ""), cost.getDouble("amount"))));
            }
        });
        List<GardenState.Owed> owed = new ArrayList<>();
        for (Map<?, ?> raw : yaml.getMapList("owed")) {
            if (raw.get("currency") != null && raw.get("amount") instanceof Number amount) {
                Object profile = raw.get("profile");
                owed.add(new GardenState.Owed(profile(profile == null ? null : profile.toString()),
                        new Cost(raw.get("currency").toString(), amount.doubleValue())));
            }
        }
        state.setOwed(owed);
        state.debrisTypes().addAll(yaml.getStringList("debris-types"));
        state.setLegacyWallsCleared(yaml.getBoolean("legacy-walls-cleared", false));
        state.setBarnVersion(yaml.getInt("barn-version", 1));        // none recorded: the original barn
        state.setFarmhouse(yaml.getString("farmhouse"));
        state.setAccess(yaml.getString("access"));
        ConfigurationSection friends = yaml.getConfigurationSection("friends");
        if (friends != null) {
            for (String id : friends.getKeys(false)) {
                try {
                    state.friends().put(UUID.fromString(id), friends.getString(id, id));
                } catch (IllegalArgumentException malformed) {
                    logger.warning("Garden " + owner + ": ignoring malformed friend '" + id + "'.");
                }
            }
        }
        state.setXp(yaml.getLong("xp", 0));
        state.setLevelPaid(yaml.getInt("level-paid", 0));
        return state;
    }

    private interface Entry {
        void accept(int key, Object value);
    }

    // A plot-name: value section, skipping names that are not on this board.
    private static void readMap(ConfigurationSection section, Entry into) {
        if (section == null) {
            return;
        }
        for (String name : section.getKeys(false)) {
            int[] plot = GardenLayout.parsePlot(name);
            Object value = section.get(name);
            if (plot != null && value != null) {
                into.accept(GardenState.keyOf(plot[0], plot[1]), value);
            }
        }
    }

    private static int[] parsePair(String entry) {
        String[] parts = entry.split(",");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new int[]{Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())};
        } catch (NumberFormatException notAPlot) {
            return null;
        }
    }

    /**
     * Called on every change, so a crash never costs a player a plot they just bought. Returns false if the
     * file was not written, so a caller that took money can give it back.
     */
    public boolean save(GardenState state) {
        String contents = snapshot(state);
        if (contents == null) {
            return false;
        }
        try {
            writer.writeNow(fileFor(state.owner()).toPath(), contents);
            return true;
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Could not save Garden state for " + state.owner(), e);
            return false;
        }
    }

    /** As {@link #save}, but written on the writer thread: for changes nothing was paid for, such as XP. */
    public void saveLater(GardenState state) {
        String contents = snapshot(state);
        if (contents != null) {
            writer.write(fileFor(state.owner()).toPath(), contents);
        }
    }

    // the file's new text, or null when the Garden must not be saved
    private String snapshot(GardenState state) {
        if (state.readOnly()) {
            logger.warning("Not saving Garden " + state.owner() + ": it could not be read, so saving would "
                    + "overwrite it. Fix or reset it first.");
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        List<String> plots = new ArrayList<>();
        for (int[] plot : state.plots()) {
            plots.add(plot[0] + "," + plot[1]);
        }
        yaml.set("unlocked", plots);
        writeMap(yaml, "presets", state.presetsByKey());
        writeMap(yaml, "applied", state.appliedByKey());
        writeMap(yaml, "pending", state.pendingByKey());
        writeMap(yaml, "overgrowth", state.overgrowthByKey());
        for (Map.Entry<Integer, int[]> entry : state.clearingByKey().entrySet()) {
            int[] plot = GardenState.plotOf(entry.getKey());
            String path = "clearing." + GardenLayout.plotName(plot[0], plot[1]);
            yaml.set(path + ".total", entry.getValue()[0]);
            yaml.set(path + ".cleared", entry.getValue()[1]);
        }
        for (Map.Entry<Integer, GardenState.Owed> entry : state.paidByKey().entrySet()) {
            int[] plot = GardenState.plotOf(entry.getKey());
            String path = "paid." + GardenLayout.plotName(plot[0], plot[1]);
            describe(entry.getValue()).forEach((key, value) -> yaml.set(path + "." + key, value));
        }
        List<Map<String, Object>> owed = new ArrayList<>();
        for (GardenState.Owed payment : state.owed()) {
            owed.add(describe(payment));
        }
        if (!owed.isEmpty()) {
            yaml.set("owed", owed);
        }
        if (!state.debrisTypes().isEmpty()) {
            yaml.set("debris-types", state.debrisTypes().stream().sorted().toList());
        }
        yaml.set("legacy-walls-cleared", state.legacyWallsCleared());
        yaml.set("barn-version", state.barnVersion());
        yaml.set("farmhouse", state.farmhouse());
        yaml.set("access", state.access());
        state.friends().forEach((id, name) -> yaml.set("friends." + id, name));
        yaml.set("xp", state.xp());
        yaml.set("level-paid", state.levelPaid());
        return yaml.saveToString();
    }

    private static void writeMap(YamlConfiguration yaml, String path, Map<Integer, ?> values) {
        for (Map.Entry<Integer, ?> entry : values.entrySet()) {
            int[] plot = GardenState.plotOf(entry.getKey());
            yaml.set(path + "." + GardenLayout.plotName(plot[0], plot[1]), entry.getValue());
        }
    }

    /**
     * Forget a Garden's state file and cached copy; the next {@link #get} starts afresh. The file is
     * renamed, not deleted, so a reset on the wrong player can be undone.
     */
    public void reset(UUID owner) {
        peeked.forget(owner);
        cache.remove(owner);
        File file = fileFor(owner);
        writer.flush(file.toPath());
        if (file.exists()) {
            File aside = new File(dir, owner + ".yml.reset-" + System.currentTimeMillis());
            if (!file.renameTo(aside)) {
                logger.warning("Could not move " + file + " aside; deleting it instead.");
                if (!file.delete()) {
                    logger.severe("Could not delete " + file + " either; the reset will not stick.");
                }
            }
        }
    }

    /** The next read of each Garden comes from disk. */
    public void invalidate() {
        cache.clear();
    }

    /** A crash leaves either the old contents or the new, never half of each. */
    public static void writeAtomically(Path target, String contents) throws IOException {
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(temp, contents, StandardCharsets.UTF_8);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException notAtomic) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Map<String, Object> describe(GardenState.Owed payment) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("currency", payment.cost().currency());
        out.put("amount", payment.cost().amount());
        if (payment.profile() != null) {
            out.put("profile", payment.profile().toString());
        }
        return out;
    }

    private static UUID profile(String raw) {
        try {
            return raw == null ? null : UUID.fromString(raw);
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }
}
