package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.storage.DatabaseRecords;
import com.mystipixel.royalgarden.storage.DatabaseRecords.Claim;
import com.mystipixel.royalgarden.storage.GardenRow;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/**
 * Which Gardens this server has, when they are in a database that others may share: takes one as it is needed, lets go
 * of it when nothing here needs it any more, and gives it up at once when its owner turns up on another server. There
 * is none of this for local files. Main thread only, unless it says otherwise.
 */
public final class GardenHolds {

    /** What the rest of the extension does about it. */
    public interface Here {
        /** Its owner is on it, or its world is loaded, being opened or being saved. */
        boolean needs(UUID garden);

        /** Whether its owner is on it on this server. */
        boolean hasOwner(UUID garden);

        /** Whether anyone is in its world. */
        boolean hasPlayers(UUID garden);

        /** Whether its world is loaded, or still being saved or unloaded. */
        boolean hasWorld(UUID garden);

        /** Whether its world is being opened. */
        boolean isOpening(UUID garden);

        /** Sends everyone out of its world and unloads it. Does nothing while the world is busy. */
        void closeWorld(UUID garden, boolean save);

        /** Saves and drops everything cached of it. */
        void drop(UUID garden);

        /** Another server has it. */
        void lost(UUID garden);

        /** Rows that changed on any server. */
        void changed(List<GardenRow> rows);
    }

    private final Plugin plugin;
    private final DatabaseRecords records;
    private final Here here;
    private final Map<UUID, Integer> pins = new HashMap<>();
    private final Set<UUID> wanted = ConcurrentHashMap.newKeySet();
    // a host reload cancels tasks; what waits here is done by the next tick instead
    private final Queue<Runnable> forMain = new ConcurrentLinkedQueue<>();

    public GardenHolds(Plugin plugin, DatabaseRecords records, Here here) {
        this.plugin = plugin;
        this.records = records;
        this.here = here;
        records.setListener(new DatabaseRecords.Listener() {
            @Override
            public void lost(UUID garden) {
                onMain(() -> {
                    here.lost(garden);
                    here.drop(garden);
                    here.closeWorld(garden, false);
                });
            }

            @Override
            public void wanted(List<UUID> gardens) {
                wanted.addAll(gardens);
            }

            @Override
            public void changed(List<GardenRow> rows) {
                onMain(() -> here.changed(rows));
            }
        });
    }

    public DatabaseRecords records() {
        return records;
    }

    /** From any thread. */
    public void onMain(Runnable task) {
        forMain.add(task);
        if (plugin.isEnabled()) {
            try {
                Bukkit.getScheduler().runTask(plugin, this::drain);
            } catch (org.bukkit.plugin.IllegalPluginAccessException disabling) {
                // nothing is waited for any more
            }
        }
    }

    private void drain() {
        for (Runnable task = forMain.poll(); task != null; task = forMain.poll()) {
            task.run();
        }
    }

    /** As {@code future}, but completing on the main thread. */
    public <T> CompletableFuture<T> onMain(CompletableFuture<T> future) {
        CompletableFuture<T> out = new CompletableFuture<>();
        future.whenComplete((value, error) -> onMain(() -> {
            if (error != null) {
                out.completeExceptionally(error);
            } else {
                out.complete(value);
            }
        }));
        return out;
    }

    /**
     * Makes a Garden this server's (see {@link DatabaseRecords#claim}). What is chained to the result runs on the main
     * thread, and the Garden stays here at least until that is done; {@link #pin} it there to keep it longer.
     */
    public CompletableFuture<Claim> take(UUID garden, @Nullable UUID player, @Nullable UUID profile) {
        pin(garden);
        CompletableFuture<Claim> out = new CompletableFuture<>();
        records.claim(garden, player, profile).whenComplete((claim, error) -> onMain(() -> {
            try {
                if (error != null) {
                    out.completeExceptionally(error);
                } else {
                    out.complete(claim);
                }
            } finally {
                unpin(garden);
            }
        }));
        return out;
    }

    public CompletableFuture<Claim> take(UUID garden) {
        return take(garden, null, null);
    }

    /** As {@link #take(UUID)}, for a caller who can only go on with the Garden: fails with why it can't be had. */
    public CompletableFuture<Void> require(UUID garden) {
        return take(garden).thenAccept(claim -> {
            if (claim instanceof Claim.Elsewhere elsewhere) {
                throw new ElsewhereException(elsewhere.server());
            }
            if (!(claim instanceof Claim.Ours)) {
                throw new IllegalStateException("Garden " + garden + " can't be taken: " + claim);
            }
        });
    }

    /** Another server has the Garden. */
    public static final class ElsewhereException extends RuntimeException {
        private final String server;

        ElsewhereException(String server) {
            super("it is open on server '" + server + "'");
            this.server = server;
        }

        public String server() {
            return server;
        }

        /** The server that has it, if that is why {@code error} happened. */
        public static @Nullable String in(@Nullable Throwable error) {
            for (Throwable t = error; t != null; t = t.getCause()) {
                if (t instanceof ElsewhereException elsewhere) {
                    return elsewhere.server();
                }
            }
            return null;
        }
    }

    /** Keeps a Garden here until {@link #unpin}. */
    public void pin(UUID garden) {
        pins.merge(garden, 1, Integer::sum);
    }

    public void unpin(UUID garden) {
        pins.computeIfPresent(garden, (id, count) -> count > 1 ? count - 1 : null);
    }

    /** Its owner has gone to another server, which will ask for it: closes it now unless someone is still in it. */
    public void letGo(UUID garden) {
        if (records.ready(garden) && !pins.containsKey(garden) && !here.hasOwner(garden) && !here.hasPlayers(garden)) {
            here.closeWorld(garden, true);
            releaseUnused(garden);
        }
    }

    /** Lets other servers have it if nothing here needs it any more. */
    public void releaseUnused(UUID garden) {
        if (records.held().contains(garden)) {
            releaseHeld(garden);
        }
    }

    private void releaseHeld(UUID garden) {
        if (!pins.containsKey(garden) && !here.needs(garden)) {
            here.drop(garden);
            records.release(garden);
        }
    }

    /** Once a second. */
    public void tick() {
        drain();
        for (UUID garden : List.copyOf(wanted)) {
            wanted.remove(garden);                     // it is asked for again as long as it is needed there
            if (records.ready(garden) && !pins.containsKey(garden) && !here.hasOwner(garden)) {
                here.closeWorld(garden, true);
            }
        }
        for (UUID garden : records.lost()) {
            if (here.hasWorld(garden)) {
                here.closeWorld(garden, false);
            } else if (!here.isOpening(garden)) {      // open() closes it again by itself
                here.drop(garden);
                records.forget(garden);
            }
        }
        records.held().forEach(this::releaseHeld);
    }
}
