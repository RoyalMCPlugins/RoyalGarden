package com.mystipixel.royalgarden.config;

import com.mystipixel.royalgarden.garden.GardenVisits;
import com.mystipixel.royalgarden.garden.Overgrowth;
import com.mystipixel.royalskyblock.currency.Cost;
import org.bukkit.Difficulty;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;

import java.io.File;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * {@code config.yml}. Accessors read the live file, so {@code /garden reload} applies on the next call.
 * The exception is {@code layout:}, read once at startup: reshaping the board under existing Gardens
 * would misplace every plot.
 */
public final class GardenConfig extends YamlFile {

    // Parsed once per load: it is asked for on every block broken in a Garden.
    private Overgrowth.Settings clearing;
    // Also once per load: asked for on every liquid flow, piston and creature spawn.
    private volatile Set<SpawnReason> spawnReasons;
    private volatile Map<String, Boolean> protections = new ConcurrentHashMap<>();

    public GardenConfig(File dataFolder, Logger logger) {
        super(dataFolder, "config.yml", logger);
    }

    @Override
    public void reload() {
        super.reload();
        clearing = null;
        spawnReasons = null;
        protections = new ConcurrentHashMap<>();     // replaced, not cleared: the super constructor runs reload() first
    }

    /** The debris locked plots grow and how much of it must be cleared. */
    public Overgrowth.Settings clearing() {
        Overgrowth.Settings parsed = clearing;
        if (parsed == null) {
            parsed = Overgrowth.Settings.read(yaml().getConfigurationSection("clearing"), logger);
            clearing = parsed;
        }
        return parsed;
    }

    public int clearingBarLength() {
        return Math.clamp(yaml().getInt("clearing.progress-bar.length"), 1, 100);
    }

    public String clearingBarFilled() {
        return yaml().getString("clearing.progress-bar.filled");
    }

    public String clearingBarEmpty() {
        return yaml().getString("clearing.progress-bar.empty");
    }

    /** Seconds an empty Garden stays loaded before it is unloaded. */
    public long unloadGraceSeconds() {
        return Math.max(0, yaml().getLong("world.unload-grace-seconds", 60));
    }

    /** Most Gardens unloaded in one pass, so a mass logout doesn't stall a tick. */
    public int maxUnloadsPerTick() {
        return Math.max(1, yaml().getInt("world.max-unloads-per-tick", 2));
    }

    /** Minutes between saves of Gardens players are in; 0 turns it off. */
    public long autosaveMinutes() {
        return Math.max(0, yaml().getLong("world.autosave-minutes", 5));
    }

    // Layout: read at startup only.

    public int grid() {
        return yaml().getInt("layout.grid", 5);
    }

    public int plotSize() {
        return yaml().getInt("layout.plot-size", 96);
    }

    public int groundY() {
        return yaml().getInt("layout.ground-y", 100);
    }

    /** Blocks written per tick across <em>all</em> Gardens together. */
    public int blocksPerTick() {
        return Math.max(256, yaml().getInt("generation.blocks-per-tick", 24_000));
    }

    /** Ticks between rows when a preset is applied to a plot. {@code 0} pastes at full speed. */
    public long pasteTicksPerRow() {
        return Math.max(0L, yaml().getLong("generation.paste-ticks-per-row", 12L));
    }

    /** Counted from the floor course up. */
    public int maxTemplateHeight() {
        return Math.clamp(yaml().getInt("generation.max-template-height", 48), 4, 256);
    }

    public Material surface() {
        return material("generation.blocks.surface", Material.GRASS_BLOCK);
    }

    public Material rim() {
        return material("generation.blocks.rim", Material.DIRT_PATH);
    }

    public Material subsoil() {
        return material("generation.blocks.subsoil", Material.DIRT);
    }

    public Material floor() {
        return material("generation.blocks.floor", Material.BEDROCK);
    }

    public boolean clearLegacyWalls() {
        return yaml().getBoolean("generation.clear-legacy-walls", true);
    }

    /** Whether crops and other ageable blocks are pasted at age 0 rather than as captured. */
    public boolean resetCropAge() {
        return yaml().getBoolean("presets.reset-crop-age", true);
    }

