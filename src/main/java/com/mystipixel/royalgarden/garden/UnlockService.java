package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.config.Durations;
import com.mystipixel.royalgarden.hooks.GardenTriggers;
import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.config.Placeholders;
import com.mystipixel.royalskyblock.currency.Cost;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Buying a plot, from {@code unlock:} in {@code config.yml}. Terms resolve per setting, most specific
 * first:
 *
 * <ol>
 *   <li>{@code by-plot.<name>}: a particular plot, e.g. the corners costing more;</li>
 *   <li>{@code by-count.<n>}: the n-th plot bought, farmhouse not counted;</li>
 *   <li>{@code default}: everything else, with an optional {@code cost-scaling} multiplier applied per
 *       plot already bought.</li>
 * </ol>
 *
 * <p>Costs go through {@link Purchases}, so every host currency works here.
 */
public final class UnlockService {

    /** {@code placeholder} must be at least {@code min}. */
    public record Requirement(String placeholder, double min, String message) {
    }

    /**
     * Everything that applies to one purchase.
     *
     * @param gardenLevel the Garden level needed, 0 for none
     */
    public record Terms(Cost cost, int gardenLevel, List<Requirement> requirements, List<String> commands,
                        List<String> messages) {
    }

    /** Where plot unlocks read Garden levels from and report purchases to; unset means no levels. */
    public interface Levels {
        int level(java.util.UUID owner);

        void unlocked(Player player, int purchase);
    }

    private final GardenConfig config;
    private final Messages messages;
    private final Purchases currency;
    private final GardenWorlds worlds;
    private final Logger logger;
    private Levels levels;

    // a first click on a plot, waiting for the second
    private record Armed(UUID garden, int px, int pz, Cost cost, long until) {
        boolean matches(UUID garden, int px, int pz, Cost cost) {
            return this.garden.equals(garden) && this.px == px && this.pz == pz && this.cost.equals(cost);
        }
    }

    private final Map<UUID, Armed> armed = new java.util.HashMap<>();

    public UnlockService(GardenConfig config, Messages messages, Purchases currency,
                         GardenWorlds worlds, Logger logger) {
        this.config = config;
        this.messages = messages;
        this.currency = currency;
        this.worlds = worlds;
        this.logger = logger;
    }

    public void setLevels(Levels levels) {
        this.levels = levels;
    }

    /** 0 if the player has the level. */
    public int levelShortfall(Player player, Terms terms) {
        if (levels == null || terms.gardenLevel() <= 0) {
            return 0;
        }
        return levels.level(GardenOwners.of(player)) < terms.gardenLevel() ? terms.gardenLevel() : 0;
    }

    // bad cost-scaling values already logged; terms() runs on every menu draw
    private final java.util.Set<Double> warnedScaling = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** {@code purchase} counts from 1. */
    public Terms terms(int px, int pz, int purchase) {
        ConfigurationSection root = config.yaml().getConfigurationSection("unlock");
        ConfigurationSection byPlot = section(root, "by-plot." + GardenLayout.plotName(px, pz));
        ConfigurationSection byCount = section(root, "by-count." + purchase);
        ConfigurationSection fallback = section(root, "default");

        Cost cost;
        ConfigurationSection costFrom = firstWith("cost", byPlot, byCount);
        if (costFrom != null) {
            cost = GardenConfig.parseCost(costFrom, "cost", logger);
        } else {
            Cost base = GardenConfig.parseCost(fallback, "cost", logger);
            double scaling = fallback == null ? 1.0 : fallback.getDouble("cost-scaling", 1.0);
            if (!(scaling > 0)) {
                // 0 or negative would make every plot after the first free or negative-priced
                if (warnedScaling.add(scaling)) {
                    logger.warning("config.yml unlock.default.cost-scaling must be above 0 (got " + scaling
                            + "); using 1 until it is fixed.");
                }
                scaling = 1.0;
            }
            double amount = base.amount() * Math.pow(scaling, Math.max(0, purchase - 1));
            cost = GardenConfig.isUnavailable(base) || !Double.isFinite(amount) ? GardenConfig.UNAVAILABLE
                    : new Cost(base.currency(), Math.round(amount * 100.0) / 100.0);
        }

        ConfigurationSection levelFrom = firstWith("garden-level", byPlot, byCount, fallback);
        int gardenLevel = levelFrom == null ? 0 : Math.max(0, levelFrom.getInt("garden-level", 0));

        ConfigurationSection reqFrom = firstWith("requirements", byPlot, byCount, fallback);
        List<Requirement> requirements = reqFrom == null ? List.of() : requirements(reqFrom);

        // Rewards add up rather than override: a milestone reward on the 10th plot comes on top of what every
        // plot gives.
        List<String> commands = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (ConfigurationSection layer : new ConfigurationSection[]{fallback, byCount, byPlot}) {
            if (layer != null) {
                commands.addAll(layer.getStringList("rewards.commands"));
                lines.addAll(layer.getStringList("rewards.messages"));
            }
        }
        return new Terms(cost, gardenLevel, requirements, commands, lines);
    }

