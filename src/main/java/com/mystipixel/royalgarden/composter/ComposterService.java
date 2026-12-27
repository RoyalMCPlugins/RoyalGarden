package com.mystipixel.royalgarden.composter;

import com.mystipixel.royalgarden.composter.ComposterConfig.Source;
import com.mystipixel.royalgarden.composter.ComposterConfig.Upgrade;
import com.mystipixel.royalgarden.composter.ComposterMath.Machine;
import com.mystipixel.royalgarden.composter.ComposterMath.Status;
import com.mystipixel.royalgarden.config.Durations;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.composter.ComposterStore.Move;
import com.mystipixel.royalgarden.garden.GardenOwners;
import com.mystipixel.royalgarden.garden.ItemMoves;
import com.mystipixel.royalgarden.garden.RewardCommands;
import com.mystipixel.royalgarden.garden.Purchases;
import com.mystipixel.royalgarden.milestone.Tiers;
import com.mystipixel.royalgarden.visitor.VisitorService;
import com.mystipixel.royalskyblock.currency.Cost;
import com.mystipixel.royalskyblock.util.Text;
import com.willfp.eco.core.items.TestableItem;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The Composter. Nothing ticks for an absent player: whoever next touches a Composter (player, menu,
 * admin command) catches it up from {@code last-tick} first; online players are also caught up on a
 * timer so they hear when it stops. Upgrades are machine properties, so plain config, not libreforge.
 */
public final class ComposterService {

    /** Pays Garden XP: owner, amount. */
    public interface XpSink {
        void give(UUID owner, long amount);
    }

    public enum Kind { MATTER, FUEL }

    private final ComposterConfig config;
    private final ComposterStore store;
    private final Messages messages;
    private final Purchases currency;
    private final Logger logger;
    private XpSink xp = (owner, amount) -> { };
    private ItemMoves moves = ItemMoves.withHost();
    private Function<UUID, CompletableFuture<Void>> gardenSaved = garden -> CompletableFuture.completedFuture(null);
    private boolean stopped;

    public ComposterService(ComposterConfig config, ComposterStore store, Messages messages, Purchases currency,
                            Logger logger) {
        this.config = config;
        this.store = store;
        this.messages = messages;
        this.currency = currency;
        this.logger = logger;
    }

    public ComposterConfig config() {
        return config;
    }

    public ComposterStore store() {
        return store;
    }

    public void setXp(XpSink xp) {
        this.xp = xp == null ? (owner, amount) -> { } : xp;
    }

    /** @param saved completes on the main thread once what was saved of a Garden so far is where it is kept */
    public void setGardenSaved(Function<UUID, CompletableFuture<Void>> saved) {
        this.gardenSaved = saved;
    }

    void setMoves(ItemMoves moves) {
        this.moves = moves;
    }

    public int level(ComposterStore.Data data, Upgrade upgrade) {
        return Math.min(data.level(upgrade.key()), config.maxLevel(upgrade));
    }

    /** Percent, or an amount for the caps. */
    public double value(Upgrade upgrade, int level) {
        return config.perLevel(upgrade) * level;
    }

    public Machine machine(ComposterStore.Data data) {
        double reduction = value(Upgrade.COST_REDUCTION, level(data, Upgrade.COST_REDUCTION));
        return new Machine(
                ComposterMath.interval(config.baseInterval(), value(Upgrade.SPEED, level(data, Upgrade.SPEED))),
                ComposterMath.reduced(config.matterPerCompost(), reduction),
                ComposterMath.reduced(config.fuelPerCompost(), reduction),
                config.maxStored(),
                value(Upgrade.MULTI_DROP, level(data, Upgrade.MULTI_DROP)) / 100.0);
    }

    public double matterCap(ComposterStore.Data data) {
        return config.baseMatterCap() + value(Upgrade.MATTER_CAP, level(data, Upgrade.MATTER_CAP));
    }

