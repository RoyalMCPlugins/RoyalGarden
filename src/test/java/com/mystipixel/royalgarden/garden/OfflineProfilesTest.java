package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.api.ProfileInfo;
import com.mystipixel.royalskyblock.profile.Profile;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** Admin commands about a player who is offline: the host reads their profiles, but keeps no list of them. */
class OfflineProfilesTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final ProfileInfo APPLE = new ProfileInfo(UUID.randomUUID(), "Apple", "solo", PLAYER, 100, true);
    private static final ProfileInfo IRON = new ProfileInfo(UUID.randomUUID(), "Iron One", "ironman", PLAYER, 200, false);

    private final List<CompletableFuture<List<ProfileInfo>>> reads = new ArrayList<>();
    private Server before;

    @TempDir
    File folder;

    @BeforeEach
    void start() throws Exception {
        before = Bukkit.getServer();
        server(mock(Server.class));                    // nobody is online
        GardenOwners owners = new GardenOwners(mock(Plugin.class), folder, Logger.getLogger("test"));
        owners.setHost(() -> new GardenOwners.HostProfiles() {
            @Override
            public List<Profile> peekProfiles(UUID player) {
                return null;
            }

            @Override
            public CompletableFuture<List<ProfileInfo>> readProfiles(UUID player) {
                reads.add(new CompletableFuture<>());
                return reads.getLast();
            }

            @Override
            public UUID activeProfile(UUID player) {
                return null;
            }
        });
        owners.activate();
    }

    @AfterEach
    void stop() throws Exception {
        server(before);
    }

    private static void server(Server server) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, server);
    }

    @Test
    void theirProfilesAreThereOnceRead() {
        assertTrue(GardenOwners.listing(PLAYER));
        assertNull(GardenOwners.find(PLAYER, "Apple"));
        assertEquals(1, reads.size(), "one read at a time");
        reads.getFirst().complete(List.of(APPLE, IRON));
        assertFalse(GardenOwners.listing(PLAYER));
        assertEquals(List.of("Apple", "Iron One"),
                GardenOwners.heldBy(PLAYER).stream().map(GardenOwners.Held::name).toList());
        assertEquals("ironman", GardenOwners.find(PLAYER, "iron_one").gamemode());
        assertEquals(1, reads.size());
    }

    @Test
    void aFailedReadIsTriedAgain() {
        assertTrue(GardenOwners.listing(PLAYER));
        reads.getFirst().completeExceptionally(new IllegalStateException("no database"));
        assertTrue(GardenOwners.listing(PLAYER));
        assertEquals(2, reads.size());
        reads.getLast().complete(List.of(APPLE));
        assertFalse(GardenOwners.listing(PLAYER));
    }
}
