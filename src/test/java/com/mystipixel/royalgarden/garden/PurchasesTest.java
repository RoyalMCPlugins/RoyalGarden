package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.hooks.EconGuardHook;
import com.mystipixel.royalskyblock.currency.Cost;
import com.mystipixel.royalskyblock.currency.CurrencyService;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PurchasesTest {

    private static final Cost COINS = new Cost("coins", 5000);

    private double purse = 8000;
    private boolean unreadable;
    private final CurrencyService currency = mock(CurrencyService.class);
    private final EconGuardHook econGuard = mock(EconGuardHook.class);
    private final Player player = mock(Player.class);
    private final Purchases purchases = new Purchases(currency, who -> {
        if (unreadable) {
            throw new IllegalStateException("economy database is down");
        }
        return purse;
    }, econGuard);

    @BeforeEach
    void setUp() {
        when(econGuard.active()).thenReturn(true);
        when(currency.isVault("coins")).thenReturn(true);
        when(currency.charge(any(), any())).thenAnswer(call -> {
            purse -= call.<Cost>getArgument(1).amount();
            return true;
        });
        doAnswer(call -> {
            purse += call.<Cost>getArgument(1).amount();
            return null;
        }).when(currency).refund(any(), any());
    }

    @Test
    void reportsCoinsSpentAndRefunded() {
        assertTrue(purchases.charge(player, COINS, Purchases.Kind.PLOT, "A1"));
        purchases.refund(player, COINS, Purchases.Kind.PLOT, "A1");
        verify(econGuard).report(player, "plot-unlock", 5000, 3000, false, "A1");
        verify(econGuard).report(player, "plot-unlock-refund", 5000, 8000, true, "A1");
    }

    @Test
    void reportsNothingTheEconomyRefused() {
        when(currency.charge(player, COINS)).thenReturn(false);
        doAnswer(call -> null).when(currency).refund(player, COINS);
        assertFalse(purchases.charge(player, COINS, Purchases.Kind.PRESET, "wheat"));
        purchases.refund(player, COINS, Purchases.Kind.PRESET, "wheat");
        verifyNoReports();
    }

    @Test
    void leavesOutFreePurchasesAndOtherCurrencies() {
        for (Cost cost : new Cost[]{new Cost("coins", 0), new Cost("gems", 5)}) {
            assertTrue(purchases.charge(player, cost, Purchases.Kind.PRESET, "wheat"));
            purchases.refund(player, cost, Purchases.Kind.PRESET, "wheat");
        }
        verifyNoReports();
    }

    @Test
    void anUnreadableBalanceNeverStopsAPurchaseOrRefund() {
        unreadable = true;
        assertTrue(purchases.charge(player, COINS, Purchases.Kind.PLOT, "A1"));
        purchases.refund(player, COINS, Purchases.Kind.PLOT, "A1");
        verify(currency).refund(player, COINS);
        verify(econGuard).report(player, "plot-unlock", 5000, Double.NaN, false, "A1");
        verify(econGuard).report(player, "plot-unlock-refund", 5000, Double.NaN, true, "A1");
    }

    @Test
    void chargesTheSameWithoutEconGuard() {
        when(econGuard.active()).thenReturn(false);
        assertTrue(purchases.charge(player, COINS, Purchases.Kind.PEST_TOOL, "trap"));
        purchases.refund(player, COINS, Purchases.Kind.PEST_TOOL, "trap");
        verify(currency).charge(player, COINS);
        verify(currency).refund(player, COINS);
        verifyNoReports();
    }

    private void verifyNoReports() {
        verify(econGuard, org.mockito.Mockito.atLeast(0)).active();
        verifyNoMoreInteractions(econGuard);
    }
}
