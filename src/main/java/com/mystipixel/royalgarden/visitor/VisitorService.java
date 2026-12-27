package com.mystipixel.royalgarden.visitor;

import com.mystipixel.royalgarden.hooks.GardenTriggers;
import com.mystipixel.royalgarden.config.Durations;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.garden.GardenOwners;
import com.mystipixel.royalgarden.garden.ItemMoves;
import com.mystipixel.royalgarden.garden.RewardCommands;
import com.mystipixel.royalskyblock.util.Text;
import com.willfp.eco.core.items.Items;
import com.willfp.eco.core.items.TestableItem;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.random.RandomGenerator;

/**
 * Visitors. One arrives per {@code arrivals.interval} while the host is online, up to {@code
 * arrivals.max-queue}; offline time counts at {@code arrivals.offline-rate}. Accepting takes the items and
 * pays Copper (through a console command), Garden XP, and every stacked reward: {@code every-visit},
 * {@code first-visit}, {@code by-served.<n>}, and the rarity's and visitor's own.
 */
public final class VisitorService {

    /** Pays Garden XP: owner, amount. */
    public interface XpSink {
        void give(UUID owner, long amount);
    }

    interface Served {
        void tell(Player player, UUID owner, String visitor, long count);
    }

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.builder().character('&').hexCharacter('#').hexColors().build();

    private final VisitorConfig config;
    private final VisitorStore store;
    private final Messages messages;
    private final Logger logger;
    private ItemMoves moves = ItemMoves.withHost();
    private Function<UUID, CompletableFuture<Void>> gardenSaved = garden -> CompletableFuture.completedFuture(null);
    private boolean stopped;
    private Served served = (player, owner, visitor, count) -> GardenTriggers.visitorServed(player, owner, visitor, count);
    private ToIntFunction<UUID> level = owner -> 1;
    private XpSink xp = (owner, amount) -> { };
    private Predicate<UUID> hasGarden = owner -> true;
    private Consumer<UUID> changed = owner -> { };
    private java.util.function.DoubleSupplier intervalMultiplier = () -> 1.0;

    public VisitorService(VisitorConfig config, VisitorStore store, Messages messages, Logger logger) {
        this.config = config;
        this.store = store;
        this.messages = messages;
        this.logger = logger;
    }

    public VisitorConfig config() {
        return config;
    }

    public VisitorStore store() {
        return store;
    }

    /** The level gates visitors, scales requests and sizes the queue. */
    public void setLevels(ToIntFunction<UUID> level, XpSink xp) {
        this.level = level;
        this.xp = xp;
    }

    /** For {@code arrivals.require-garden}. */
    public void setHasGarden(Predicate<UUID> hasGarden) {
        this.hasGarden = hasGarden;
    }

    /** The mayor's garden_visitor_timer multiplier, read on the main thread. */
    public void setIntervalMultiplier(java.util.function.DoubleSupplier multiplier) {
        this.intervalMultiplier = multiplier == null ? () -> 1.0 : multiplier;
    }

    /** arrivals.interval after any mayor perk. */
    public long intervalMillis() {
        return VisitorMath.scaledInterval(config.intervalMillis(), intervalMultiplier.getAsDouble());
    }

    /** Told whenever a player's queue changes; this is how the NPCs at the barn stay in step. */
    public void onChange(Consumer<UUID> changed) {
        this.changed = changed == null ? owner -> { } : changed;
    }

    public int level(UUID owner) {
        return Math.max(1, level.applyAsInt(owner));
    }

    public int maxQueue(UUID owner) {
        return config.maxQueue(level(owner));
    }

    /** @param saved completes on the main thread once what was saved of a Garden so far is where it is kept */
    public void setGardenSaved(Function<UUID, CompletableFuture<Void>> saved) {
        this.gardenSaved = saved;
    }

