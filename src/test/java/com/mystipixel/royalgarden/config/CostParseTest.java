package com.mystipixel.royalgarden.config;

import com.mystipixel.royalskyblock.currency.Cost;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CostParseTest {

    private static Cost compact(String raw) {
        return GardenConfig.parseCost(raw, "test", null);
    }

    private static Cost fromYaml(String yaml) throws InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return GardenConfig.parseCost(config, "cost", null);
    }

    @Test
    void readsPlainAndGroupedNumbers() {
        assertEquals(new Cost("coins", 5000), compact("5000 coins"));
        assertEquals(new Cost("coins", 5000), compact("5,000 coins"));
        assertEquals(new Cost("gems", 5000), compact("5_000 gems"));
        assertEquals(new Cost("coins", 1.5), compact("1.5"));
        assertEquals(new Cost("coins", 1_000_000), compact("1e6 coins"));
        assertEquals(new Cost("coins", 2_500), compact("2.5k coins"));
        assertEquals(new Cost("gems", 1_200_000), compact("1.2M gems"));
        assertEquals(new Cost("coins", 4_100_000), compact("4.1m coins"));
    }

    @Test
    void blankAndZeroAreFree() {
        assertTrue(compact("").isFree());
        assertTrue(compact(null).isFree());
        assertTrue(compact("0 coins").isFree());
        assertFalse(GardenConfig.isUnavailable(compact("0 coins")));
    }

    @Test
    void anUnreadableCostCannotBeBoughtRatherThanBeingFree() {
        for (String typo : new String[]{"five thousand coins", "5kk coins", "k coins", "5x coins", "-5 coins", "coins 5000", "NaN coins"}) {
            Cost cost = compact(typo);
            assertTrue(GardenConfig.isUnavailable(cost), typo);
            assertFalse(cost.isFree(), typo);
        }
    }

    @Test
    void sectionFormAcceptsGroupedStringsAndRefusesTypos() throws InvalidConfigurationException {
        assertEquals(new Cost("coins", 5000), fromYaml("cost:\n  currency: coins\n  amount: \"5,000\"\n"));
        assertEquals(new Cost("gems", 250), fromYaml("cost:\n  currency: gems\n  amount: 250\n"));
        assertTrue(GardenConfig.isUnavailable(fromYaml("cost:\n  currency: coins\n  amount: lots\n")));
        assertTrue(GardenConfig.isUnavailable(fromYaml("cost:\n  currency: gems\n  amout: 50\n")));
        assertTrue(fromYaml("cost:\n  currency: coins\n  amount: 0\n").isFree());
    }

    @Test
    void aBareNumberIsCoins() throws InvalidConfigurationException {
        assertEquals(new Cost("coins", 750), fromYaml("cost: 750\n"));
        assertTrue(fromYaml("other: 1\n").isFree());
    }
}
