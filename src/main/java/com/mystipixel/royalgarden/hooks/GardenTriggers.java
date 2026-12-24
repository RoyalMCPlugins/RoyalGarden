package com.mystipixel.royalgarden.hooks;

import com.mystipixel.royalgarden.api.GardenEvent;
import com.mystipixel.royalgarden.api.GardenLevelUpEvent;
import com.mystipixel.royalgarden.api.GardenMilestoneEvent;
import com.mystipixel.royalgarden.api.GardenPestKillEvent;
import com.mystipixel.royalgarden.api.GardenPlotUnlockEvent;
import com.mystipixel.royalgarden.api.GardenVisitorServedEvent;
import com.mystipixel.royalskyblock.libreforge.RoyalTrigger;
import com.willfp.libreforge.triggers.Triggers;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Tells other plugins what happens in Gardens: a Bukkit event each ({@link GardenEvent}) and a libreforge
 * trigger, so quests, battle passes and any other Eco config can reward it. Every trigger has the player, a
 * {@code text} and a {@code value}.
 */
public final class GardenTriggers {

    private static final RoyalTrigger PLOT = trigger("garden_plot_unlock",
            "Fires when a player buys a Garden plot. text is the plot, value the plots now owned.");
    private static final RoyalTrigger LEVEL = trigger("garden_level_up",
            "Fires when a player's Garden reaches a new level. value is the level.");
    private static final RoyalTrigger VISITOR = trigger("garden_visitor_served",
            "Fires when a player serves a Garden visitor. text is the visitor, value the visitors served so far.");
    private static final RoyalTrigger PEST = trigger("garden_pest_kill",
            "Fires when a player kills a Garden pest. text is the pest, value the pests killed so far.");
    private static final RoyalTrigger MILESTONE = trigger("garden_milestone",
            "Fires when a player reaches a Crop Milestone. text is the crop, value the tier.");

    private static Logger logger = Logger.getLogger("RoyalGarden");

    private GardenTriggers() {
    }

    private static RoyalTrigger trigger(String id, String description) {
        return new RoyalTrigger(id, description, "skyblock");
    }

    public static void register(Logger log) {
        logger = log;
        for (RoyalTrigger trigger : new RoyalTrigger[]{PLOT, LEVEL, VISITOR, PEST, MILESTONE}) {
            if (Triggers.INSTANCE.get(trigger.getId()) != trigger) {
                Triggers.INSTANCE.register(trigger);
            }
        }
    }

    public static void plotUnlocked(Player player, UUID garden, String plot, int count) {
        fire(new GardenPlotUnlockEvent(player, garden, plot, count), PLOT, plot, count);
    }

    public static void levelUp(Player player, UUID garden, int level) {
        fire(new GardenLevelUpEvent(player, garden, level), LEVEL, "", level);
    }

    public static void visitorServed(Player player, UUID garden, String visitor, long served) {
        fire(new GardenVisitorServedEvent(player, garden, visitor, served), VISITOR, visitor, served);
    }

    public static void pestKilled(Player player, UUID garden, String pest, long kills) {
        fire(new GardenPestKillEvent(player, garden, pest, kills), PEST, pest, kills);
    }

    public static void milestone(Player player, UUID garden, String crop, int tier) {
        fire(new GardenMilestoneEvent(player, garden, crop, tier), MILESTONE, crop, tier);
    }

    // What they did is already done and paid for: another plugin's mistake must not reach the caller.
    private static void fire(GardenEvent event, RoyalTrigger trigger, String text, double value) {
        try {
            Bukkit.getPluginManager().callEvent(event);
            trigger.fire(event.getPlayer(), null, text, value);
        } catch (RuntimeException | LinkageError failed) {
            logger.log(Level.WARNING, "Something reacting to " + trigger.getId() + " failed", failed);
        }
    }
}