    private static ConfigurationSection section(ConfigurationSection root, String path) {
        return root == null ? null : root.getConfigurationSection(path);
    }

    private static ConfigurationSection firstWith(String key, ConfigurationSection... layers) {
        for (ConfigurationSection layer : layers) {
            if (layer != null && layer.contains(key)) {
                return layer;
            }
        }
        return null;
    }

    private List<Requirement> requirements(ConfigurationSection from) {
        List<Requirement> out = new ArrayList<>();
        for (Map<?, ?> raw : from.getMapList("requirements")) {
            Object placeholder = raw.get("placeholder");
            Object min = raw.get("min");
            if (placeholder == null || !(min instanceof Number number)) {
                logger.warning(from.getCurrentPath() + ".requirements: each entry needs a placeholder "
                        + "and a numeric min; skipping " + raw + ".");
                continue;
            }
            Object message = raw.get("message");
            out.add(new Requirement(placeholder.toString(), number.doubleValue(),
                    message == null ? "" : message.toString()));
        }
        return out;
    }

    public String display(Cost cost) {
        return com.mystipixel.royalgarden.config.GardenConfig.isUnavailable(cost) ? messages.raw("cost-unavailable")
                : cost.isFree() ? messages.raw("cost-free") : currency.format(cost);
    }

