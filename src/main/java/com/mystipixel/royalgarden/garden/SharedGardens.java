package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.storage.DatabaseRecords;
import com.mystipixel.royalgarden.storage.GardenRow;
import com.mystipixel.royalgarden.storage.StorageMove;
import com.mystipixel.royalgarden.storage.StorageSettings;
import com.mystipixel.royalskyblock.world.IslandWorldService;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/** What {@code storage.type: mysql} adds to the extension: opening the database, guarding worlds, and the moves. */
public final class SharedGardens {

    private static final String WORLDS = "garden_";
    private static final long RETRY_MILLIS = 20_000;

    private final Logger logger;
    private final StorageSettings settings;
    private final DatabaseRecords records;
    private final StorageMove move;

    private GardenHolds holds;
    private GardenOwners owners;
    private GardenWorlds gardens;
    private GardenArchive archive;
    private boolean opening;
    private long nextTry;
    // said once, not every 20 seconds
    private String lastProblem = "";
    private boolean moving;
    private boolean guarding;

    /** Throws if another server already runs in this folder. */
    public SharedGardens(StorageSettings settings, File folder, Logger logger) throws IOException {
        this.settings = settings;
        this.logger = logger;
        this.records = new DatabaseRecords(settings.database(), folder, settings.server(), logger,
                DatabaseRecords.Timing.NORMAL);
        this.move = new StorageMove(settings.database(), folder, settings.server(), logger,
                DatabaseRecords.Timing.NORMAL);
    }

    public DatabaseRecords records() {
        return records;
    }

    public GardenHolds holds() {
        return holds;
    }

    public StorageSettings settings() {
        return settings;
    }

    public void connect(Plugin plugin, GardenOwners owners, GardenWorlds gardens, GardenArchive archive,
                        IslandWorldService worlds, GardenHolds.Here here) {
        this.owners = owners;
        this.gardens = gardens;
        this.archive = archive;
        this.holds = new GardenHolds(plugin, records, here);
        owners.share(holds);
        gardens.setHolds(holds);
        try {
            worlds.guardSaves(WORLDS, name -> {
                UUID garden = GardenWorlds.idOf(name);
                return garden != null && records.mayWriteWorld(garden);
            });
            guarding = true;
        } catch (LinkageError olderHost) {
            if (!settings.fileWorlds()) {
                logger.severe("This RoyalSkyblock is too old for several servers to share Gardens. Update it before you"
                        + " start a second server on the same database.");
            }
        }
    }

    /** Once a second, on the main thread. */
    public void tick() {
        holds.tick();
        if (!owners.isOpen() && !opening && System.currentTimeMillis() >= nextTry && gardens.backendReady()) {
            open();
        }
        owners.tick();
    }

    private void open() {
        opening = true;
        CompletableFuture<List<GardenRow>> rows = new CompletableFuture<>();
        gardens.async(() -> {
            move.prepare(archive.worldIds(), settings.fileWorlds());
            rows.complete(records.start());
        }).whenComplete((done, error) -> {
            if (error != null) {
                rows.completeExceptionally(error);
            }
        });
        holds.onMain(rows).whenComplete((read, error) -> {
            opening = false;
            if (error == null) {
                owners.fill(read);
                owners.open();
                logger.info("Gardens are in the database " + settings.database().where() + "; this server is '"
                        + settings.server() + "' there.");
                return;
            }
            nextTry = System.currentTimeMillis() + RETRY_MILLIS;
            String problem = String.valueOf(error.getMessage());
            if (problem.equals(lastProblem)) {
                return;
            }
            lastProblem = problem;
            if (error instanceof StorageMove.RefusedException || error instanceof java.sql.SQLException) {
                logger.severe("Gardens stay closed: " + problem + ". It is tried again every " + RETRY_MILLIS / 1000
                        + " seconds.");
            } else {
                logger.log(Level.SEVERE, "Gardens stay closed; it is tried again every " + RETRY_MILLIS / 1000
                        + " seconds.", error);
            }
        });
    }

    /** {@code /garden storage import}. Completes on the main thread. */
    public CompletableFuture<StorageMove.Imported> importFiles() {
        return alone(() -> move.addFiles(archive.worldIds()));
    }

    /** {@code /garden storage export}: how many Gardens. Completes on the main thread. */
    public CompletableFuture<Integer> export() {
        return alone(move::export);
    }

    private <T> CompletableFuture<T> alone(java.util.concurrent.Callable<T> work) {
        if (moving || !owners.isOpen()) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    moving ? "it is still working on the last one" : "the database is not open yet"));
        }
        moving = true;
        CompletableFuture<T> result = new CompletableFuture<>();
        gardens.async(() -> result.complete(work.call())).whenComplete((done, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
            }
        });
        return holds.onMain(result).whenComplete((done, error) -> {
            moving = false;
            if (error != null) {
                logger.log(Level.WARNING, "Moving Gardens failed; nothing was changed", error);
            }
        });
    }

    /** After {@link DatabaseRecords#close}. */
    public void disconnect(IslandWorldService worlds) {
        if (guarding && worlds != null) {
            worlds.guardSaves(WORLDS, null);
            guarding = false;
        }
    }
}