    public double fuelCap(ComposterStore.Data data) {
        return config.baseFuelCap() + value(Upgrade.FUEL_CAP, level(data, Upgrade.FUEL_CAP));
    }

    /** Runs on a timer. */
    public void tickAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            settle(player);
        }
        if (!config.enabled()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID owner = GardenOwners.of(player);
            if (owner != null) {
                update(owner);
            }
        }
    }

    /**
     * Saves only when Compost was made or the clock was started; otherwise the saved state and
     * {@code last-tick} still add up the same (see {@link ComposterMath}).
     */
    public void update(UUID owner) {
        if (!config.enabled() || store.readOnly(owner)) {
            return;
        }
        ComposterStore.Data data = store.get(owner);
        long now = System.currentTimeMillis();
        if (data.lastTick() <= 0) {
            data.setLastTick(now);
            store.saveLater(owner);
            return;
        }
        if (now <= data.lastTick()) {
            return;                                  // the clock went backwards; wait for it
        }
        Machine machine = machine(data);
        Status before = ComposterMath.status(data.state(), machine);
        ComposterMath.Result result = ComposterMath.advance(data.state(), machine, now - data.lastTick(),
                ThreadLocalRandom.current());
        data.apply(result.state());
        data.setLastTick(now);
        if (result.made() <= 0) {
            return;
        }
        data.addMade(result.made() + result.bonus());
        store.saveLater(owner);
        Status after = ComposterMath.status(result.state(), machine);
        Player online = GardenOwners.onlineOwner(owner);
        if (online != null && before == Status.RUNNING && after != Status.RUNNING && config.notifyStopped()) {
            messages.send(online, "composter-stopped-" + after.name().toLowerCase(Locale.ROOT).replace('_', '-'),
                    placeholders(owner));
        }
    }

    /**
     * Finishes what the player last put in or took out, or undoes it if their inventory was not saved with it before
     * the server went down.
     */
    public void settle(Player player) {
        UUID owner = GardenOwners.of(player);
        if (owner == null || store.readOnly(owner) || !store.mayPay(owner)) {
            return;
        }
        ComposterStore.Data data = store.get(owner);
        for (Map.Entry<String, Move> entry : List.copyOf(data.moves().entrySet())) {
            Move move = entry.getValue();
            if (data.begun().contains(entry.getKey())) {
                continue;
            }
            switch (moves.check(owner, move.profile(), entry.getKey())) {
                case MADE -> data.begun().add(entry.getKey());  // done with once a save says so
                case UNTRACKED -> {
                    logger.warning("Garden " + owner + " of " + player.getName() + " changed profile before this was"
                            + " settled, so it counts as done: " + move);
                    data.begun().add(entry.getKey());
                }
                case NOT_MADE -> {
                    data.moves().remove(entry.getKey());
                    switch (move.what()) {
                        case MATTER -> data.setMatter(data.matter() - move.amount());
                        case FUEL -> data.setFuel(data.fuel() - move.amount());
                        case COLLECT -> {
                            data.setStored(data.stored() + Math.round(move.amount()));
                            data.setCollected(data.collected() - Math.round(move.amount()));
                        }
                    }
                    store.save(owner);
                }
                case UNKNOWN -> {
                }
            }
        }
        if (!data.begun().isEmpty() && data.saving == 0) {
            finishOnceSaved(player, owner, data);
        }
    }

    private void finishOnceSaved(Player player, UUID owner, ComposterStore.Data data) {
        List<String> ids = List.copyOf(data.begun());
        data.saving++;
        moves.saveAfter(gardenSaved.apply(owner), player.getUniqueId()).thenAccept(saved -> {
            data.saving--;
            // someone who left meanwhile gets the rest when they are back
            if (saved && !stopped && owner.equals(GardenOwners.of(player)) && !store.readOnly(owner)
                    && store.mayPay(owner) && store.get(owner) == data) {
                ids.forEach(id -> finish(player, owner, data, id));
            }
        }).exceptionally(failed -> {
            logger.log(Level.SEVERE,
                    "Paying for Compost of " + player.getName() + " ended in an error", failed);
            return null;
        });
    }

    // the items are where they belong, for good
    private void finish(Player player, UUID owner, ComposterStore.Data data, String id) {
        Move move = data.moves().remove(id);
        if (move == null) {
            return;
        }
        if (move.what() != Move.What.COLLECT) {
            data.begun().remove(id);
            store.saveLater(owner);
        } else if (store.save(owner)) {
            data.begun().remove(id);
            collected(player, owner, Math.round(move.amount()));
        } else {
            data.moves().put(id, move);
        }
    }

    private boolean refuseMove(Player player, ComposterStore.Data data) {
        if (data.moves().size() < ItemMoves.MAX_OPEN && moves.mayMove(player.getUniqueId())) {
            return false;
        }
        messages.send(player, "storage-busy");
        return true;
    }

    /**
     * The first stack that counts, or with {@code all} everything that counts, up to capacity. Returns
     * whether anything went in.
     */
    public boolean insert(Player player, Kind kind, boolean all) {
        UUID owner = GardenOwners.ofOrTell(player);
        if (owner == null) {
            return false;
        }
        if (!usable(player)) {
            return false;
        }
        if (!store.mayPay(owner)) {
            messages.send(player, "storage-busy");
            return false;
        }
        update(owner);
        ComposterStore.Data data = store.get(owner);
        List<Source> sources = kind == Kind.MATTER ? config.matterSources() : config.fuelSources();
        double cap = kind == Kind.MATTER ? matterCap(data) : fuelCap(data);
        double before = kind == Kind.MATTER ? data.matter() : data.fuel();
        String name = messages.raw(kind == Kind.MATTER ? "composter-matter-name" : "composter-fuel-name");

        PlayerInventory inventory = player.getInventory();
        ItemStack[] contents = inventory.getStorageContents();
        int[] take = new int[contents.length];
        double added = 0;
        long items = 0;
        boolean anyMatch = false;
        for (int i = 0; i < contents.length; i++) {
            Source source = ComposterConfig.match(sources, contents[i]);
            if (source == null) {
                continue;
            }
            anyMatch = true;
            long fits = ComposterMath.fits(before + added, cap, source.value());
            int taken = (int) Math.min(contents[i].getAmount(), fits);
            if (taken <= 0) {
                continue;
            }
            take[i] = taken;
            added += taken * source.value();
            items += taken;
            if (!all) {
                break;
            }
        }
        if (items == 0) {
            messages.send(player, anyMatch ? "composter-tank-full" : "composter-nothing-to-insert", "%tank%", name);
            return false;
        }
        if (refuseMove(player, data)) {
            return false;
        }
        // Save first and move the items only once it is on disk; a failed save changes nothing.
        String move = moves.begin(player.getUniqueId());
        if (move != null) {
            data.moves().put(move, new Move(kind == Kind.MATTER ? Move.What.MATTER : Move.What.FUEL, added,
                    GardenOwners.profileOf(owner)));
        }
        setTank(data, kind, before + added);
        if (!store.save(owner)) {
            setTank(data, kind, before);
            data.moves().remove(move);
            messages.send(player, "composter-save-failed");
            return false;
        }
        for (int i = 0; i < contents.length; i++) {
            if (take[i] <= 0) {
                continue;
            }
            if (take[i] >= contents[i].getAmount()) {
                contents[i] = null;
            } else {
                contents[i].setAmount(contents[i].getAmount() - take[i]);
            }
        }
        inventory.setStorageContents(contents);
        saveMove(player, owner, data, move);
        messages.send(player, "composter-inserted", append(placeholders(owner), "%tank%", name,
                "%items%", String.format("%,d", items), "%added%", number(added)));
        sound(player, config.insertSound());
        return true;
    }

    // right after the items moved
    private void saveMove(Player player, UUID owner, ComposterStore.Data data, @Nullable String move) {
        if (move != null) {
            data.begun().add(move);
            finishOnceSaved(player, owner, data);
        } else {
            moves.save(player.getUniqueId());
        }
    }

    private static void setTank(ComposterStore.Data data, Kind kind, double value) {
        if (kind == Kind.MATTER) {
            data.setMatter(value);
        } else {
            data.setFuel(value);
        }
    }

    private boolean usable(Player player) {
        if (!config.enabled()) {
            messages.send(player, "composter-disabled");
            return false;
        }
        if (store.readOnly(GardenOwners.of(player))) {
            messages.send(player, "composter-unreadable");
            return false;
        }
        return true;
    }

    /** As much as their inventory holds. */
    public boolean collect(Player player) {
        UUID owner = GardenOwners.ofOrTell(player);
        if (owner == null) {
            return false;
        }
        if (!usable(player)) {
            return false;
        }
        if (!store.mayPay(owner)) {
            messages.send(player, "storage-busy");
            return false;
        }
        update(owner);
        ComposterStore.Data data = store.get(owner);
        long stored = data.stored();
        if (stored <= 0) {
            messages.send(player, "composter-nothing-to-collect", placeholders(owner));
            return false;
        }
        String itemId = config.outputItem();
        TestableItem output = null;
        if (itemId != null && !itemId.isBlank()) {
            output = VisitorService.lookup(itemId.trim());
            if (output == null) {
                logger.warning("composter.yml output.item '" + itemId + "' is not an item on this server.");
                messages.send(player, "composter-bad-output", "%item%", itemId);
                return false;
            }
        }
        long amount = output == null ? stored : Math.min(stored, space(player.getInventory(), output.getItem()));
        if (amount <= 0) {
            messages.send(player, "composter-inventory-full");
            return false;
        }
        if (refuseMove(player, data)) {
            return false;
        }
        long collectedBefore = data.collected();
        String move = output == null ? null : moves.begin(player.getUniqueId());
        if (move != null) {
            data.moves().put(move, new Move(Move.What.COLLECT, amount, GardenOwners.profileOf(owner)));
        }
        data.setStored(stored - amount);
        data.setCollected(collectedBefore + amount);
        if (!store.save(owner)) {
            data.moves().remove(move);
            data.setStored(stored);
            data.setCollected(collectedBefore);
            messages.send(player, "composter-save-failed");
            return false;
        }
        if (output != null) {
            give(player, output.getItem(), amount);
        }
        if (move == null) {
            collected(player, owner, amount);
        }
        saveMove(player, owner, data, move);
        messages.send(player, amount < stored ? "composter-collected-some" : "composter-collected",
                collectedPlaceholders(owner, amount));
        sound(player, config.collectSound());
        return true;
    }

    private String[] collectedPlaceholders(UUID owner, long amount) {
        return append(placeholders(owner), "%amount%", String.format("%,d", amount), "%amount_raw%",
                String.valueOf(amount));
    }

    // Whatever is paid for it.
    private void collected(Player player, UUID owner, long amount) {
        String[] placeholders = collectedPlaceholders(owner, amount);
        RewardCommands.run(player.getUniqueId(), player.getName(), RewardCommands.Kind.COMPOSTER, "collect",
                Messages.fillAll(config.outputCommands(), placeholders));
        long gardenXp = Math.round(config.gardenXpPerCompost() * amount);
        if (gardenXp > 0) {
            xp.give(owner, gardenXp);
        }
        runRewards(player, config.rewards() == null ? null : config.rewards().getConfigurationSection("collect"),
                "collect", placeholders);
    }

    static long space(PlayerInventory inventory, ItemStack item) {
        int max = Math.max(1, item.getMaxStackSize());
        long room = 0;
        for (ItemStack stack : inventory.getStorageContents()) {
            if (stack == null || stack.getType().isAir()) {
                room += max;
            } else if (stack.isSimilar(item)) {
                room += Math.max(0, max - stack.getAmount());
            }
        }
        return room;
    }

    // Whole stacks; anything that does not fit drops at their feet.
    private static void give(Player player, ItemStack item, long amount) {
        int max = Math.max(1, item.getMaxStackSize());
        long left = amount;
        while (left > 0) {
            ItemStack stack = item.clone();
            int size = (int) Math.min(max, left);
            stack.setAmount(size);
            left -= size;
            Map<Integer, ItemStack> over = player.getInventory().addItem(stack);
            for (ItemStack dropped : over.values()) {
                player.getWorld().dropItem(player.getLocation(), dropped);
            }
        }
    }

    /** Null at the top. */
    public Cost nextCost(ComposterStore.Data data, Upgrade upgrade) {
        List<Cost> costs = config.costs(upgrade);
        int level = level(data, upgrade);
        return config.upgradeEnabled(upgrade) && level < costs.size() ? costs.get(level) : null;
    }

    public String display(Cost cost) {
        return cost == null ? messages.raw("composter-upgrade-maxed")
                : !currency.isForSale(cost) ? messages.raw("cost-unavailable")
                : cost.isFree() ? messages.raw("cost-free") : currency.format(cost);
    }

    /** @param done run once it went through, which with medals is a moment later */
    public void buy(Player player, Upgrade upgrade, Runnable done) {
        UUID owner = GardenOwners.ofOrTell(player);
        if (owner == null || !usable(player)) {
            return;
        }
        Cost cost = nextCost(store.get(owner), upgrade);
        if (cost == null) {
            messages.send(player, "composter-upgrade-maxed-message", upgradePlaceholders(owner, upgrade));
            return;
        }
        if (!currency.isForSale(cost)) {
            currency.refuse(player, cost);
            return;
        }
        if (!store.mayPay(owner)) {
            messages.send(player, "storage-busy");
            return;
        }
        currency.pay(player, cost, Purchases.Kind.COMPOSTER_UPGRADE, upgrade.key(), payment -> {
            switch (payment) {
                case SHORT -> messages.send(player, "composter-upgrade-cannot-afford",
                        upgradePlaceholders(owner, upgrade));
                case FAILED -> messages.send(player, "payment-failed");
                case PAID -> {
                    if (bought(player, owner, upgrade, cost)) {
                        done.run();
                    }
                }
            }
        });
    }

    // Save, or refund if that failed.
    private boolean bought(Player player, UUID owner, Upgrade upgrade, Cost cost) {
        // paying can take a moment, and anything may have changed meanwhile
        if (!owner.equals(GardenOwners.of(player)) || !config.enabled() || store.readOnly(owner)
                || !cost.equals(nextCost(store.get(owner), upgrade))) {
            currency.refund(player, cost, Purchases.Kind.COMPOSTER_UPGRADE, upgrade.key(),
                    () -> messages.send(player, "payment-refunded"));
            return false;
        }
        // Catch up at the old speed and cost before the new level changes them.
        update(owner);
        ComposterStore.Data data = store.get(owner);
        int was = data.level(upgrade.key());
        int reached = level(data, upgrade) + 1;
        data.setLevel(upgrade.key(), reached);
        if (!store.save(owner)) {
            data.setLevel(upgrade.key(), was);
            currency.refund(player, cost, Purchases.Kind.COMPOSTER_UPGRADE, upgrade.key(),
                    () -> messages.send(player, "payment-refunded"));
            return false;
        }
        String[] after = append(upgradePlaceholders(owner, upgrade), "%cost%", display(cost));
        messages.send(player, "composter-upgrade-bought", after);
        sound(player, config.upgradeSound());
        xp.give(owner, config.upgradeGardenXp(reached));
        ConfigurationSection rewards = config.rewards();
        runRewards(player, rewards == null ? null : rewards.getConfigurationSection("upgrade"),
                upgrade.key() + " level " + reached, after);
        return true;
    }

    /** Admin, up to capacity. Returns what was added, or -1. */
    public double give(UUID owner, Kind kind, double amount) {
        if (store.readOnly(owner)) {
            return -1;
        }
        update(owner);
        ComposterStore.Data data = store.get(owner);
        double before = kind == Kind.MATTER ? data.matter() : data.fuel();
        double cap = kind == Kind.MATTER ? matterCap(data) : fuelCap(data);
        double after = Math.clamp(before + amount, 0, Math.max(before, cap));
        setTank(data, kind, after);
        if (!store.save(owner)) {
            setTank(data, kind, before);
            return -1;
        }
        return after - before;
    }

    /** Admin: empties the Composter and forgets its upgrades. */
    public void reset(UUID owner) {
        store.reset(owner);
    }

    private void runRewards(Player player, ConfigurationSection layer, String item, String[] placeholders) {
        if (layer == null) {
            return;
        }
        RewardCommands.run(player.getUniqueId(), player.getName(), RewardCommands.Kind.COMPOSTER, item,
                Messages.fillAll(layer.getStringList("commands"), placeholders));
        for (String line : layer.getStringList("messages")) {
            player.sendMessage(Text.color(Messages.fill(line, placeholders)));
        }
    }

    private static void sound(Player player, String sound) {
        if (sound != null && !sound.isBlank()) {
            player.playSound(player.getLocation(), sound.trim().toLowerCase(Locale.ROOT), 1f, 1f);
        }
    }

    /**
     * {@code %player% %uuid% %matter% %matter_cap% %matter_percent% %matter_bar% %fuel% %fuel_cap%
     * %fuel_percent% %fuel_bar% %stored% %max_stored% %status% %next% %time% %matter_cost% %fuel_cost%
     * %bonus_chance% %made% %collected% %compost%}. Not caught up; call {@link #update} first for that.
     */
    public String[] placeholders(UUID owner) {
        ComposterStore.Data data = store.get(owner);
        Machine machine = machine(data);
        ComposterMath.State state = data.state();
        double matterCap = matterCap(data);
        double fuelCap = fuelCap(data);
        long next = ComposterMath.untilNext(state, machine);
        return new String[]{
                "%player%", name(owner),
                "%uuid%", GardenOwners.playerOf(owner).toString(),
                "%matter%", number(state.matter()),
                "%matter_cap%", number(matterCap),
                "%matter_percent%", percent(state.matter(), matterCap),
                "%matter_bar%", bar(state.matter(), matterCap),
                "%fuel%", number(state.fuel()),
                "%fuel_cap%", number(fuelCap),
                "%fuel_percent%", percent(state.fuel(), fuelCap),
                "%fuel_bar%", bar(state.fuel(), fuelCap),
                "%stored%", String.format("%,d", state.stored()),
                "%max_stored%", machine.maxStored() > 0 ? String.format("%,d", machine.maxStored())
                        : messages.raw("composter-no-limit"),
                "%status%", messages.raw("composter-status-" + ComposterMath.status(state, machine).name()
                        .toLowerCase(Locale.ROOT).replace('_', '-')),
                "%next%", next < 0 ? messages.raw("composter-next-stopped") : Durations.format(next),
                "%time%", Durations.format(machine.interval()),
                "%matter_cost%", number(machine.matterCost()),
                "%fuel_cost%", number(machine.fuelCost()),
                "%bonus_chance%", number(machine.bonusChance() * 100),
                "%made%", String.format("%,d", data.made()),
                "%collected%", String.format("%,d", data.collected()),
                "%compost%", config.outputName()};
    }

    /**
     * The Composter's placeholders plus {@code %upgrade% %upgrade_name% %level% %level_roman% %max_level%
     * %value% %next_value% %next_cost%}.
     */
    public String[] upgradePlaceholders(UUID owner, Upgrade upgrade) {
        ComposterStore.Data data = store.get(owner);
        int level = level(data, upgrade);
        int max = config.maxLevel(upgrade);
        return append(placeholders(owner),
                "%upgrade%", upgrade.key(),
                "%upgrade_name%", config.upgradeName(upgrade),
                "%level%", String.valueOf(level),
                "%level_roman%", Tiers.roman(level),
                "%max_level%", String.valueOf(max),
                "%value%", number(value(upgrade, level)),
                "%next_value%", number(value(upgrade, Math.min(level + 1, max))),
                "%next_cost%", display(nextCost(data, upgrade)));
    }

    /**
     * {@code %royalgarden_composter_<key>%} for {@code matter}, {@code fuel}, {@code stored}, {@code next}
     * (blank while stopped), {@code matter_cap}, {@code fuel_cap}, {@code made} and {@code <upgrade>_level};
     * null otherwise. Projected to now without saving or rolling bonuses, so no file is written from a
     * scoreboard thread.
     */
    public String resolve(OfflinePlayer player, String key) {
        String params = key.toLowerCase(Locale.ROOT);
        if (!params.startsWith("composter_")) {
            return null;
        }
        String what = params.substring("composter_".length());
        ComposterStore.Data data = store.peek(GardenOwners.peek(player));
        Machine machine = machine(data);
        ComposterMath.State state = data.state();
        long now = System.currentTimeMillis();
        if (config.enabled() && data.lastTick() > 0 && now > data.lastTick()) {
            state = ComposterMath.advance(state, machine, now - data.lastTick(), null).state();
        }
        switch (what) {
            case "matter":
                return plain(state.matter());
            case "fuel":
                return plain(state.fuel());
            case "stored":
                return String.valueOf(state.stored());
            case "next": {
                long next = ComposterMath.untilNext(state, machine);
                return next < 0 ? "" : Durations.format(next);
            }
            case "matter_cap":
                return plain(matterCap(data));
            case "fuel_cap":
                return plain(fuelCap(data));
            case "made":
                return String.valueOf(data.made());
            default:
                break;
        }
        if (what.endsWith("_level")) {
            Upgrade upgrade = Upgrade.byKey(what.substring(0, what.length() - "_level".length()).replace('_', '-'));
            return upgrade == null ? null : String.valueOf(level(data, upgrade));
        }
        return null;
    }

    /** The rest is for whoever loads it next. */
    public void shutdown() {
        stopped = true;
        store.saveAll();
    }

    /** The owner left, or switched to another profile: it runs on, and catches up when next touched. */
    public void left(UUID owner) {
        update(owner);
        store.unload(owner);
    }

    private String bar(double value, double cap) {
        return Tiers.bar(cap <= 0 ? 0 : value / cap, config.barLength(), config.barFilled(), config.barEmpty());
    }

    private static String percent(double value, double cap) {
        return cap <= 0 ? "0" : String.valueOf((int) Math.floor(Math.clamp(value / cap, 0.0, 1.0) * 100));
    }

    // 1,234 or 1,234.5: grouped, one decimal only when there is one.
    static String number(double value) {
        double rounded = Math.round(value * 10) / 10.0;
        return rounded == Math.rint(rounded) ? String.format("%,d", (long) rounded) : String.format("%,.1f", rounded);
    }

    // 1234 or 1234.5, for placeholders compared in conditions.
    static String plain(double value) {
        double rounded = Math.round(value * 10) / 10.0;
        return rounded == Math.rint(rounded) ? String.valueOf((long) rounded) : String.valueOf(rounded);
    }

    private static String name(UUID owner) {
        return GardenOwners.nameOf(owner);
    }

    private static String[] append(String[] base, String... more) {
        String[] out = new String[base.length + more.length];
        System.arraycopy(base, 0, out, 0, base.length);
        System.arraycopy(more, 0, out, base.length, more.length);
        return out;
    }
}