    /**
     * Every block a preset could hand out as a harvest: crops and stems (even at age 0 most drop their seed or
     * the crop itself), cane, cactus, bamboo, mushrooms, berries and the fruit blocks. Unless {@code
     * presets.paste-crops} is on, a preset pastes none of them: it lays out the farm (farmland, water, sand,
     * mycelium, soul sand) and the player plants it. Hay and dried kelp blocks are in it too: they craft back
     * into the crop.
     */
    public static Set<Material> crops() {
        return CropSet.ALL;
    }

    // a holder, so reading costs (tests included) does not touch the Material registry
    private static final class CropSet {
        static final Set<Material> ALL = cropMaterials();
    }

    private static Set<Material> cropMaterials() {
        Set<Material> out = java.util.EnumSet.noneOf(Material.class);
        for (String name : new String[]{"wheat", "carrots", "potatoes", "beetroots", "nether_wart", "melon_stem",
                "attached_melon_stem", "pumpkin_stem", "attached_pumpkin_stem", "melon", "pumpkin", "sugar_cane",
                "cactus", "cactus_flower", "bamboo", "bamboo_sapling", "brown_mushroom", "red_mushroom", "cocoa",
                "sweet_berry_bush", "torchflower_crop", "pitcher_crop", "kelp", "kelp_plant", "chorus_flower",
                "chorus_plant", "cave_vines", "cave_vines_plant", "brown_mushroom_block", "red_mushroom_block",
                "mushroom_stem", "hay_block", "dried_kelp_block"}) {
            Material material = Material.matchMaterial(name);
            if (material != null) {                // a block this server version does not have is skipped
                out.add(material);
            }
        }
        return java.util.Collections.unmodifiableSet(out);
    }

    /** Whether presets paste their crops ({@code presets.paste-crops}); off by default, see {@link #crops()}. */
    public boolean pasteCrops() {
        return yaml().getBoolean("presets.paste-crops", false);
    }

    /** Pasted as air, so a preset can never hand out a harvest. */
    public Set<Material> neverPaste() {
        Set<Material> listed = materials("presets.never-paste");
        if (pasteCrops()) {
            return listed;
        }
        Set<Material> out = java.util.EnumSet.noneOf(Material.class);
        out.addAll(listed);
        out.addAll(crops());
        return out;
    }

    public boolean playerPresetsEnabled() {
        return yaml().getBoolean("presets.players.enabled", true);
    }

    /** Unless the preset sets its own. */
    public long presetCooldownMillis() {
        return Durations.parseMillis(yaml().getString("presets.players.cooldown", "1h"), 3_600_000L,
                "config.yml presets.players.cooldown", logger);
    }

    /** How long a first click stays armed, waiting for the confirming second click. */
    public long confirmMillis() {
        return Durations.parseMillis(yaml().getString("presets.players.confirm-window", "10s"), 10_000L,
                "config.yml presets.players.confirm-window", logger);
    }

    public Difficulty difficulty() {
        String raw = yaml().getString("world.difficulty", "peaceful");
        try {
            return Difficulty.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            logger.warning("world.difficulty '" + raw + "' is not a difficulty; using peaceful.");
            return Difficulty.PEACEFUL;
        }
    }

    public ConfigurationSection gamerules() {
        return yaml().getConfigurationSection("world.gamerules");
    }

    public double borderWarningDistance() {
        return yaml().getDouble("world.border.warning-distance", 0);
    }

    public double borderDamageAmount() {
        return yaml().getDouble("world.border.damage-amount", 0);
    }

    public double borderDamageBuffer() {
        return yaml().getDouble("world.border.damage-buffer", 0);
    }

    public boolean sweepVanillaMobs() {
        return yaml().getBoolean("world.sweep-vanilla-mobs", true);
    }

    /** Everything else is cancelled. */
    public Set<SpawnReason> allowedSpawnReasons() {
        Set<SpawnReason> parsed = spawnReasons;
        if (parsed == null) {
            parsed = readSpawnReasons();
            spawnReasons = parsed;
        }
        return parsed;
    }

