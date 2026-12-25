package com.mystipixel.royalgarden.config;

import com.mystipixel.royalgarden.storage.LocalRecords;
import com.mystipixel.royalgarden.garden.YamlWriter;
import com.mystipixel.royalgarden.level.LevelConfig;
import com.mystipixel.royalgarden.milestone.MilestoneConfig;
import com.mystipixel.royalgarden.milestone.MilestoneCrop;
import com.mystipixel.royalgarden.milestone.MilestoneService;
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
    void theHighestTierPaidIsRemembered() {
        UUID garden = UUID.randomUUID();
        YamlWriter writer = new YamlWriter(LOGGER);
        MilestoneStore store = new MilestoneStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        assertEquals(3, store.paidTier(garden, "wheat", 3), "nothing recorded: what the old total had reached");
        store.add(garden, "wheat", 500);
        store.setPaidTier(garden, "wheat", 4);
        store.unload(garden);
        writer.close();

        writer = new YamlWriter(LOGGER);
        store = new MilestoneStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        assertEquals(4, store.paidTier(garden, "wheat", 0));
        assertEquals(500, store.total(garden, "wheat"));
        writer.close();
    }

    @Test
    void aCorrectionNeverMakesPaidTiersPayAgainUnlessItTakesThemAway() throws IOException {
        Files.writeString(data.resolve("milestones.yml"),
                "crops:\n  nether wart:\n    blocks: [nether_wart]\n    tiers: {amounts: [100, 200, 300]}\n");
        MilestoneConfig config = new MilestoneConfig(data.toFile(), LOGGER);
        MilestoneCrop crop = config.crop("nether wart");
        YamlWriter writer = new YamlWriter(LOGGER);
        MilestoneStore store = new MilestoneStore(new LocalRecords(data.toFile(), LOGGER, writer), LOGGER);
        MilestoneService service = new MilestoneService(config, store, null);
        UUID garden = UUID.randomUUID();
        store.add(garden, crop.id(), 250);
        service.arrived(garden);
        assertEquals(2, store.paidTier(garden, crop.id(), 0));

        store.setPaidTier(garden, crop.id(), 3);              // paid under easier tiers
        service.correct(garden, crop, 240);
        assertEquals(3, store.paidTier(garden, crop.id(), 0));
        service.correct(garden, crop, 150);
        assertEquals(1, store.paidTier(garden, crop.id(), 0));
        writer.close();
    }
}