    /** For tests: libreforge can't be loaded there. */
    void setHost(ItemMoves moves, Served served) {
        this.moves = moves;
        this.served = served;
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
            tick(player);
        }
    }

    public void tick(Player player) {
        UUID owner = GardenOwners.of(player);
        if (owner == null || !config.enabled() || (config.requireGarden() && !hasGarden.test(owner)) || store.readOnly(owner)) {
            return;
        }
        VisitorStore.Data data = store.get(owner);
        long now = System.currentTimeMillis();
        long interval = intervalMillis();
        if (data.lastArrival() == 0) {
            // A new player's clock starts so the first visitor comes after first-arrival, not interval.
            data.setLastArrival(now - interval + Math.min(interval, config.firstArrivalMillis()));
            store.saveLater(owner);
        }
        int lvl = level(owner);
        VisitorMath.Due due = VisitorMath.due(data.lastArrival(), now, interval, data.queued(), config.maxQueue(lvl));
        if (due.count() == 0) {
            return;
        }
        data.setLastArrival(due.lastArrival());
        List<Offer> arrived = new ArrayList<>();
        for (int i = 0; i < due.count(); i++) {
            Offer offer = generate(player, data, lvl, ThreadLocalRandom.current());
            if (offer == null) {
                break;
            }
            data.add(offer);
            arrived.add(offer);
        }
        store.saveLater(owner);
        if (arrived.isEmpty()) {
            return;
        }
        for (Offer offer : arrived) {
            messages.send(player, "visitor-arrived", placeholders(owner, offer));
        }
        playSound(player, config.arrivalSound());
        changed.accept(owner);
    }

    /**
     * Admin: ignores the clock, the queue limit and level requirements.
     *
     * @param visitorId a visitor to send, or null for a random pick
     * @return the new offer, or null if there was no such visitor
     */
    public Offer summon(UUID owner, String visitorId) {
        Player online = GardenOwners.onlineOwner(owner);
        if (store.readOnly(owner)) {
            return null;
        }
        VisitorStore.Data data = store.get(owner);
        int lvl = level(owner);
        Offer offer;
        if (visitorId == null) {
            offer = generate(online, data, lvl, ThreadLocalRandom.current());
        } else {
            VisitorType type = config.visitor(visitorId);
            offer = type == null ? null : offerFrom(type, data, lvl, ThreadLocalRandom.current());
        }
        if (offer == null) {
            return null;
        }
        data.add(offer);
        store.save(owner);
        if (online != null) {
            messages.send(online, "visitor-arrived", placeholders(owner, offer));
            playSound(online, config.arrivalSound());
        }
        changed.accept(owner);
        return offer;
    }

    /** Without counting a refusal (admin, and {@code /garden reset}). */
    public void clear(UUID owner) {
        if (store.readOnly(owner)) {
            return;
        }
        VisitorStore.Data data = store.get(owner);
        if (data.queued() >= maxQueue(owner)) {
            data.setLastArrival(System.currentTimeMillis());      // the clock was stopped; restart it
        }
        data.clearQueue();
        store.save(owner);
        changed.accept(owner);
    }

    // Null if nobody is eligible.
    Offer generate(Player player, VisitorStore.Data data, int lvl, RandomGenerator random) {
        List<VisitorType> eligible = new ArrayList<>();
        for (VisitorType type : config.visitors()) {
            if (type.gardenLevel() > lvl) {
                continue;
            }
            if (!type.permission().isBlank() && (player == null || !player.hasPermission(type.permission()))) {
                continue;
            }
            if (!config.allowDuplicates() && data.waiting(type.id())) {
                continue;
            }
            eligible.add(type);
        }
        VisitorType picked = VisitorMath.pickWeighted(eligible, VisitorType::weight, random.nextDouble());
        return picked == null ? null : offerFrom(picked, data, lvl, random);
    }

    private Offer offerFrom(VisitorType type, VisitorStore.Data data, int lvl, RandomGenerator random) {
        VisitorType.Request request = VisitorMath.pickWeighted(type.requests(), VisitorType.Request::weight,
                random.nextDouble());
        if (request == null) {
            request = type.requests().getFirst();
        }
        double multiplier = VisitorMath.multiplier(lvl, config.scalePerLevel(), config.scaleMax());
        List<Offer.Wanted> items = new ArrayList<>();
        for (VisitorType.Item item : request.items()) {
            items.add(new Offer.Wanted(item.item(), VisitorMath.scale(item.amount().roll(random), multiplier),
                    item.name()));
        }
        VisitorConfig.Rarity rarity = config.rarity(type.rarity());
        String where = "visitors." + type.id();
        VisitorMath.Range copper = config.range(type.rewards(), "copper", where)
                .plus(rarity == null ? null : rarity.copper());
        VisitorMath.Range gardenXp = config.range(type.rewards(), "garden-xp", where)
                .plus(rarity == null ? null : rarity.xp());
        double rewardScale = config.scaleRewards() ? multiplier : 1.0;
        String id;
        do {
            id = UUID.randomUUID().toString().substring(0, 8);
        } while (data.offer(id) != null);
        return new Offer(id, type.id(), List.copyOf(items), VisitorMath.scale(copper.roll(random), rewardScale),
                VisitorMath.scale(gardenXp.roll(random), rewardScale), System.currentTimeMillis());
    }

    /** -1 while the queue is full. */
    public long untilNext(UUID owner) {
        return untilNext(owner, store.get(owner));
    }

    public long untilNext(UUID owner, VisitorStore.Data data) {
        if (data.queued() >= maxQueue(owner)) {
            return -1;
        }
        if (data.lastArrival() == 0) {
            return config.firstArrivalMillis();
        }
        return Math.max(0, data.lastArrival() + intervalMillis() - System.currentTimeMillis());
    }

    /** The owner left, or switched to another profile. */
    public void left(UUID owner) {
        if (!store.readOnly(owner)) {
            store.get(owner).setLastSeen(System.currentTimeMillis());
        }
        store.unload(owner);
    }

    /**
     * Credit time away to a Garden whose owner has arrived (or was online across a reload): the part {@code
     * offline-rate} does not count pushes their clock back.
     */
    public void welcome(UUID owner) {
        if (store.readOnly(owner)) {
            return;
        }
        VisitorStore.Data data = store.get(owner);
        if (data.lastSeen() <= 0) {
            return;
        }
        if (data.lastArrival() > 0) {
            data.setLastArrival(VisitorMath.creditOffline(data.lastArrival(), data.lastSeen(),
                    System.currentTimeMillis(), config.offlineRate()));
        }
        data.setLastSeen(0);
        store.save(owner);
    }

    /** Everyone online is about to be away, so their downtime counts as offline. */
    public void shutdown() {
        stopped = true;
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID owner = GardenOwners.of(player);
            if (owner != null && !store.readOnly(owner)) {
                store.get(owner).setLastSeen(now);
            }
        }
        store.saveAll();
    }

    /** Take the items and pay. Returns whether it went through. */
    public boolean accept(Player player, String offerId) {
        UUID owner = GardenOwners.ofOrTell(player);
        if (owner == null) {
            return false;
        }
        if (store.readOnly(owner)) {
            messages.send(player, "visitor-unreadable");
            return false;
        }
        VisitorStore.Data data = store.get(owner);
        Offer offer = data.offer(offerId);
        if (offer == null) {
            messages.send(player, "visitor-gone");
            return false;
        }
        if (!store.mayPay(owner)) {
            messages.send(player, "storage-busy");
            return false;
        }
        List<TestableItem> lookups = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (Offer.Wanted wanted : offer.items()) {
            TestableItem item = lookup(wanted.item());
            if (item == null) {
                logger.warning("Visitor '" + offer.visitor() + "' wants '" + wanted.item()
                        + "', which is not an item on this server; check visitors.yml.");
                messages.send(player, "visitor-bad-item", "%item%", wanted.item());
                return false;
            }
            lookups.add(item);
            long have = count(player.getInventory(), item);
            if (have < wanted.amount()) {
                missing.add(messages.raw("visitor-missing-line", "%item%", itemName(wanted),
                        "%amount%", String.format("%,d", wanted.amount() - have)));
            }
        }
        if (!missing.isEmpty()) {
            messages.send(player, "visitor-missing", "%items%", String.join(messages.raw("visitor-missing-separator"),
                    missing));
            return false;
        }
        if (data.taken().size() >= ItemMoves.MAX_OPEN || !moves.mayMove(player.getUniqueId())) {
            messages.send(player, "storage-busy");
            return false;
        }
        // Save first and take the items only once it is on disk. They pay when the player is saved without the items.
        long lastArrival = data.lastArrival();
        List<Offer> queue = data.queue();
        String move = moves.begin(player.getUniqueId());
        if (data.queued() >= maxQueue(owner)) {
            data.setLastArrival(System.currentTimeMillis());      // the clock was stopped; restart it
        }
        data.remove(offer.id());
        if (move != null) {
            data.taken().put(move, new VisitorStore.Taken(offer, GardenOwners.profileOf(owner)));
        } else {
            data.recordServed(offer.visitor(), config.copperEnabled() ? offer.copper() : 0);
        }
        if (!store.saveNow(owner)) {
            data.taken().remove(move);
            if (move == null) {
                data.unrecordServed(offer.visitor(), config.copperEnabled() ? offer.copper() : 0);
            }
            data.clearQueue();
            queue.forEach(data::add);
            data.setLastArrival(lastArrival);
            messages.send(player, "storage-busy");
            return false;
        }
        for (int i = 0; i < lookups.size(); i++) {
            take(player.getInventory(), lookups.get(i), offer.items().get(i).amount());
        }
        if (move != null) {
            data.begun().add(move);
            payOnceSaved(player, owner, data);
        } else {
            pay(player, owner, data, offer);
            moves.save(player.getUniqueId());
        }
        changed.accept(owner);
        return true;
    }

    /**
     * Lets visitors pay who got their items, or puts them back in the queue if the player's inventory was not saved
     * without the items before the server went down.
     */
    public void settle(Player player) {
        UUID owner = GardenOwners.of(player);
        if (owner == null || store.readOnly(owner) || !store.mayPay(owner)) {
            return;
        }
        VisitorStore.Data data = store.get(owner);
        for (Map.Entry<String, VisitorStore.Taken> entry : List.copyOf(data.taken().entrySet())) {
            VisitorStore.Taken taken = entry.getValue();
            if (data.begun().contains(entry.getKey())) {
                continue;
            }
            switch (moves.check(owner, taken.profile(), entry.getKey())) {
                case MADE -> data.begun().add(entry.getKey());  // done with once a save says so
                case UNTRACKED -> {
                    logger.warning("Garden " + owner + " of " + player.getName() + " changed profile before this was"
                            + " settled, so it counts as done: " + taken);
                    data.begun().add(entry.getKey());
                }
                case NOT_MADE -> {
                    data.taken().remove(entry.getKey());
                    data.add(taken.offer());
                    store.save(owner);
                    changed.accept(owner);
                }
                case UNKNOWN -> {
                }
            }
        }
        if (!data.begun().isEmpty() && data.saving == 0) {
            payOnceSaved(player, owner, data);
        }
    }

    private void payOnceSaved(Player player, UUID owner, VisitorStore.Data data) {
        List<String> ids = List.copyOf(data.begun());
        data.saving++;
        moves.saveAfter(gardenSaved.apply(owner), player.getUniqueId()).thenAccept(saved -> {
            data.saving--;
            // someone who left meanwhile is paid when they are back
            if (saved && !stopped && owner.equals(GardenOwners.of(player)) && !store.readOnly(owner)
                    && store.mayPay(owner) && store.get(owner) == data) {
                ids.forEach(id -> finish(player, owner, data, id));
            }
        }).exceptionally(failed -> {
            logger.log(Level.SEVERE,
                    "A visitor's pay to " + player.getName() + " ended in an error", failed);
            return null;
        });
    }

    private void finish(Player player, UUID owner, VisitorStore.Data data, String id) {
        VisitorStore.Taken taken = data.taken().remove(id);
        if (taken == null) {
            return;
        }
        Offer offer = taken.offer();
        long copper = config.copperEnabled() ? offer.copper() : 0;
        data.recordServed(offer.visitor(), copper);
        if (!store.saveNow(owner)) {
            data.unrecordServed(offer.visitor(), copper);
            data.taken().put(id, taken);
            return;
        }
        data.begun().remove(id);
        pay(player, owner, data, offer);
        changed.accept(owner);
    }

    private void pay(Player player, UUID owner, VisitorStore.Data data, Offer offer) {
        served.tell(player, owner, offer.visitor(), data.served());
        String[] placeholders = placeholders(owner, offer);
        payCopper(player, offer.copper());
        if (offer.xp() > 0) {
            xp.give(owner, offer.xp());
        }
        runRewards(player, offer, data, placeholders);
        messages.send(player, "visitor-accepted", placeholders);
        playSound(player, config.acceptSound());
    }

    /** The visitor leaves with nothing. */
    public boolean refuse(Player player, String offerId) {
        UUID owner = GardenOwners.ofOrTell(player);
        if (owner == null) {
            return false;
        }
        if (store.readOnly(owner)) {
            messages.send(player, "visitor-unreadable");
            return false;
        }
        VisitorStore.Data data = store.get(owner);
        Offer offer = data.offer(offerId);
        if (offer == null) {
            messages.send(player, "visitor-gone");
            return false;
        }
        boolean wasFull = data.queued() >= maxQueue(owner);
        data.remove(offer.id());
        data.recordRefused();
        if (wasFull) {
            data.setLastArrival(System.currentTimeMillis());
        }
        store.save(owner);
        messages.send(player, "visitor-refused", placeholders(owner, offer));
        playSound(player, config.refuseSound());
        changed.accept(owner);
        return true;
    }

    /** Through {@code copper.give-command}. */
    public void payCopper(Player player, long amount) {
        if (!config.copperEnabled() || amount <= 0) {
            return;
        }
        RewardCommands.run(player.getUniqueId(), player.getName(), RewardCommands.Kind.COPPER, null,
                Messages.fillAll(List.of(config.copperCommand()), "%player%", player.getName(),
                        "%uuid%", player.getUniqueId().toString(), "%amount%", String.valueOf(amount),
                        "%currency%", config.copperCurrency()));
    }

    private void runRewards(Player player, Offer offer, VisitorStore.Data data, String[] placeholders) {
        List<String> commands = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        ConfigurationSection global = config.rewards();
        if (global != null) {
            add(global.getConfigurationSection("every-visit"), commands, lines);
            if (data.served(offer.visitor()) == 1) {
                add(global.getConfigurationSection("first-visit"), commands, lines);
            }
            add(global.getConfigurationSection("by-served." + data.served()), commands, lines);
        }
        VisitorType type = config.visitor(offer.visitor());
        if (type != null) {
            VisitorConfig.Rarity rarity = config.rarity(type.rarity());
            add(rarity == null ? null : rarity.rewards(), commands, lines);
            add(type.rewards(), commands, lines);
        }
        RewardCommands.run(player.getUniqueId(), player.getName(), RewardCommands.Kind.VISITOR, offer.visitor(),
                Messages.fillAll(commands, placeholders));
        for (String line : lines) {
            player.sendMessage(Text.color(Messages.fill(line, placeholders)));
        }
    }

    private static void add(ConfigurationSection layer, List<String> commands, List<String> lines) {
        if (layer != null) {
            commands.addAll(layer.getStringList("commands"));
            lines.addAll(layer.getStringList("messages"));
        }
    }

    private static void playSound(Player player, String sound) {
        if (sound != null && !sound.isBlank()) {
            player.playSound(player.getLocation(), sound.trim().toLowerCase(Locale.ROOT), 1f, 1f);
        }
    }

    /**
     * An eco item lookup ({@code wheat}, {@code ecoitems:enchanted_wheat}), or null if there is none. A lookup
     * that matches nothing comes back as an empty item that is air.
     */
    public static TestableItem lookup(String id) {
        TestableItem item = Items.lookup(id);
        if (item == null) {
            return null;
        }
        ItemStack stack = item.getItem();
        return stack == null || stack.getType().isAir() ? null : item;
    }

    public static long count(PlayerInventory inventory, TestableItem item) {
        long total = 0;
        for (ItemStack stack : inventory.getStorageContents()) {
            if (stack != null && !stack.getType().isAir() && item.matches(stack)) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    // Only call once count() says there are enough.
    private static void take(PlayerInventory inventory, TestableItem item, long amount) {
        ItemStack[] contents = inventory.getStorageContents();
        long left = amount;
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack stack = contents[i];
            if (stack == null || stack.getType().isAir() || !item.matches(stack)) {
                continue;
            }
            int used = (int) Math.min(stack.getAmount(), left);
            left -= used;
            if (used == stack.getAmount()) {
                contents[i] = null;
            } else {
                stack.setAmount(stack.getAmount() - used);
            }
        }
        inventory.setStorageContents(contents);
    }

    /** Its configured name, else the item's own name. */
    public String itemName(Offer.Wanted wanted) {
        if (wanted.name() != null && !wanted.name().isBlank()) {
            return wanted.name();
        }
        TestableItem item = lookup(wanted.item());
        return item == null ? wanted.item() : itemName(item.getItem());
    }

    /** As {@code &} text: custom name, item name, or the material prettified. */
    public static String itemName(ItemStack stack) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            Component name = meta.hasDisplayName() ? meta.displayName() : meta.hasItemName() ? meta.itemName() : null;
            if (name != null) {
                return LEGACY.serialize(name);
            }
        }
        return pretty(stack.getType());
    }

    private static String pretty(Material material) {
        StringBuilder out = new StringBuilder();
        for (String word : material.name().toLowerCase(Locale.ROOT).split("_")) {
            if (!word.isEmpty()) {
                if (!out.isEmpty()) {
                    out.append(' ');
                }
                out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
            }
        }
        return out.toString();
    }

    /**
     * {@code %player% %uuid% %visitor% %visitor_name% %rarity% %rarity_name% %copper% %xp% %currency%
     * %served% %visitor_served% %unique% %waiting%}.
     */
    public String[] placeholders(UUID owner, Offer offer) {
        VisitorType type = offer == null ? null : config.visitor(offer.visitor());
        String id = offer == null ? "" : offer.visitor();
        return new String[]{
                "%copper%", offer == null ? "0" : String.format("%,d", offer.copper()),
                "%xp%", offer == null ? "0" : String.format("%,d", offer.xp()),
                // The rest, with the visitor's id standing in for a visitor since removed from the config.
                "%visitor%", id,
                "%visitor_name%", type != null ? type.displayName() : id,
                "%rarity%", type == null ? "" : type.rarity(),
                "%rarity_name%", rarityName(type),
                "%visitor_served%", String.format("%,d", store.get(owner).served(id)),
                "%player%", name(owner),
                "%uuid%", GardenOwners.playerOf(owner).toString(),
                "%currency%", config.copperCurrency(),
                "%served%", String.format("%,d", store.get(owner).served()),
                "%unique%", String.valueOf(store.get(owner).unique()),
                "%waiting%", String.valueOf(store.get(owner).queued())};
    }

    /**
     * For the Visitor Log: {@code %visitor% %visitor_name% %rarity% %rarity_name% %visitor_served%
     * %garden_level%}.
     */
    public String[] placeholders(UUID owner, VisitorType type) {
        return new String[]{
                "%visitor%", type.id(),
                "%visitor_name%", type.displayName(),
                "%rarity%", type.rarity(),
                "%rarity_name%", rarityName(type),
                "%visitor_served%", String.format("%,d", store.get(owner).served(type.id())),
                "%garden_level%", String.valueOf(Math.max(1, type.gardenLevel())),
                "%player%", name(owner)};
    }

    private String rarityName(VisitorType type) {
        if (type == null) {
            return "";
        }
        VisitorConfig.Rarity rarity = config.rarity(type.rarity());
        return rarity != null ? rarity.displayName() : type.rarity();
    }

    private static String name(UUID owner) {
        return GardenOwners.nameOf(owner);
    }

    /** Counts, the queue, and the next arrival. */
    public String[] statPlaceholders(UUID owner) {
        VisitorStore.Data data = store.get(owner);
        long next = untilNext(owner);
        return new String[]{
                "%served%", String.format("%,d", data.served()),
                "%refused%", String.format("%,d", data.refused()),
                "%unique%", String.valueOf(data.unique()),
                "%total_visitors%", String.valueOf(config.visitors().size()),
                "%copper_earned%", String.format("%,d", data.copper()),
                "%waiting%", String.valueOf(data.queued()),
                "%max_queue%", String.valueOf(maxQueue(owner)),
                "%next%", next < 0 ? messages.raw("visitor-queue-full") : Durations.format(next)};
    }
}
