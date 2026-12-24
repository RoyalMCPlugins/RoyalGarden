package com.mystipixel.royalgarden.api;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;

import java.util.UUID;

/**
 * Something a player did in their Garden, called on the main thread once it has happened and been saved.
 * The same moments are libreforge triggers: see {@link com.mystipixel.royalgarden.hooks.GardenTriggers}.
 */
public abstract class GardenEvent extends Event {

    private final Player player;
    private final UUID garden;

    protected GardenEvent(Player player, UUID garden) {
        this.player = player;
        this.garden = garden;
    }

    public Player getPlayer() {
        return player;
    }

    /** The Garden's id: one per player and Skyblock profile, not the player's own id. */
    public UUID getGarden() {
        return garden;
    }
}
