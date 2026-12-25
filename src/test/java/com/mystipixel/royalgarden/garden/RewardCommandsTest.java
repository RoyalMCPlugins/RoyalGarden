package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.hooks.EconGuardHook;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RewardCommandsTest {

    private final UUID id = UUID.randomUUID();
    private final EconGuardHook econGuard = mock(EconGuardHook.class);
    private final List<String> ran = new ArrayList<>();
    private final List<Runnable> later = new ArrayList<>();
    private double coins = 100.1;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp() {
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(id)).thenReturn(mock(OfflinePlayer.class));
        bukkit.when(() -> Bukkit.dispatchCommand(any(), anyString())).thenAnswer(call -> {
            ran.add(call.getArgument(1));
            coins += 0.2;
            return true;
        });
        when(econGuard.active()).thenReturn(true);
        RewardCommands.configure(player -> coins, econGuard, later::add);
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
        RewardCommands.configure(player -> Double.NaN, null, Runnable::run);
    }

    private void reward(String... commands) {
        RewardCommands.run(id, "Alex", RewardCommands.Kind.LEVEL, "level 5", List.of(commands));
    }

    @Test
    void reportsWhatTheCommandsPaid() {
        reward("/eco give Alex 0.2", " ");
        assertEquals(List.of("eco give Alex 0.2"), ran);
        verify(econGuard).report(id, "Alex", "level-reward", 0.2, coins, true, "level 5");
    }

    @Test
    void waitsForTheRunningCommandToEnd() {
        RewardCommands.duringCommand(() -> reward("eco give Alex 0.2"));
        assertEquals(List.of(), ran);
        later.forEach(Runnable::run);
        assertEquals(List.of("eco give Alex 0.2"), ran);
        verify(econGuard).report(any(UUID.class), any(), any(), anyDouble(), anyDouble(), anyBoolean(), any());
    }

    @Test
    void withoutEconGuardTheyJustRun() {
        when(econGuard.active()).thenReturn(false);
        RewardCommands.duringCommand(() -> reward("eco give Alex 0.2"));
        assertEquals(List.of("eco give Alex 0.2"), ran);
        assertEquals(List.of(), later);
    }

    @Test
    void anUnreadableBalanceNeverStopsAReward() {
        RewardCommands.configure(player -> {
            throw new IllegalStateException("economy database is down");
        }, econGuard, later::add);
        reward("a", "b");
        assertEquals(List.of("a", "b"), ran);
        verify(econGuard, never()).report(any(UUID.class), any(), any(), anyDouble(), anyDouble(), anyBoolean(), any());
    }
}