    private Set<SpawnReason> readSpawnReasons() {
        Set<SpawnReason> out = EnumSet.noneOf(SpawnReason.class);
        for (String raw : yaml().getStringList("world.allowed-spawn-reasons")) {
            try {
                out.add(SpawnReason.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException unknown) {
                logger.warning("world.allowed-spawn-reasons: '" + raw + "' is not a spawn reason.");
            }
        }
        return out;
    }

    /** A switch under {@code protection:}; every one defaults to on. */
    public boolean protect(String key) {
        return protections.computeIfAbsent(key, k -> yaml().getBoolean("protection." + k, true));
    }

    public boolean visitorsCanBuild() {
        return yaml().getBoolean("protection.visitors-can-build", false);
    }

    public boolean visitorsCanInteract() {
        return yaml().getBoolean("protection.visitors-can-interact", false);
    }

    /** Blocks in protected areas that may still be right-clicked (a lectern, a bell, a door). */
    public Set<Material> interactAllowed() {
        return materials("protection.interact-allow");
    }

    public boolean samEnabled() {
        return yaml().getBoolean("sam.enabled", true);
    }

    public String samName() {
        return yaml().getString("sam.name");
    }

    public String samProfession() {
        return yaml().getString("sam.profession", "farmer");
    }

    public String commandName(String which, String fallback) {
        String name = yaml().getString("commands." + which, fallback);
        return name == null || name.isBlank() ? fallback : name.trim().toLowerCase(Locale.ROOT);
    }

    /** How long a first click on a plot for sale waits for a second one; 0 buys on the first. */
    public long unlockConfirmMillis() {
        return Durations.parseMillis(yaml().getString("unlock.confirm-window", "0s"), 10_000L,
                "config.yml unlock.confirm-window", logger);
    }

    /** Whether players may visit each other with {@code /garden visit}. */
    public boolean visitingEnabled() {
        return yaml().getBoolean("visiting.enabled", false);
    }

    /** For Gardens whose owner never chose. Private if it cannot be read. */
    public GardenVisits.Access defaultAccess() {
        GardenVisits.Access access = GardenVisits.Access.parse(yaml().getString("visiting.default-access"));
        return access == null ? GardenVisits.Access.PRIVATE : access;
    }

    /** Visitors in one Garden at once; 0 for no limit. */
    public int maxVisitors() {
        return yaml().getInt("visiting.max-visitors", 10);
    }

    /** Friends one Garden can have on its list; 0 for no limit. */
    public int maxFriends() {
        return yaml().getInt("visiting.max-friends", 50);
    }

    /** Whether every Garden is copied before the one-time move to a Garden per profile. */
    public boolean backupBeforeMove() {
        return yaml().getBoolean("profiles.backup-before-move", true);
    }

    /** Whether a Garden goes with its profile, or with a coop its player is no longer in. */
    public boolean deleteGardenWithProfile() {
        return yaml().getBoolean("profiles.delete-garden-with-profile", true);
    }

    /** How long the copy of a deleted Garden is kept; 0 for good. */
    public int keepDeletedDays() {
        return Math.max(0, yaml().getInt("profiles.keep-deleted-days", 30));
    }

    /** Where a reset Garden's occupants are sent; blank means the host's {@code spawn.world}. */
    public String evacuateWorld() {
        return yaml().getString("admin.evacuate-world", "");
    }

    /** The fallback (with a warning) if the name is wrong. */
    public Material material(String path, Material fallback) {
        String raw = yaml().getString(path);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        Material found = Material.matchMaterial(raw.trim());
        if (found == null) {
            logger.warning(path + ": '" + raw + "' is not a material; using " + fallback.name().toLowerCase(Locale.ROOT) + ".");
            return fallback;
        }
        return found;
    }

    private Set<Material> materials(String path) {
        Set<Material> out = EnumSet.noneOf(Material.class);
        List<String> names = yaml().getStringList(path);
        for (String raw : names) {
            Material found = Material.matchMaterial(raw.trim());
            if (found == null) {
                logger.warning(path + ": '" + raw + "' is not a material.");
            } else {
                out.add(found);
            }
        }
        return out;
    }

    /**
     * The cost of something whose price could not be read. It is never free and names no currency, so the
     * host's currency service refuses it even where a caller forgets to check {@link #isUnavailable}: a typo
     * in a price must make the thing impossible to buy, never free.
     */
    public static final Cost UNAVAILABLE = new Cost("\u0000unreadable", Double.MAX_VALUE);

    /** Whether {@code cost} is {@link #UNAVAILABLE}: its price could not be read, so it cannot be bought. */
    public static boolean isUnavailable(Cost cost) {
        return cost != null && cost.currency().equals(UNAVAILABLE.currency());
    }

    /**
     * Reads a cost the two ways RoyalSkyblock's upgrades accept one, so the host's currencies work here:
     *
     * <pre>
     *   cost: 5000 coins        cost:
     *                             currency: coins
     *                             amount: 5000
     * </pre>
     *
     * <p>{@code 0}, or nothing at all, is free. Commas, underscores and k/m/b in the number are
     * allowed ({@code 5,000 coins}, {@code 2.5k coins}). Anything else that cannot be read, a negative amount included, is logged and
     * gives {@link #UNAVAILABLE}.
     */
    public static Cost parseCost(ConfigurationSection parent, String key, Logger log) {
        if (parent == null) {
            return new Cost("", 0);
        }
        String where = (parent.getCurrentPath() == null || parent.getCurrentPath().isEmpty() ? "" : parent.getCurrentPath() + ".") + key;
        ConfigurationSection section = parent.getConfigurationSection(key);
        if (section != null) {
            String currency = section.getString("currency", "coins");
            if (!section.contains("amount")) {
                // a section written at all was meant to price something: a misspelt "amount" must not be free
                if (log != null) {
                    log.warning(where + " has no 'amount'; it cannot be bought until this is fixed. Write "
                            + "'amount: 0' for free.");
                }
                return UNAVAILABLE;
            }
            Object raw = section.get("amount");
            Double amount = raw instanceof Number number ? Double.valueOf(number.doubleValue()) : amount(String.valueOf(raw));
            return checked(amount, currency, where + ".amount", String.valueOf(raw), log);
        }
        Object raw = parent.get(key);
        if (raw instanceof Number number) {
            return checked(number.doubleValue(), "coins", where, String.valueOf(raw), log);
        }
        return parseCost(raw == null ? null : String.valueOf(raw), where, log);
    }

    /** The compact {@code "5000 coins"} form. {@code where} names the setting in warnings. */
    public static Cost parseCost(String compact, String where, Logger log) {
        if (compact == null || compact.isBlank()) {
            return new Cost("", 0);
        }
        String[] parts = compact.trim().split("\\s+", 2);
        String currency = parts.length > 1 ? parts[1].trim() : "coins";
        return checked(amount(parts[0]), currency, where, compact, log);
    }

    private static Cost checked(Double amount, String currency, String where, String written, Logger log) {
        if (amount == null || amount.isNaN() || amount.isInfinite() || amount < 0) {
            if (log != null) {
                log.warning(where + ": '" + written + "' is not a cost; expected e.g. '5000 coins'. It cannot be "
                        + "bought until this is fixed.");
            }
            return UNAVAILABLE;
        }
        return new Cost(currency == null || currency.isBlank() ? "coins" : currency, amount);
    }

    // 5000, 5,000, 5_000, 1.5, 2.5k, 1.2m and 1b are numbers; null for anything else
    private static Double amount(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim().replace(",", "").replace("_", "");
        long times = cleaned.isEmpty() ? 1 : switch (Character.toLowerCase(cleaned.charAt(cleaned.length() - 1))) {
            case 'k' -> 1_000;
            case 'm' -> 1_000_000;
            case 'b' -> 1_000_000_000;
            default -> 1;
        };
        if (times > 1) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.isEmpty() || !cleaned.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")) {
            return null;
        }
        try {
            // not a double times 1000: 4.1m would come out as 4099999.9999999995
            return new java.math.BigDecimal(cleaned).multiply(java.math.BigDecimal.valueOf(times)).doubleValue();
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }
}
