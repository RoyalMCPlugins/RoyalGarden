package com.mystipixel.royalgarden.level;

import com.mystipixel.royalgarden.garden.GardenOwners;
import com.mystipixel.royalgarden.garden.GardenState;
import org.bukkit.OfflinePlayer;

import java.util.Locale;

/**
 * Garden Level for {@code %royalgarden_<key>%}, without PlaceholderAPI types.
 *
 * <pre>
 *   %royalgarden_level%        the player's Garden Level
 *   %royalgarden_xp%           their Garden XP
 *   %royalgarden_max_level%    the highest level levels.yml defines
 * </pre>
 *
 * <p>Offline players are read from their Garden's file without loading it; {@code 0} if they have no Garden.
 */
public final class LevelPlaceholders {

    private final GardenLevels levels;

    public LevelPlaceholders(GardenLevels levels) {
        this.levels = levels;
    }

    /** Null if the key is not one of ours. */
    public String resolve(OfflinePlayer player, String key) {
        String params = key.toLowerCase(Locale.ROOT);
        switch (params) {
            case "level": {
                if (!player.isOnline()) {
                    return String.valueOf(levels.savedLevel(GardenOwners.peek(player)));
                }
                if (levels.config().isUsable() && !levels.config().enabled()) {
                    return String.valueOf(levels.config().maxLevel());
                }
                GardenState state = levels.peekState(GardenOwners.peek(player));
                return state != null ? String.valueOf(levels.levelOf(state)) : "0";
            }
            case "xp": {
                if (!player.isOnline()) {
                    return String.valueOf(levels.savedXp(GardenOwners.peek(player)));
                }
                GardenState state = levels.peekState(GardenOwners.peek(player));
                return state != null ? String.valueOf(state.xp()) : "0";
            }
            case "max_level":
                return String.valueOf(levels.config().maxLevel());
            default:
                return null;
        }
    }
}
