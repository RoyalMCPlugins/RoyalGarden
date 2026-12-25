package com.mystipixel.royalgarden.hooks;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiPredicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * RoyalContests, by reflection, so there is no build-time dependency: its menu, and its medals as a price. Without
 * it, or with a version that has no medals to spend, there is nothing to open or to pay with. Main thread.
 */
public class ContestsHook {

    /** A medal, named as a currency in a cost: {@code 5 gold_medals}. */
    public enum Medal {
        GOLD, SILVER, BRONZE;

        /** Null if {@code currency} is not a medal. */
        public static Medal ofCurrency(String currency) {
            for (Medal medal : values()) {
                if ((medal.key() + "_medals").equalsIgnoreCase(currency)) {
                    return medal;
                }
            }
            return null;
        }

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static final String API = "com.mystipixel.royalcontests.api.RoyalContestsApi";
    private static final String MENU_PERMISSION = "royalcontests.menu";

    private final Logger logger;
    private final BiPredicate<Player, String> refused;
    private Plugin resolvedFor;
    private Method medals;
    private Method take;
    private Method give;

    /** @param refused whether the player's gamemode blocks this command; if so it has told them */
    public ContestsHook(Logger logger, BiPredicate<Player, String> refused) {
        this.refused = refused;
        this.logger = logger;
    }

    /** Whether the player can open the contests. */
    public boolean opensFor(Player player) {
        return plugin() != null && player.hasPermission(MENU_PERMISSION);
    }

    public void open(Player player) {
        if (opensFor(player) && !refused.test(player, "contests")) {
            player.performCommand("royalcontests:contests");
        }
    }

    /** Whether medals can be paid with. */
    public boolean hasMedals() {
        return resolve();
    }

    /** How many an online player has. Can be a moment old. */
    public int count(UUID player, Medal medal) {
        return resolve() && call(medals, player, medal.key()) instanceof Integer count ? count : 0;
    }

    /** Completes on the main thread; true only once they were taken. */
    public CompletableFuture<Boolean> take(UUID player, Medal medal, int amount) {
        return move(take, player, medal, amount);
    }

    /** Completes on the main thread; true only once they were given. */
    public CompletableFuture<Boolean> give(UUID player, Medal medal, int amount) {
        return move(give, player, medal, amount);
    }

    @SuppressWarnings("unchecked")
    private CompletableFuture<Boolean> move(Method method, UUID player, Medal medal, int amount) {
        return resolve() && call(method, player, medal == Medal.GOLD ? amount : 0, medal == Medal.SILVER ? amount : 0,
                medal == Medal.BRONZE ? amount : 0) instanceof CompletableFuture<?> done
                ? (CompletableFuture<Boolean>) done : CompletableFuture.completedFuture(false);
    }

    private Object call(Method method, Object... arguments) {
        try {
            return method.invoke(null, arguments);
        } catch (InvocationTargetException failure) {
            logger.log(Level.WARNING, "RoyalContests failed on medals", failure.getCause());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logger.log(Level.WARNING, "RoyalContests failed on medals", failure);
        }
        return null;
    }

    private static Plugin plugin() {
        Plugin plugin = Bukkit.getServer() == null ? null : Bukkit.getPluginManager().getPlugin("RoyalContests");
        return plugin == null || !plugin.isEnabled() ? null : plugin;
    }

    // re-resolves when the RoyalContests instance changes (reload, plugman)
    private boolean resolve() {
        Plugin plugin = plugin();
        if (plugin == null) {
            return false;
        }
        if (plugin != resolvedFor) {
            resolvedFor = plugin;
            medals = take = give = null;
            try {
                Class<?> api = Class.forName(API, true, plugin.getClass().getClassLoader());
                Method count = api.getMethod("medals", UUID.class, String.class);
                take = api.getMethod("takeMedals", UUID.class, int.class, int.class, int.class);
                give = api.getMethod("giveMedals", UUID.class, int.class, int.class, int.class);
                medals = count;
            } catch (ReflectiveOperationException | LinkageError older) {
                logger.warning("This RoyalContests has no medals the Garden can take: what costs medals is not for"
                        + " sale. Update RoyalContests.");
            }
        }
        return medals != null;
    }
}
