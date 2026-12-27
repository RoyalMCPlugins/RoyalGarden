package com.mystipixel.royalgarden.level;

import com.mystipixel.royalgarden.hooks.GardenTriggers;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.garden.GardenOwners;
import com.mystipixel.royalgarden.garden.GardenState;
import com.mystipixel.royalgarden.garden.GardenStore;
import com.mystipixel.royalgarden.garden.GardenWorlds;
import com.mystipixel.royalgarden.garden.RewardCommands;
import com.mystipixel.royalgarden.milestone.Tiers;
import com.mystipixel.royalskyblock.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Garden Levels. XP is saved in the owner's Garden state, so {@code /garden reset} clears it. It comes
 * from milestone tiers, plot purchases and {@code /garden xp <player> give <n>}. Nothing spends XP; each
 * level reached pays {@code rewards.every-level} plus {@code rewards.by-level.<n>} once.
 */
public final class GardenLevels {

    private final LevelConfig config;
    private final GardenWorlds gardens;
    private final Messages messages;

    public GardenLevels(LevelConfig config, GardenWorlds gardens, Messages messages) {
        this.config = config;
        this.gardens = gardens;
        this.messages = messages;
    }

    public LevelConfig config() {
        return config;
    }

    public long xp(UUID owner) {
        return gardens.state(owner).xp();
    }

    public int level(UUID owner) {
        return levelOf(gardens.state(owner));
    }

    public int levelOf(GardenState state) {
        return levelOf(state.xp(), state.levelPaid());
    }

    private int levelOf(long xp, int levelPaid) {
        if (!config.isUsable()) {
            return Math.max(1, levelPaid);             // levels.yml is broken: what they are known to have reached
        }
        return config.enabled() ? config.levelOf(xp) : config.maxLevel();
    }

    /** For placeholders of offline players, from any thread: 0 for a player without a Garden. */
    public int savedLevel(UUID owner) {
        GardenStore.Summary saved = gardens.summary(owner);
        return saved == null ? 0 : levelOf(saved.xp(), saved.levelPaid());
    }

    /** As {@link #savedLevel}. */
    public long savedXp(UUID owner) {
        GardenStore.Summary saved = gardens.summary(owner);
        return saved == null ? 0 : saved.xp();
    }

    /** For placeholders: see {@link GardenWorlds#peekState}. Null while not loaded. */
    public GardenState peekState(UUID owner) {
        return gardens.peekState(owner);
    }

    /**
     * Pays out any levels the gain reaches.
     *
     * @param reason a message key describing the source, or null to say nothing about the gain
     */
    public void give(UUID owner, long amount, String reason) {
        if (!config.enabled() || amount <= 0) {
            return;
        }
        GardenState state = gardens.state(owner);
        if (state.readOnly()) {
            return;
        }
        if (!config.isUsable()) {
            // counted now; the levels are paid once the file is fixed
            if (state.levelPaid() == 0 && state.xp() == 0) {
                state.setLevelPaid(1);
            }
            state.setXp(state.xp() + amount);
            gardens.saveLater(state);
            return;
        }
        int paid = state.levelPaid() > 0 ? state.levelPaid() : config.levelOf(state.xp());
        state.setXp(state.xp() + amount);
        int after = record(owner, state, paid);

        Player online = GardenOwners.onlineOwner(owner);
        if (online != null && reason != null && config.announceXpGains()) {
            messages.actionBar(online, "level-xp-gained", append(placeholders(owner),
                    "%amount%", String.format("%,d", amount), "%reason%", messages.raw(reason)));
        }
        for (int level = paid + 1; level <= after; level++) {
            reach(owner, level);
        }
    }

    // Saves the XP with the levels to be paid now; returns the highest of them. The rewards go to the profile the player
    // is on, so those of another one wait until they are there, and so do all while the Garden can't be saved.
    private int record(UUID owner, GardenState state, int paid) {
        int after = config.levelOf(state.xp());
        if (after > paid && (!gardens.mayPay(owner) || !GardenOwners.isInUse(owner))) {
            after = paid;
        }
        state.setLevelPaid(Math.max(paid, after));
        if (after > paid) {
            gardens.save(state);                       // on disk before it is paid, so a crash cannot pay it twice
        } else {
            gardens.saveLater(state);
        }
        return after;
    }