    /**
     * Farmhouse included: {@code unlock.max-plots}, raised by the highest {@code royalgarden.limit.<n>}
     * permission the player has.
     */
    public int limit(Player player) {
        int limit = config.yaml().getInt("unlock.max-plots", GardenLayout.plotCount());
        String prefix = "royalgarden.limit.";
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            String node = info.getPermission();
            if (info.getValue() && node.startsWith(prefix)) {
                try {
                    limit = Math.max(limit, Integer.parseInt(node.substring(prefix.length())));
                } catch (NumberFormatException notANumber) {
                    // royalgarden.limit.* or a typo: not a limit
                }
            }
        }
        return Math.min(limit, GardenLayout.plotCount());
    }

    /** {@link #limit} without the farmhouse, as players are shown it. */
    public int farmableLimit(Player player) {
        return Math.max(0, limit(player) - 1);
    }

    /** Null if they meet them all. */
    public Requirement unmet(Player player, Terms terms) {
        for (Requirement requirement : terms.requirements()) {
            double value = Placeholders.number(player, requirement.placeholder());
            if (Double.isNaN(value) || value < requirement.min()) {
                return requirement;
            }
        }
        return null;
    }

    /**
     * Tells the player how it went; returns true if the plot is now theirs. Everything that can refuse is
     * checked before money moves, and the charge is refunded if the unlock then fails.
     */
    public boolean attempt(Player player, int px, int pz) {
        UUID garden = GardenOwners.ofOrTell(player);
        if (garden == null) {
            return false;
        }
        GardenState state = worlds.state(garden);
        String plot = GardenLayout.plotName(px, pz);
        if (state.readOnly()) {
            messages.send(player, "garden-unreadable");
            return false;
        }
        if (state.isUnlocked(px, pz)) {
            return false;
        }
        if (!state.canUnlock(px, pz)) {
            messages.send(player, "unlock-not-adjacent", "%plot%", plot);
            return false;
        }
        int limit = limit(player);
        if (state.unlockedCount() >= limit) {
            messages.send(player, "unlock-limit-reached", "%limit%", String.valueOf(Math.max(0, limit - 1)));
            return false;
        }

        int purchase = state.purchasedCount() + 1;
        Terms terms = terms(px, pz, purchase);
        if (levels != null && terms.gardenLevel() > 0) {
            int level = levels.level(garden);
            if (level < terms.gardenLevel()) {
                messages.send(player, "unlock-garden-level", "%plot%", plot,
                        "%required%", String.valueOf(terms.gardenLevel()), "%level%", String.valueOf(level));
                return false;
            }
        }
        Requirement unmet = unmet(player, terms);
        if (unmet != null) {
            String current = Placeholders.apply(player, unmet.placeholder());
            String text = unmet.message().isEmpty() ? messages.raw("unlock-requirement") : unmet.message();
            player.sendMessage(com.mystipixel.royalskyblock.util.Text.color(Messages.fill(text,
                    "%required%", trim(unmet.min()), "%current%", current, "%plot%", plot)));
            return false;
        }

        Cost cost = terms.cost();
        if (GardenConfig.isUnavailable(cost)) {
            messages.send(player, "not-for-sale");
            return false;
        }
        if (!worlds.mayPay(garden)) {
            messages.send(player, "storage-busy");
            return false;
        }
        if (!currency.canAfford(player, cost)) {
            messages.send(player, "unlock-cannot-afford", "%plot%", plot, "%cost%", display(cost));
            return false;
        }
        long confirm = config.unlockConfirmMillis();
        if (confirm > 0 && !cost.isFree()) {
            long now = System.currentTimeMillis();
            Armed first = armed.remove(player.getUniqueId());
            if (first == null || !first.matches(garden, px, pz, cost) || now > first.until()) {
                armed.values().removeIf(old -> now > old.until());
                armed.put(player.getUniqueId(), new Armed(garden, px, pz, cost, now + confirm));
                messages.send(player, "unlock-confirm", "%plot%", plot, "%cost%", display(cost),
                        "%time%", Durations.format(confirm));
                return false;
            }
        }
        if (!currency.charge(player, cost, Purchases.Kind.PLOT, plot)) {
            messages.send(player, "payment-failed");
            return false;
        }
        if (!worlds.unlock(garden, px, pz)) {
            // every rule was checked above, so this is the save failing (logged); the plot stays locked
            currency.refund(player, cost, Purchases.Kind.PLOT, plot);
            messages.send(player, "save-failed-refunded");
            return false;
        }

        String count = String.valueOf(state.purchasedCount());     // farmable plots owned, farmhouse not counted
        messages.send(player, "unlocked", "%plot%", plot, "%cost%", display(cost), "%count%", count);
        if (config.clearing().enabled() && state.isClearing(px, pz)) {
            messages.send(player, "unlocked-needs-clearing", "%plot%", plot,
                    "%required%", String.valueOf(config.clearing().required()));
        }
        String[] placeholders = {"%player%", player.getName(), "%uuid%", player.getUniqueId().toString(),
                "%plot%", plot, "%count%", count, "%purchase%", String.valueOf(purchase)};
        RewardCommands.run(player.getUniqueId(), player.getName(), RewardCommands.Kind.PLOT, plot,
                Messages.fillAll(terms.commands(), placeholders));
        for (String line : terms.messages()) {
            player.sendMessage(com.mystipixel.royalskyblock.util.Text.color(Messages.fill(line, placeholders)));
        }
        if (levels != null) {
            levels.unlocked(player, purchase);
        }
        GardenTriggers.plotUnlocked(player, garden, plot, state.purchasedCount());
        return true;
    }

    private static String trim(double value) {
        return value == Math.floor(value) ? String.valueOf((long) value) : String.valueOf(value);
    }
}
