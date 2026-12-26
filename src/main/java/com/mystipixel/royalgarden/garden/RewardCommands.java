package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.hooks.EconGuardHook;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;

/**
 * Runs every reward command, from the console. With EconGuard installed, the coins they paid are reported: what the
 * player's balance gained while they ran, so a command that pays later is not seen. Main thread.
 */
public final class RewardCommands {

    /** What a reward was for, as EconGuard groups it. */
    public enum Kind {
        LEVEL("level-reward"),
        MILESTONE("milestone-reward"),
        VISITOR("visitor-reward"),
        PEST("pest-reward"),
        COMPOSTER("composter-reward"),
        PLOT("plot-reward"),
        CLEARING("clearing-reward"),
        UPGRADE("upgrade-reward"),
        COPPER("copper");

        private final String action;

        Kind(String action) {
            this.action = action;
        }
    }

    private static ToDoubleFunction<OfflinePlayer> balance = player -> Double.NaN;
    private static EconGuardHook econGuard;
    private static Consumer<Runnable> nextTick = Runnable::run;
    private static Consumer<UUID> paid = player -> { };
    private static int commandDepth;

    private RewardCommands() {
    }

    /** @param coins a player's coins, as the host's economy has them */
    public static void configure(ToDoubleFunction<OfflinePlayer> coins, EconGuardHook hook, Consumer<Runnable> later) {
        balance = coins;
        econGuard = hook;
        nextTick = later;
        commandDepth = 0;
    }

    /** Told after commands that may have given the player something, so it is saved with them soon. */
    public static void onPaid(Consumer<UUID> action) {
        paid = action;
    }

    /** Runs one of this plugin's commands: see {@link #run}. */
    public static void duringCommand(Runnable command) {
        commandDepth++;
        try {
            command.run();
        } finally {
            commandDepth--;
        }
    }

    /**
     * @param item     which level, crop, plot, ..., for staff reading the ledger
     * @param commands with their placeholders filled in; blank ones are skipped
     */
    public static void run(UUID player, String name, Kind kind, String item, List<String> commands) {
        if (commands.isEmpty()) {
            return;
        }
        if (econGuard == null || !econGuard.active()) {
            commands.forEach(RewardCommands::dispatch);
        } else if (commandDepth > 0) {
            // Paper holds these back until the running command is over, so their coins would not be there yet
            List<String> held = List.copyOf(commands);
            nextTick.accept(() -> measured(player, name, kind, item, held));
        } else {
            measured(player, name, kind, item, commands);
        }
        if (kind != Kind.COPPER) {
            if (commandDepth > 0) {
                nextTick.accept(() -> paid.accept(player));
            } else {
                paid.accept(player);
            }
        }
    }

    private static void measured(UUID player, String name, Kind kind, String item, List<String> commands) {
        OfflinePlayer account = Bukkit.getOfflinePlayer(player);
        double before = balance(account);
        try {
            commands.forEach(RewardCommands::dispatch);
        } finally {
            double after = balance(account);
            double gained = gained(before, after);
            if (gained > 0) {
                econGuard.report(player, name, kind.action, gained, after, true, item);
            }
        }
    }

    // 0 when either is unknown. In decimal arithmetic: 100.3 - 100.1 is 0.2, not 0.20000000000000284
    static double gained(double before, double after) {
        return Double.isFinite(before) && Double.isFinite(after) && after > before
                ? BigDecimal.valueOf(after).subtract(BigDecimal.valueOf(before)).doubleValue() : 0;
    }

    private static double balance(OfflinePlayer player) {
        try {
            return balance.applyAsDouble(player);
        } catch (RuntimeException | LinkageError unreadable) {
            return Double.NaN;                         // must never stop a reward
        }
    }

    private static void dispatch(String command) {
        if (command != null && !command.isBlank()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command.startsWith("/") ? command.substring(1) : command);
        }
    }
}
