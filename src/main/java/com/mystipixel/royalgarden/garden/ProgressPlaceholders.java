package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.milestone.MilestoneCrop;
import com.mystipixel.royalgarden.milestone.MilestoneService;
import org.bukkit.OfflinePlayer;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Plots and Crop Milestones as plain numbers. They work for offline players too, from the file, so leaderboard
 * plugins can rank by them.
 */
public final class ProgressPlaceholders {

    private final GardenWorlds gardens;
    private final MilestoneService milestones;

    public ProgressPlaceholders(GardenWorlds gardens, MilestoneService milestones) {
        this.gardens = gardens;
        this.milestones = milestones;
    }

    /** Null if the key is not one of ours. */
    public String resolve(OfflinePlayer player, String key) {
        String params = key.toLowerCase(Locale.ROOT);
        if (params.equals("plots_total")) {
            return String.valueOf(GardenLayout.farmableCount());
        }
        UUID garden = GardenOwners.peek(player);
        switch (params) {
            case "plots_unlocked": {
                GardenStore.Summary saved = garden == null ? null : gardens.summary(garden);
                return saved == null ? "0" : String.valueOf(saved.plots());
            }
            case "milestones_harvested": {
                long sum = 0;
                for (long total : totals(garden).values()) {
                    sum += total;
                }
                return String.valueOf(sum);
            }
            case "milestones_tiers": {
                Map<String, Long> totals = totals(garden);
                int sum = 0;
                for (MilestoneCrop crop : milestones.config().crops()) {
                    sum += crop.tierOf(totals.getOrDefault(crop.id(), 0L));
                }
                return String.valueOf(sum);
            }
            default:
                break;
        }
        if (!params.startsWith("milestone_")) {
            return null;
        }
        boolean tier = params.endsWith("_tier");
        if (!tier && !params.endsWith("_harvested")) {
            return null;
        }
        String id = params.substring("milestone_".length(), params.lastIndexOf('_'));
        MilestoneCrop crop = milestones.config().crop(id);
        if (crop == null) {
            return null;
        }
        long total = totals(garden).getOrDefault(crop.id(), 0L);
        return tier ? String.valueOf(crop.tierOf(total)) : String.valueOf(total);
    }

    private Map<String, Long> totals(UUID garden) {
        return garden == null ? Map.of() : milestones.store().peek(garden);
    }
}
