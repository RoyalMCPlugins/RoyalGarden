package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.api.CoopForfeitClaimEvent;
import com.mystipixel.royalskyblock.api.CoopForfeitExpireEvent;
import com.mystipixel.royalskyblock.api.CoopPayoutEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * What becomes of a Garden when its player is no longer in the coop: it follows a payout to another profile, and
 * goes when what they left behind is claimed or runs out (a Garden cannot be handed over: whoever claims has
 * their own). In a class of its own because hosts up to 2026.52.0 do not have these events; without them such a
 * Garden is simply kept.
 */
public final class CoopGardens implements Listener {

    private final GardenOwners owners;
    private final ItemMoves moves;

    public CoopGardens(GardenOwners owners, ItemMoves moves) {
        this.owners = owners;
        this.moves = moves;
    }

    /** Whether this host has the events. */
    public static boolean supported() {
        try {
            Class.forName("com.mystipixel.royalskyblock.api.CoopPayoutEvent", false,
                    CoopGardens.class.getClassLoader());
            Class.forName("com.mystipixel.royalskyblock.api.CoopForfeitClaimEvent", false,
                    CoopGardens.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError older) {
            return false;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPayout(CoopPayoutEvent event) {
        moves.paidOut(event);                          // first: the Garden may be settled right away
        owners.paidOut(event.getPlayer().getUniqueId(), event.getFromProfile(), event.getToProfile());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClaim(CoopForfeitClaimEvent event) {
        owners.delete(event.getFormerMember(), event.getProfileId(), "what they left on a coop was claimed");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onExpire(CoopForfeitExpireEvent event) {
        owners.delete(event.getFormerMember(), event.getProfileId(), "what they left on a coop expired");
    }
}
