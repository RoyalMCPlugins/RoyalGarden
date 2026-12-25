package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.api.ProfilePreSwitchEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Keeps a player on this server while something they are buying is still being paid. In a class of its own because
 * older hosts don't have the event.
 */
public final class ServerSwitches implements Listener {

    private final Purchases purchases;

    public ServerSwitches(Purchases purchases) {
        this.purchases = purchases;
    }

    /** Whether this host has the event. */
    public static boolean supported() {
        try {
            Class.forName("com.mystipixel.royalskyblock.api.ProfilePreSwitchEvent", false,
                    ServerSwitches.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError older) {
            return false;
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSwitch(ProfilePreSwitchEvent event) {
        // by name: hosts before 2026.52.2 have no such cause
        if (event.getCause().name().equals("SERVER_CHANGE") && purchases.isPaying(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }
}
