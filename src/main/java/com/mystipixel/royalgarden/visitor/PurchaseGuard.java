package com.mystipixel.royalgarden.visitor;

import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalskyblock.api.ProfilePreSwitchEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Holds a profile switch while a visitor's items are being bought: they would be paid for on one profile and
 * delivered on the other. In a class of its own because hosts up to 2026.52.0 do not have the event.
 */
public final class PurchaseGuard implements Listener {

    private final VisitorBazaar bazaar;
    private final Messages messages;

    public PurchaseGuard(VisitorBazaar bazaar, Messages messages) {
        this.bazaar = bazaar;
        this.messages = messages;
    }

    public static boolean supported() {
        try {
            Class.forName("com.mystipixel.royalskyblock.api.ProfilePreSwitchEvent", false,
                    PurchaseGuard.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError older) {
            return false;
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onSwitch(ProfilePreSwitchEvent event) {
        if (!event.isForced() && bazaar.isBuying(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.setDenyMessage(messages.raw("visitor-bazaar-busy"));
        }
    }
}
