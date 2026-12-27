package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.storage.LocalRecords;
import com.mystipixel.royalskyblock.world.IslandWorldService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GardenArchiveTest {

    private static final UUID GARDEN = UUID.randomUUID();
    private static final byte[] WORLD = {1, 2, 3};

    @TempDir
    File folder;

    private GardenArchive archive(Map<String, byte[]> worlds) {
        IslandWorldService service = (IslandWorldService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IslandWorldService.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "listWorldNames" -> List.copyOf(worlds.keySet());
                    case "exportWorld" -> {
                        byte[] world = worlds.get((String) args[0]);
                        if (world == null) {
                            throw new java.io.IOException("no world " + args[0]);
                        }
                        yield world;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        Logger logger = Logger.getLogger("test");
        return new GardenArchive(folder, new LocalRecords(folder, logger, new YamlWriter(logger)), service, logger);
    }

    private void store(String name, String contents) throws Exception {
        Path file = folder.toPath().resolve(name).resolve(GARDEN + ".yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, contents);
    }

    @Test
    void findsGardensByFileAndByWorld() throws Exception {
        store("composter", "fuel: 1");
        UUID worldOnly = UUID.randomUUID();
        GardenArchive archive = archive(Map.of(GardenWorlds.worldName(worldOnly), WORLD, "island_x", WORLD));
        assertEquals(Set.of(GARDEN), archive.storedIds());
        assertEquals(Set.of(worldOnly), archive.worldIds());
    }

    @Test
    void theBackupHoldsEveryFileAndWorld() throws Exception {
        store("gardens", "xp: 5");
        store("pests", "kills: 2");
        File backup = archive(Map.of(GardenWorlds.worldName(GARDEN), WORLD)).backUp(Set.of(GARDEN));
        assertEquals("xp: 5", Files.readString(backup.toPath().resolve("gardens").resolve(GARDEN + ".yml")));
        assertEquals("kills: 2", Files.readString(backup.toPath().resolve("pests").resolve(GARDEN + ".yml")));
        assertArrayEquals(WORLD, Files.readAllBytes(backup.toPath().resolve("worlds")
                .resolve(GardenWorlds.worldName(GARDEN) + ".slime")));
        assertTrue(new File(folder, "gardens/" + GARDEN + ".yml").exists(), "originals stay");
    }

    @Test
    void aWorldThatCannotBeCopiedFailsTheBackup() {
        assertThrows(Exception.class, () -> archive(Map.of()).backUp(Set.of(GARDEN)));
    }

    @Test
    void aDeletedGardenIsKeptThenPruned() throws Exception {
        store("gardens", "xp: 5");
        GardenArchive archive = archive(Map.of(GardenWorlds.worldName(GARDEN), WORLD));
        File kept = archive.keep(GARDEN, "someone", "test");
        archive.removeRecords(GARDEN);
        assertFalse(new File(folder, "gardens/" + GARDEN + ".yml").exists());
        assertTrue(new File(kept, "gardens.yml").exists());
        assertArrayEquals(WORLD, Files.readAllBytes(new File(kept, "world.slime").toPath()));

        File old = new File(folder, "deleted/20200101-000000-" + GARDEN);
        File other = new File(folder, "deleted/notes");
        assertTrue(old.mkdirs() && other.mkdirs());
        archive.prune(0);
        assertTrue(old.exists());
        archive.prune(30);
        assertFalse(old.exists());
        assertTrue(kept.exists() && other.exists());
    }
}
