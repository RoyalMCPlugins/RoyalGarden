package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalskyblock.world.IslandWorldService;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Unloads Gardens nobody is in, and saves the ones in use now and then. The host's unloader only walks island
 * worlds, so without this every Garden opened since boot stays in memory.
 *
 * <p>An empty Garden is saved at once, then unloaded after {@code world.unload-grace-seconds}, so a quick trip
 * out and back doesn't pay for a save and a load. A Garden with a build still queued waits for it.
 */
public final class GardenUnloader {

    private final Plugin plugin;
    private final GardenConfig config;
    private final IslandWorldService worlds;
    private final GardenWorlds gardens;
    private final BuildQueue queue;
    private final Logger logger;

    // world name to when it was first seen empty; present only while empty and loaded
    private final Map<String, Long> emptySince = new ConcurrentHashMap<>();
    private final Set<String> unloading = ConcurrentHashMap.newKeySet();
    // world name to when its last autosave started, while occupied
    private final Map<String, Long> savedAt = new ConcurrentHashMap<>();

    public GardenUnloader(Plugin plugin, GardenConfig config, IslandWorldService worlds, GardenWorlds gardens,
                          BuildQueue queue, Logger logger) {
        this.plugin = plugin;
        this.config = config;
        this.worlds = worlds;
        this.gardens = gardens;
        this.queue = queue;
        this.logger = logger;
        gardens.onOpened(this::touch);
    }

    /** Someone is on their way in: start the empty clock again. */
    public void touch(String name) {
        emptySince.remove(name);
    }

    /** Main thread, once a second. */
    public void tick() {
        long now = System.currentTimeMillis();
        long graceMillis = config.unloadGraceSeconds() * 1000L;
        long autosaveMillis = config.autosaveMinutes() * 60_000L;
        List<String> due = new ArrayList<>();
        List<World> ready = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (World world : Bukkit.getWorlds()) {
            if (!GardenWorlds.isGarden(world)) {
                continue;
            }
            String name = world.getName();
            seen.add(name);
            if (unloading.contains(name)) {
                continue;
            }
            UUID owner = GardenWorlds.ownerOf(world);
            if (owner != null && gardens.isOpening(owner)) {
                emptySince.remove(name);    // being opened or created: someone is about to arrive
                continue;
            }
            if (!world.getPlayers().isEmpty()) {
                emptySince.remove(name);
                if (now - savedAt.computeIfAbsent(name, opened -> now) >= autosaveMillis && autosaveMillis > 0) {
                    due.add(name);
                }
                continue;
            }
            if (queue.isBuilding(name)) {
                emptySince.remove(name);    // a paste is still writing; start the clock once it is done
                continue;
            }
            Long since = emptySince.get(name);
            if (since == null) {
                emptySince.put(name, now);
                save(name);                 // just emptied: a crash during the grace period loses nothing
                continue;
            }
            if (now - since >= graceMillis) {
                ready.add(world);
            }
        }
        savedAt.keySet().retainAll(seen);
        // the longest unsaved first, and enough each second to get through them all in time
        due.sort(Comparator.comparingLong(name -> savedAt.getOrDefault(name, 0L)));
        for (String name : due.subList(0, Math.min(due.size(), savesPerPass(savedAt.size(), autosaveMillis)))) {
            savedAt.put(name, now);
            save(name);
        }
        emptySince.keySet().retainAll(seen);   // unloaded or deleted elsewhere: a re-created Garden starts fresh
        ready.sort(Comparator.comparingLong(world -> emptySince.getOrDefault(world.getName(), now)));
        int budget = config.maxUnloadsPerTick();
        for (int i = 0; i < Math.min(budget, ready.size()); i++) {
            unload(ready.get(i));
        }
    }

    // Spread over the interval instead of every Garden in the same tick.
    static int savesPerPass(int gardens, long autosaveMillis) {
        long passes = Math.max(1, autosaveMillis / 1000 / 2);
        return (int) Math.max(1, (gardens + passes - 1) / passes);
    }

    private void save(String name) {
        if (gardens.isBusy(name)) {
            return;                         // the save in flight is recent enough
        }
        gardens.saveWorld(name);
    }

    private void unload(World world) {
        String name = world.getName();
        UUID owner = GardenWorlds.ownerOf(world);
        if (gardens.isBusy(name)) {
            return;                         // a save is still landing; next pass
        }
        unloading.add(name);
        CompletableFuture<Void> unloaded = worlds.unloadIsland(name, true);
        gardens.track(name, unloaded);
        unloaded.whenComplete((ignored, error) -> {
            // cleared here, not in a scheduled task: a cancelled task would leave the Garden stuck as unloading
            unloading.remove(name);
            emptySince.remove(name);
            if (error != null) {
                // someone walked in meanwhile, or the save failed: it stays loaded and is tried again later
                logger.warning("Could not unload Garden '" + name + "': " + error.getMessage());
                return;
            }
            if (owner != null) {
                if (Bukkit.isPrimaryThread()) {
                    gardens.forget(owner);
                } else if (plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin, () -> gardens.forget(owner));
                }
            }
        });
    }
}
