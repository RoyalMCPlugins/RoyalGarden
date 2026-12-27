package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.hooks.ContestsHook;
import com.mystipixel.royalgarden.hooks.ContestsHook.Medal;
import com.mystipixel.royalgarden.hooks.EconGuardHook;
import com.mystipixel.royalskyblock.currency.Cost;
import com.mystipixel.royalskyblock.currency.CurrencyService;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Everything the Garden sells is paid here: the host's {@link CurrencyService}, so every host currency works,
 * plus a report to EconGuard when it is installed. Only coins (the Vault currency) are reported. Main thread.
 *
 * <p>What is bought through {@link #pay} can also cost RoyalContests medals ({@code 5 gold_medals}), unless the host
 * has a currency by that name.
 */
public final class Purchases {

    /** What was bought, as EconGuard groups it. A refund is reported under the same name with {@code -refund}. */
    public enum Kind {
        PLOT("plot-unlock"),
        PRESET("preset"),
        CROP_UPGRADE("crop-upgrade"),
        COMPOSTER_UPGRADE("composter-upgrade"),
        PEST_TOOL("pest-tool");

        private final String action;

        Kind(String action) {
            this.action = action;
        }
    }

    /** How {@link #pay} went. {@code SHORT}: the player has too little. */
    public enum Payment { PAID, SHORT, FAILED }

    // after this long an unanswered payment no longer holds up the next one
    private static final long WAIT_MILLIS = 30_000L;

    private final CurrencyService currency;
    private final ContestsHook contests;
    private final Messages messages;
    private final Logger logger;
    // players whose medals are being taken, and since when
    private final Map<UUID, Long> waiting = new HashMap<>();
    private final Set<String> warned = new HashSet<>();
    private final ToDoubleFunction<Player> balance;
    private final EconGuardHook econGuard;
    private Consumer<UUID> taken = player -> { };

    /** @param balance the player's coins, as the host's economy has them */
    public Purchases(CurrencyService currency, ToDoubleFunction<Player> balance, EconGuardHook econGuard,
                     ContestsHook contests, Messages messages, Logger logger) {
        this.contests = contests;
        this.messages = messages;
        this.logger = logger;
        this.currency = currency;
        this.balance = balance;
        this.econGuard = econGuard;
    }

    /** Told after a price was taken by a command, so what it took is saved with the player soon. */
    public void onTaken(Consumer<UUID> action) {
        this.taken = action;
    }

    /** Whether {@link #pay} can take this cost: its price could be read, and medals need RoyalContests. */
    public boolean isForSale(Cost cost) {
        if (GardenConfig.isUnavailable(cost)) {
            return false;
        }
        Medal medal = medal(cost);
        if (medal == null) {
            return true;
        }
        if (cost.amount() != Math.rint(cost.amount()) || cost.amount() > Integer.MAX_VALUE) {
            warnOnce("'" + cost.amount() + " " + cost.currency() + "' is not a price: medals are whole. Not for sale.");
            return false;
        }
        if (!contests.hasMedals()) {
            warnOnce("Something costs " + cost.currency() + ", which needs a RoyalContests with medals to spend: not"
                    + " for sale.");
            return false;
        }
        return true;
    }

    /** Tells the player why {@link #isForSale} said no. */
    public void refuse(Player player, Cost cost) {
        if (medal(cost) != null) {
            messages.send(player, "medals-not-taken");
        } else {
            messages.send(player, "not-for-sale");
        }
    }

    /**
     * Takes the cost, then says how it went: at once, or a moment later for medals, which RoyalContests keeps in its
     * database. Whoever sells must check then that the sale still stands, and {@link #refund} if not. A second
     * payment while medals are being taken is ignored. Check {@link #isForSale} first.
     */
    public void pay(Player player, Cost cost, Kind kind, String item, Consumer<Payment> then) {
        Medal medal = medal(cost);
        if (medal == null) {
            then.accept(!canAfford(player, cost) ? Payment.SHORT
                    : charge(player, cost, kind, item) ? Payment.PAID : Payment.FAILED);
            return;
        }
        UUID id = player.getUniqueId();
        Long now = System.currentTimeMillis();
        Long since = waiting.get(id);
        if (since != null && now - since < WAIT_MILLIS) {
            return;
        }
        waiting.put(id, now);
        int amount = (int) cost.amount();
        contests.take(id, medal, amount).whenComplete((taken, failure) -> {
            waiting.remove(id, now);
            then.accept(Boolean.TRUE.equals(taken) ? Payment.PAID
                    : contests.count(id, medal) < amount ? Payment.SHORT : Payment.FAILED);
        }).exceptionally(failure -> {
            logger.log(Level.SEVERE, player.getName() + " (" + id + ") paying " + amount + " " + cost.currency()
                    + " for " + kind.action + " " + item + " ended in an error; check what they have", failure);
            return null;
        });
    }

    /** Whether medals of the player's are being taken right now. */
    public boolean isPaying(UUID player) {
        Long since = waiting.get(player);
        return since != null && System.currentTimeMillis() - since < WAIT_MILLIS;
    }

    // null for a free cost and for any currency of the host's
    private Medal medal(Cost cost) {
        Medal medal = cost.isFree() ? null : Medal.ofCurrency(cost.currency());
        return medal == null || currency.isDefined(cost.currency()) ? null : medal;
    }

    private void warnOnce(String problem) {
        if (warned.add(problem)) {
            logger.warning(problem);
        }
    }

    public boolean canAfford(Player player, Cost cost) {
        if (medal(cost) != null) {
            warnOnce("Medals (" + cost.currency() + ") can only pay for crop and Composter upgrades.");
            return false;
        }
        return currency.canAfford(player, cost);
    }

    public boolean isDefined(String name) {
        return currency.isDefined(name);
    }

    public String format(Cost cost) {
        Medal medal = medal(cost);
        if (medal == null) {
            return currency.format(cost);
        }
        String amount = String.valueOf((long) cost.amount());
        return switch (medal) {
            case GOLD -> messages.raw("cost-gold-medals", "%amount%", amount);
            case SILVER -> messages.raw("cost-silver-medals", "%amount%", amount);
            case BRONZE -> messages.raw("cost-bronze-medals", "%amount%", amount);
        };
    }

    /** @param item which one was bought, for staff reading the ledger */
    public boolean charge(Player player, Cost cost, Kind kind, String item) {
        if (!currency.charge(player, cost)) {
            return false;
        }
        if (!cost.isFree() && !currency.isVault(cost.currency())) {
            taken.accept(player.getUniqueId());        // its command may take XP or items, which are saved with them
        }
        if (reported(cost)) {
            econGuard.report(player, kind.action, cost.amount(), balance(player), false, item);
        }
        return true;
    }

    /**
     * Gives back what {@link #pay} took.
     *
     * @param refunded run once it is back; if medals can't be given back, the player is sent to staff instead
     */
    public void refund(Player player, Cost cost, Kind kind, String item, Runnable refunded) {
        Medal medal = medal(cost);
        if (medal == null) {
            refund(player, cost, kind, item);
            refunded.run();
            return;
        }
        UUID id = player.getUniqueId();
        contests.give(id, medal, (int) cost.amount()).whenComplete((given, failure) -> {
            if (Boolean.TRUE.equals(given)) {
                refunded.run();
                return;
            }
            logger.log(Level.SEVERE, "Could not give " + player.getName() + " (" + id + ") back " + (int) cost.amount()
                    + " " + cost.currency() + " paid for " + kind.action + " " + item, failure);
            messages.send(player, "medals-refund-failed");
        });
    }

    public void refund(Player player, Cost cost, Kind kind, String item) {
        if (!reported(cost)) {
            currency.refund(player, cost);
            return;
        }
        double before = balance(player);
        currency.refund(player, cost);
        double after = balance(player);
        // the host doesn't say whether the economy accepted it; only a balance that stayed put says it didn't
        if (!(after <= before)) {
            econGuard.report(player, kind.action + "-refund", cost.amount(), after, true, item);
        }
    }

    // NaN when it can't be read: that must never stop a purchase or a refund
    private double balance(Player player) {
        try {
            return balance.applyAsDouble(player);
        } catch (RuntimeException | LinkageError unreadable) {
            return Double.NaN;
        }
    }

    private boolean reported(Cost cost) {
        return !cost.isFree() && currency.isVault(cost.currency()) && econGuard.active();
    }
}
