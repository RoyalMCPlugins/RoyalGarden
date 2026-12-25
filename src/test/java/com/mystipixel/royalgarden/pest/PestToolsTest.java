package com.mystipixel.royalgarden.pest;

import com.mystipixel.royalgarden.storage.LocalRecords;
import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalgarden.garden.GardenLayout;
import com.mystipixel.royalgarden.garden.GardenState;
import com.mystipixel.royalgarden.garden.GardenStore;
import com.mystipixel.royalgarden.garden.GardenVisits.Access;
import com.mystipixel.royalgarden.garden.YamlWriter;
import com.mystipixel.royalgarden.milestone.MilestoneStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PestToolsTest {

    private static final Logger LOGGER = Logger.getLogger("test");

    @TempDir
    Path data;

    @BeforeEach
    void layout() {
        GardenLayout.configure(5, 96, 100);
    }

    @Test
    void spraysAndTrapsSurviveARestart() {
        UUID garden = UUID.randomUUID();
        long now = System.currentTimeMillis();
        YamlWriter writer = new YamlWriter(LOGGER);
        PestStore store = new PestStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        PestStore.Data pests = store.get(garden);
        pests.setSprayedUntil(3, now + 60_000);
        pests.setTraps(4, 2);
        assertTrue(store.saveNow(garden));

        PestStore.Data read = new PestStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER).get(garden);
        assertTrue(read.isSprayed(3, now));
        assertFalse(read.isSprayed(3, now + 60_001));
        assertFalse(read.isSprayed(4, now));
        assertEquals(2, read.traps(4));
        read.setTraps(4, 0);
        assertEquals(0, read.traps(4));
        writer.close();
    }

    // The superclass constructor reads the file before this class's fields exist, so what it filled was lost.
    @Test
    void pestsAreThereAtStartupAndAfterAReload() throws IOException {
        // an icon that does not exist: checking a real one needs a running server
        Files.writeString(data.resolve("pests.yml"),
                "pests:\n  fly: {command: a, icon: no_such}\n  rat: {command: b, icon: no_such}\n");
        PestConfig config = new PestConfig(data.toFile(), LOGGER);
        assertEquals(java.util.List.of("fly", "rat"), ids(config));
        config.reload();
        assertEquals(java.util.List.of("fly", "rat"), ids(config));
    }

    private static java.util.List<String> ids(PestConfig config) {
        return config.pests().stream().map(PestType::id).toList();
    }

    @Test
    void anOldPestsFileSellsNothing() throws IOException {
        Files.writeString(data.resolve("pests.yml"), "enabled: true\n");
        PestConfig config = new PestConfig(data.toFile(), LOGGER);
        assertFalse(config.toolEnabled("spray"));
        assertTrue(GardenConfig.isUnavailable(config.toolCost("spray")), "and a missing price is not free");
    }

    @Test
    void whoMayVisitIsKeptWithTheGarden() {
        UUID garden = UUID.randomUUID();
        YamlWriter writer = new YamlWriter(LOGGER);
        GardenStore store = new GardenStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        GardenState state = store.get(garden);
        assertNull(Access.parse(state.access()), "not chosen: the config decides");
        state.setAccess(Access.COOP.key());
        UUID friend = UUID.randomUUID();
        state.friends().put(friend, "Alex");
        state.setXp(1234);
        state.setLevelPaid(7);
        state.forceUnlock(0, 0);
        assertTrue(store.save(state));
        store = new GardenStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        assertEquals(new GardenStore.Summary(1, 1234, 7), store.summary(garden), "read without loading the Garden");
        assertNull(store.peek(garden));
        assertNull(store.summary(UUID.randomUUID()), "no Garden");
        assertEquals(java.util.Map.of(friend, "Alex"), store.get(garden).friends());
        assertEquals(Access.COOP, Access.parse(store.get(garden).access()));
        writer.close();
    }

    @Test
    void harvestsCanBeReadWithoutLoadingThem() {
        UUID garden = UUID.randomUUID();
        YamlWriter writer = new YamlWriter(LOGGER);
        MilestoneStore store = new MilestoneStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        assertEquals(0, store.peek(UUID.randomUUID()).size());
        store.add(garden, "wheat", 7);
        assertEquals(7L, store.peek(garden).get("wheat"));
        store.unload(garden);
        assertEquals(7L, store.peek(garden).get("wheat"));
        writer.close();
    }
}
