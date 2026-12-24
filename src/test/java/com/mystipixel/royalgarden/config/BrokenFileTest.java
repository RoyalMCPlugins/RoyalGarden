package com.mystipixel.royalgarden.config;

import com.mystipixel.royalgarden.garden.YamlWriter;
import com.mystipixel.royalgarden.level.LevelConfig;
import com.mystipixel.royalgarden.milestone.MilestoneStore;
import com.mystipixel.royalgarden.upgrade.UpgradeConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrokenFileTest {

    private static final Logger LOGGER = Logger.getLogger("test");
    private static final String BROKEN = "costs: [one\n  - :";

    @TempDir
    Path data;

    @Test
    void aFeatureWhoseFileIsBrokenAtStartupStaysOffUntilItIsFixed() throws IOException {
        Path file = data.resolve("upgrades.yml");
        Files.writeString(file, BROKEN);
        UpgradeConfig upgrades = new UpgradeConfig(data.toFile(), LOGGER);
        assertFalse(upgrades.enabled());

        Files.writeString(file, "costs: ['5 coins']");
        upgrades.reload();
        assertTrue(upgrades.enabled());

        Files.writeString(file, BROKEN);
        upgrades.reload();
        assertTrue(upgrades.enabled(), "a later mistake keeps the last good copy");
        assertEquals(1, upgrades.costs("wheat").size());
    }

    @Test
    void aBadBarLengthStillDrawsABar() throws IOException {
        Files.writeString(data.resolve("levels.yml"), "progress-bar:\n  length: -5\n  filled: '#'\n  empty: '-'\n");
        assertEquals("#", new LevelConfig(data.toFile(), LOGGER).bar(1));
        Files.writeString(data.resolve("levels.yml"), "enabled: true\n");
        assertEquals(40 + 20, new LevelConfig(data.toFile(), LOGGER).bar(1).length());
    }

    @Test
    void theHighestTierPaidIsRememberedAndACorrectionForgetsIt() {
        UUID garden = UUID.randomUUID();
        YamlWriter writer = new YamlWriter(LOGGER);
        MilestoneStore store = new MilestoneStore(data.toFile(), LOGGER, writer);
        assertEquals(3, store.paidTier(garden, "wheat", 3), "nothing recorded: what the old total had reached");
        store.add(garden, "wheat", 500);
        store.setPaidTier(garden, "wheat", 4);
        store.unload(garden);
        writer.close();

        writer = new YamlWriter(LOGGER);
        store = new MilestoneStore(data.toFile(), LOGGER, writer);
        assertEquals(4, store.paidTier(garden, "wheat", 0));
        assertEquals(500, store.total(garden, "wheat"));
        store.set(garden, "wheat", 10);
        assertEquals(1, store.paidTier(garden, "wheat", 1));
        writer.close();
    }
}
