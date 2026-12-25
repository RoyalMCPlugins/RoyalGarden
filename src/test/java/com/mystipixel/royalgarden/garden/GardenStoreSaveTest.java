package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.storage.LocalRecords;
import com.mystipixel.royalskyblock.currency.Cost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A save that does not reach the disk must say so, so a paid change can be refunded.
class GardenStoreSaveTest {

    private static final Logger LOGGER = Logger.getLogger("test");

    @TempDir
    Path data;

    @BeforeEach
    void layout() {
        GardenLayout.configure(5, 96, 100);
    }

    @Test
    void saveReportsWhetherTheFileWasWritten() throws IOException {
        YamlWriter writer = new YamlWriter(LOGGER);
        GardenStore store = new GardenStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        GardenState state = store.get(UUID.randomUUID());
        assertTrue(store.save(state));

        Files.walk(data.resolve("gardens")).sorted((a, b) -> b.compareTo(a)).forEach(path -> path.toFile().delete());
        assertFalse(store.save(state));
        writer.close();
    }

    @Test
    void whatWasPaidForARebuildSurvivesARestartUntilItIsPaidBack() {
        UUID id = UUID.randomUUID();
        YamlWriter writer = new YamlWriter(LOGGER);
        GardenState state = new GardenStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER).get(id);
        GardenState.Owed payment = new GardenState.Owed(UUID.randomUUID(), new Cost("coins", 5000));
        state.setPaid(1, 2, payment);
        state.setLastApplied(1, 2, 99);
        state.debrisTypes().add("OAK_LEAVES");
        assertTrue(new GardenStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER).save(state));

        GardenStore restarted = new GardenStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        GardenState read = restarted.get(id);
        assertTrue(read.debrisTypes().contains("OAK_LEAVES"));
        assertEquals(List.of(), read.owed());
        assertEquals(List.of(payment), read.everythingOwed());
        assertTrue(read.owePaid(1, 2));
        assertFalse(read.owePaid(1, 2), "owed once");
        assertEquals(0, read.lastApplied(1, 2));
        restarted.save(read);

        assertEquals(List.of(payment),
                new GardenStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER).get(id).owed());
        writer.close();
    }

    @Test
    void autosavesAreSpreadOverTheInterval() {
        assertEquals(1, GardenUnloader.savesPerPass(3, 300_000));
        assertEquals(2, GardenUnloader.savesPerPass(200, 300_000));
        assertEquals(5, GardenUnloader.savesPerPass(5, 1_000), "a short interval still gets through them all");
    }

    @Test
    void lockUndoesAnUnlockAndKeepsItsDebris() {
        GardenState state = new GardenState(UUID.randomUUID());
        state.setOvergrowth(1, 2, 40);
        assertTrue(state.unlock(1, 2));
        assertTrue(state.isClearing(1, 2));

        assertTrue(state.lock(1, 2));                        // what GardenWorlds.unlock does when the save fails
        assertFalse(state.isUnlocked(1, 2));
        assertTrue(state.isOvergrown(1, 2));
        assertEquals(0, state.purchasedCount());
        assertTrue(state.unlock(1, 2));
        assertEquals(40, state.clearingTotal(1, 2));
    }

    @Test
    void plotsCanBeReadWhileTheyChange() throws InterruptedException {
        GardenState state = new GardenState(UUID.randomUUID());
        Thread reader = new Thread(() -> {
            for (int i = 0; i < 20_000; i++) {
                state.plots();
            }
        });
        reader.start();
        for (int i = 0; i < 2_000; i++) {
            state.unlock(1, 2);
            state.lock(1, 2);
        }
        reader.join();
        assertEquals(1, state.unlockedCount());
    }
}
