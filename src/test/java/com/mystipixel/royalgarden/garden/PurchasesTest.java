package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.config.GardenConfig;
import com.mystipixel.royalgarden.config.Messages;
import com.mystipixel.royalgarden.hooks.ContestsHook;
import com.mystipixel.royalgarden.hooks.ContestsHook.Medal;
import com.mystipixel.royalgarden.hooks.EconGuardHook;
import com.mystipixel.royalskyblock.currency.Cost;
import com.mystipixel.royalskyblock.currency.CurrencyService;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PurchasesTest {

    private static final Cost COINS = new Cost("coins", 5000);

    private double purse = 8000;
    private boolean unreadable;
    private final CurrencyService currency = mock(CurrencyService.class);
    private final EconGuardHook econGuard = mock(EconGuardHook.class);
    private final ContestsHook contests = mock(ContestsHook.class);
    private final Player player = mock(Player.class);
    private final Purchases purchases = new Purchases(currency, who -> {
        if (unreadable) {
            throw new IllegalStateException("economy database is down");
        }
        return purse;
    }, econGuard, contests, mock(Messages.class), Logger.getLogger("test"));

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

    private static final Cost MEDALS = new Cost("gold_medals", 3);
    private final UUID id = UUID.randomUUID();
    private final List<Purchases.Payment> answers = new ArrayList<>();

    private CompletableFuture<Boolean> payMedals() {
        CompletableFuture<Boolean> taken = new CompletableFuture<>();
        when(player.getUniqueId()).thenReturn(id);
        when(contests.hasMedals()).thenReturn(true);
        when(contests.take(id, Medal.GOLD, 3)).thenReturn(taken);
        purchases.pay(player, MEDALS, Purchases.Kind.CROP_UPGRADE, "wheat", answers::add);
        return taken;
    }

    @Test
    void medalsAreBoughtOnlyOnceTheyAreTaken() {
        CompletableFuture<Boolean> taken = payMedals();
        assertEquals(List.of(), answers);
        purchases.pay(player, MEDALS, Purchases.Kind.CROP_UPGRADE, "wheat", answers::add);     // a double click
        taken.complete(true);
        assertEquals(List.of(Purchases.Payment.PAID), answers);
        verify(contests, times(1)).take(id, Medal.GOLD, 3);
        verify(currency, never()).charge(any(), any());
        verifyNoReports();

        int[] back = {0};
        when(contests.give(id, Medal.GOLD, 3)).thenReturn(CompletableFuture.completedFuture(false),
                CompletableFuture.completedFuture(true));
        purchases.refund(player, MEDALS, Purchases.Kind.CROP_UPGRADE, "wheat", () -> back[0]++);
        assertEquals(0, back[0], "not back: the player must not be told so");
        purchases.refund(player, MEDALS, Purchases.Kind.CROP_UPGRADE, "wheat", () -> back[0]++);
        assertEquals(1, back[0]);
    }

    @Test
    void refusedMedalsSayWhyAndCanBeTriedAgain() {
        when(contests.count(id, Medal.GOLD)).thenReturn(2);
        payMedals().complete(false);
        when(contests.count(id, Medal.GOLD)).thenReturn(3);
        payMedals().complete(false);
        payMedals().completeExceptionally(new IllegalStateException("database is down"));
        assertEquals(List.of(Purchases.Payment.SHORT, Purchases.Payment.FAILED, Purchases.Payment.FAILED), answers);
    }

    @Test
    void medalsNeedRoyalContestsAndWholeAmounts() {
        assertFalse(purchases.isForSale(MEDALS));
        when(contests.hasMedals()).thenReturn(true);
        assertTrue(purchases.isForSale(MEDALS));
        assertFalse(purchases.isForSale(new Cost("gold_medals", 1.5)));
        assertFalse(purchases.isForSale(GardenConfig.UNAVAILABLE));
        assertTrue(purchases.isForSale(COINS));
    }

    @Test
    void aHostCurrencyNamedLikeAMedalIsTheHosts() {
        when(currency.isDefined("gold_medals")).thenReturn(true);
        when(currency.canAfford(player, MEDALS)).thenReturn(true);
        purchases.pay(player, MEDALS, Purchases.Kind.CROP_UPGRADE, "wheat", answers::add);
        assertEquals(List.of(Purchases.Payment.PAID), answers);
        verify(currency).charge(player, MEDALS);
        verify(contests, never()).take(any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }
}
