package com.mystipixel.royalgarden.milestone;

import org.bukkit.GameMode;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Which breaks count toward milestones: a milestone crop, in a counting world, by a non-creative player,
 * fully grown if it has an age, and not player-placed for natural-only crops. Sugar cane and cactus count
 * the column that falls with them. {@code drops} counting lets Fortune count, but auto-pickup plugins hide
 * drops from it, so {@code blocks} is the default.
 */
public final class MilestoneListener implements Listener {

    private record Pending(Player player, MilestoneCrop crop, int stackedAbove) {
    }

    /** Told about every break that counts; this is how a harvest can bring a pest. */
    public interface HarvestHook {
        void harvested(Player player, Block block, MilestoneCrop crop);
    }

    private final MilestoneService milestones;
    private final PlacedBlocks placed;
    private final Map<Long, Pending> pending = new HashMap<>();
    private HarvestHook hook = (player, block, crop) -> { };

    public MilestoneListener(MilestoneService milestones, PlacedBlocks placed) {
        this.milestones = milestones;
        this.placed = placed;
    }

    public void onHarvest(HarvestHook hook) {
        this.hook = hook == null ? (player, block, crop) -> { } : hook;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        MilestoneConfig config = milestones.config();
        Block block = event.getBlock();
        MilestoneCrop crop = config.byBlock(block.getType());
        if (crop == null || !config.counts(block.getWorld())) {
            return;
        }
        boolean natural = !crop.naturalOnly() || !placed.isPlaced(block);
        if (crop.naturalOnly()) {
            placed.unmark(block);
        }
        Player player = event.getPlayer();
        if (!natural || player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        if (crop.requireRipe() && block.getBlockData() instanceof Ageable ageable
                && ageable.getAge() < ageable.getMaximumAge()) {
            return;
        }
        int stacked = crop.stacked() ? stackedAbove(block, crop) : 0;
        if (config.counting() == MilestoneConfig.Counting.DROPS) {
            pending.put(key(block), new Pending(player, crop, stacked));
        } else {
            milestones.record(player, crop, (long) crop.points() * (1 + stacked));
        }
        hook.harvested(player, block, crop);
    }

    private int stackedAbove(Block block, MilestoneCrop crop) {
        // the whole column falls, so all of it is unmarked; at most 32 of its natural blocks count
        List<Block> column = new ArrayList<>();
        Block above = block.getRelative(BlockFace.UP);
        while (crop.blocks().contains(above.getType()) && (crop.naturalOnly() || column.size() < 32)) {
            column.add(above);
            above = above.getRelative(BlockFace.UP);
        }
        return Math.min(32, crop.naturalOnly() ? placed.unmarkColumn(column) : column.size());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrops(BlockDropItemEvent event) {
        Pending waiting = pending.remove(key(event.getBlock()));
        if (waiting == null) {
            return;
        }
        long count = waiting.stackedAbove();
        for (Item item : event.getItems()) {
            if (waiting.crop().drops().contains(item.getItemStack().getType())) {
                count += item.getItemStack().getAmount();
            }
        }
        milestones.record(waiting.player(), waiting.crop(), count);
    }

    /** The owner left, or switched to another profile. */
    public void left(UUID garden) {
        milestones.store().unload(garden);
        milestones.forget(garden);
    }

    /** Forget breaks whose drops never came, so the map cannot grow. */
    public void clearStale() {
        pending.clear();
    }

    private static long key(Block block) {
        return ((long) block.getX() & 0x3FFFFFF) << 38 | ((long) block.getZ() & 0x3FFFFFF) << 12
                | ((long) block.getY() & 0xFFF);
    }
}
