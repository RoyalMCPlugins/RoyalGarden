package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.storage.GardenRecords;
import com.mystipixel.royalskyblock.world.IslandWorldService;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Copies of Gardens kept on disk: everything, once, before Gardens are given to profiles ({@code
 * backups/}), and each Garden about to be deleted with its profile ({@code deleted/}). A copy is the
 * Garden's store files plus its world as the host's store holds it ({@code world.slime}).
 *
 * <p>Every method blocks on files or the world store: never call them on the main thread.
 */
public final class GardenArchive {

    /** Every folder that keeps one {@code <garden id>.yml} per Garden. */
    public static final List<String> STORES = List.of("gardens", "milestones", "visitors", "upgrades", "composter",
            "pests");

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final File dataFolder;
    private final GardenRecords records;
    private final IslandWorldService worlds;
    private final Logger logger;

    public GardenArchive(File dataFolder, GardenRecords records, IslandWorldService worlds, Logger logger) {
        this.dataFolder = dataFolder;
        this.records = records;
        this.worlds = worlds;
        this.logger = logger;
    }

    /** Every Garden id with a store file. */
    public Set<UUID> storedIds() {
        Set<UUID> ids = new HashSet<>();
        for (String store : STORES) {
            ids.addAll(GardenOwners.idsIn(new File(dataFolder, store)));
        }
        return ids;
    }

    /** Every Garden id with a world. */
    public Set<UUID> worldIds() throws Exception {
        Set<UUID> ids = new HashSet<>();
        for (String name : worlds.listWorldNames()) {
            UUID id = GardenWorlds.idOf(name);
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    /**
     * Copies every store folder and Garden world into a new folder under {@code backups/}. Throws if any of it
     * could not be copied, so the caller can leave the originals as they are.
     *
     * @return the folder
     */
    public File backUp(Collection<UUID> withWorlds) throws Exception {
        File target = fresh("backups", "profile-gardens-" + STAMP.format(LocalDateTime.now()));
        for (String store : STORES) {
            File from = new File(dataFolder, store);
            File[] files = from.listFiles(File::isFile);
            if (files == null) {
                continue;
            }
            Path into = Files.createDirectories(new File(target, store).toPath());
            for (File file : files) {
                Files.copy(file.toPath(), into.resolve(file.getName()), StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        Path into = Files.createDirectories(new File(target, "worlds").toPath());
        for (UUID id : new TreeSet<>(withWorlds)) {
            String name = GardenWorlds.worldName(id);
            Files.write(into.resolve(name + ".slime"), worlds.exportWorld(name));
        }
        return target;
    }

    /** Copies one Garden into a new folder under {@code deleted/}. Throws if any of it could not be copied. */
    public File keep(UUID garden, String owner, String reason) throws Exception {
        File target = fresh("deleted", STAMP.format(LocalDateTime.now()) + "-" + garden);
        for (GardenRecords.Kind kind : GardenRecords.Kind.values()) {
            String text = records.load(kind, garden);
            if (text != null) {
                Files.writeString(target.toPath().resolve(kind.folder() + ".yml"), text);
            }
        }
        String name = GardenWorlds.worldName(garden);
        if (worlds.listWorldNames().contains(name)) {
            Files.write(target.toPath().resolve("world.slime"), worlds.exportWorld(name));
        }
        Files.writeString(target.toPath().resolve("about.txt"), "Garden " + garden + "\nPlayer " + owner + "\nDeleted because "
                + reason + "\n");
        return target;
    }

    /** Removes what was saved of a Garden, once it has been {@link #keep kept}. */
    public void removeRecords(UUID garden) throws IOException {
        for (GardenRecords.Kind kind : GardenRecords.Kind.values()) {
            records.remove(kind, garden);
        }
    }

    /** Removes copies in {@code deleted/} older than this. 0 keeps them for good. */
    public void prune(int days) {
        File[] kept = new File(dataFolder, "deleted").listFiles(File::isDirectory);
        if (days <= 0 || kept == null) {
            return;
        }
        String oldest = STAMP.format(LocalDateTime.now().minusDays(days));
        for (File copy : kept) {
            // only folders this class named: <stamp>-<garden id>
            if (!copy.getName().matches("\\d{8}-\\d{6}-[0-9a-f-]{36}(-\\d+)?")
                    || copy.getName().compareTo(oldest) >= 0) {
                continue;
            }
            try (Stream<Path> inside = Files.walk(copy.toPath())) {
                for (Path path : inside.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
                logger.info("Removed the copy of a deleted Garden kept for " + days + " days: " + copy.getName());
            } catch (IOException failed) {
                logger.warning("Could not remove " + copy + ": " + failed.getMessage());
            }
        }
    }

    private File fresh(String folder, String name) throws IOException {
        File parent = new File(dataFolder, folder);
        File target = new File(parent, name);
        for (int n = 2; target.exists(); n++) {
            target = new File(parent, name + "-" + n);
        }
        Files.createDirectories(target.toPath());
        return target;
    }
}
