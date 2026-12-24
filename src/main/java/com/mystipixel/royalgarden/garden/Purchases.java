package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.hooks.EconGuardHook;
import com.mystipixel.royalskyblock.currency.Cost;
import com.mystipixel.royalskyblock.currency.CurrencyService;
import org.bukkit.entity.Player;

import java.util.function.ToDoubleFunction;

/**
 * Everything the Garden sells is paid here: the host's {@link CurrencyService}, so every host currency works,
 * plus a report to EconGuard when it is installed. Only coins (the Vault currency) are reported. Main thread.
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

    private final CurrencyService currency;
    private final ToDoubleFunction<Player> balance;
    private final EconGuardHook econGuard;

    /** @param balance the player's coins, as the host's economy has them */
    public Purchases(CurrencyService currency, ToDoubleFunction<Player> balance, EconGuardHook econGuard) {
        this.currency = currency;
        this.balance = balance;
        this.econGuard = econGuard;
    }

    public boolean canAfford(Player player, Cost cost) {
        return currency.canAfford(player, cost);
    }

    public boolean isDefined(String name) {
        return currency.isDefined(name);
    }

    public String format(Cost cost) {
        return currency.format(cost);
    }

    /** @param item which one was bought, for staff reading the ledger */
    public boolean charge(Player player, Cost cost, Kind kind, String item) {
        if (!currency.charge(player, cost)) {
            return false;
        }
        if (reported(cost)) {
            econGuard.report(player, kind.action, cost.amount(), balance(player), false, item);
        }
        return true;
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