    /** Admin correction: pays nothing. */
    public void set(UUID owner, long xp) {
        GardenState state = gardens.state(owner);
        if (state.readOnly()) {
            return;
        }
        int before = config.levelOf(state.xp());
        state.setXp(xp);
        if (config.isUsable()) {
            int after = config.levelOf(state.xp());
            // taking levels away lets them be earned again; otherwise what was paid stays paid
            state.setLevelPaid(after < before ? after : Math.max(state.levelPaid(), after));
        }
        gardens.save(state);
    }

    /**
     * Notes what a Garden from before levels were recorded has been paid, as its player arrives, so a curve
     * changed later is measured against it. Pays the levels that had to wait for them.
     */
    public void arrived(UUID owner) {
        if (!config.isUsable() || !config.enabled()) {
            return;
        }
        GardenState state = gardens.state(owner);
        if (state.levelPaid() == 0 && state.xp() > 0 && !state.readOnly()) {
            state.setLevelPaid(config.levelOf(state.xp()));
            gardens.saveLater(state);
        }
        int paid = state.levelPaid();
        if (paid > 0 && config.levelOf(state.xp()) > paid && !state.readOnly()) {
            int after = record(owner, state, paid);
            for (int level = paid + 1; level <= after; level++) {
                reach(owner, level);
            }
        }
    }

    private void reach(UUID owner, int level) {
        UUID playerId = GardenOwners.playerOf(owner);
        String[] placeholders = append(placeholders(owner), "%player%", GardenOwners.nameOf(owner), "%uuid%",
                playerId.toString(),
                "%reached%", String.valueOf(level), "%reached_roman%", Tiers.roman(level));
        Player online = Bukkit.getPlayer(playerId);
        if (online != null) {
            messages.send(online, "level-up", placeholders);
            String sound = config.levelUpSound();
            if (sound != null && !sound.isBlank()) {
                online.playSound(online.getLocation(), sound.trim().toLowerCase(Locale.ROOT), 1f, 1f);
            }
        }
        if (config.broadcastLevelUps()) {
            String line = messages.raw("level-broadcast", placeholders);
            if (!line.isEmpty()) {
                Bukkit.broadcast(Text.color(line));
            }
        }
        ConfigurationSection rewards = config.rewards();
        List<String> commands = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        if (rewards != null) {
            commands.addAll(rewards.getStringList("every-level.commands"));
            lines.addAll(rewards.getStringList("every-level.messages"));
            commands.addAll(rewards.getStringList("by-level." + level + ".commands"));
            lines.addAll(rewards.getStringList("by-level." + level + ".messages"));
        }
        RewardCommands.run(playerId, GardenOwners.nameOf(owner), RewardCommands.Kind.LEVEL, "level " + level,
                Messages.fillAll(commands, placeholders));
        if (online != null) {
            for (String line : lines) {
                online.sendMessage(Text.color(Messages.fill(line, placeholders)));
            }
            if (online.equals(GardenOwners.onlineOwner(owner))) {      // not while on another profile
                GardenTriggers.levelUp(online, owner, level);
            }
        }
    }

    public String[] placeholders(UUID owner) {
        long xp = xp(owner);
        int level = config.levelOf(xp);
        long next = config.nextThreshold(level);
        long start = config.levelStart(level);
        double fraction = next < 0 ? 1.0 : (double) (xp - start) / Math.max(1, next - start);
        return new String[]{
                "%level%", String.valueOf(level),
                "%level_roman%", Tiers.roman(level),
                "%max_level%", String.valueOf(config.maxLevel()),
                "%xp%", String.format("%,d", xp),
                "%next%", next < 0 ? messages.raw("level-maxed") : String.format("%,d", next),
                "%remaining%", next < 0 ? "0" : String.format("%,d", next - xp),
                "%percent%", String.valueOf((int) Math.floor(fraction * 100)),
                "%bar%", config.bar(fraction)};
    }

    private static String[] append(String[] base, String... more) {
        String[] out = new String[base.length + more.length];
        System.arraycopy(base, 0, out, 0, base.length);
        System.arraycopy(more, 0, out, base.length, more.length);
        return out;
    }
}
