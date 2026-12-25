package com.mystipixel.royalgarden.hooks;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

// Tells EconGuard about coins spent and earned in the Garden, by reflection, so there is no build-time dependency.
// Without EconGuard nothing is reported, and a failed report never reaches the purchase.
public final class EconGuardHook {

    private static final String API = "com.mystipixel.econguard.api.EconGuard";
    private static final String SOURCE = "garden";

    private final Logger logger;
    private final AtomicBoolean failureLogged = new AtomicBoolean();
    private Plugin resolvedFor;
    private Method record;

    public EconGuardHook(Logger logger) {
        this.logger = logger;
    }

    /** Whether EconGuard is there to report to. */
    public boolean active() {
        return resolve() != null;
    }

    /** Coins the player spent, or got back when {@code incoming}. The economy has already moved them. */
    public void report(Player player, String action, double amount, double balanceAfter, boolean incoming, String item) {
        report(player.getUniqueId(), player.getName(), action, amount, balanceAfter, incoming, item);
    }

    public void report(UUID player, String name, String action, double amount, double balanceAfter, boolean incoming,
                       String item) {
        Method bridge = resolve();
        if (bridge == null) {
            return;
        }
        try {
            bridge.invoke(null, player, name, SOURCE, action, amount, incoming, balanceAfter,
                    null, null, item, null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            warnOnce(failure);
        }
    }

    // re-resolves when the EconGuard instance changes (reload, plugman)
    private synchronized Method resolve() {
        Plugin plugin = Bukkit.getServer() == null ? null : Bukkit.getPluginManager().getPlugin("EconGuard");
        if (plugin == null || !plugin.isEnabled()) {
            return null;
        }
        if (plugin != resolvedFor) {
            resolvedFor = plugin;
            record = null;
            try {
                record = Class.forName(API, true, plugin.getClass().getClassLoader()).getMethod("record",
                        UUID.class, String.class, String.class, String.class, double.class, boolean.class,
                        double.class, UUID.class, String.class, String.class, String.class);
            } catch (ReflectiveOperationException | LinkageError unusable) {
                warnOnce(unusable);
            }
        }
        return record;
    }

    private void warnOnce(Throwable failure) {
        if (failureLogged.compareAndSet(false, true)) {
            logger.log(Level.WARNING, "Could not report Garden costs and rewards to EconGuard. Neither is affected."
                    + " Further failures are not logged.", failure);
        }
    }
}
