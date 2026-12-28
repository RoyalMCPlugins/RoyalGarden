package com.mystipixel.royalgarden.hooks;

import com.mystipixel.royalskyblock.api.garden.GardenLevelUpEvent;
import com.mystipixel.royalskyblock.api.garden.GardenMilestoneEvent;
import com.mystipixel.royalskyblock.api.garden.GardenPestKillEvent;
import com.mystipixel.royalskyblock.api.garden.GardenPlotUnlockEvent;
import com.mystipixel.royalskyblock.api.garden.GardenVisitorServedEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * Calls the Garden's Bukkit events. They are RoyalSkyblock's classes, which the versions up to 2026.52.5 don't have:
 * only {@link GardenTriggers} uses this class, so without them it is this one that doesn't load.
 */
final class GardenEvents {

    private GardenEvents() {
    }

    static void plotUnlocked(Player player, UUID garden, String plot, int count) {
        Bukkit.getPluginManager().callEvent(new GardenPlotUnlockEvent(player, garden, plot, count));
    }

    static void levelUp(Player player, UUID garden, int level) {
        Bukkit.getPluginManager().callEvent(new GardenLevelUpEvent(player, garden, level));
    }

    static void visitorServed(Player player, UUID garden, String visitor, long served) {
        Bukkit.getPluginManager().callEvent(new GardenVisitorServedEvent(player, garden, visitor, served));
    }

    static void pestKilled(Player player, UUID garden, String pest, long kills) {
        Bukkit.getPluginManager().callEvent(new GardenPestKillEvent(player, garden, pest, kills));
    }

    static void milestone(Player player, UUID garden, String crop, int tier) {
        Bukkit.getPluginManager().callEvent(new GardenMilestoneEvent(player, garden, crop, tier));
    }
}
