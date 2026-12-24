package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import com.mystipixel.royalskyblock.profile.ProfileMember;
import com.mystipixel.royalskyblock.island.IslandRole;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GardenOwnersTest {

    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID FIRST = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001");
    private static final UUID SECOND = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002");

    @TempDir
    File folder;

    private GardenOwners owners;
    private final Set<UUID> used = new HashSet<>();
    private final List<UUID> deleted = new ArrayList<>();

    // nobody online, always on the main thread, and a disabled plugin: every save is written at once
    @BeforeAll
    static void server() throws Exception {
        if (Bukkit.getServer() == null) {
            // setServer() wants a running Paper's build info
            java.lang.reflect.Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            field.set(null, Proxy.newProxyInstance(GardenOwnersTest.class.getClassLoader(),
                    new Class<?>[]{Server.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getLogger" -> Logger.getLogger("test");
                        case "isPrimaryThread" -> true;
                        case "getOnlinePlayers" -> List.of();
                        case "getName", "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "test";
                        default -> null;
                    }));
        }
    }

    private static Plugin plugin() {
        return (Plugin) Proxy.newProxyInstance(GardenOwnersTest.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> method.getReturnType() == boolean.class ? false : null);
    }

    private GardenOwners start() {
        GardenOwners started = new GardenOwners(plugin(), folder, Logger.getLogger("test"));
        assertTrue(started.load());
        started.setInUse(used::contains);
        started.onDelete((garden, why) -> {
            deleted.add(garden);
            return CompletableFuture.completedFuture(null);
        });
        started.activate();
        return started;
    }

    @BeforeEach
    void setUp() {
        owners = start();
    }

    @AfterEach
    void tearDown() {
        owners.deactivate();
    }

    private static Profile profile(UUID id, UUID owner, Gamemode mode, long created) {
        return new Profile(id, owner, "p" + created, mode, created);
    }

    @Test
    void oldestProfileThatIsNotIronmanGetsTheOldGarden() {
        Profile ironman = profile(FIRST, PLAYER, Gamemode.IRONMAN, 100);
        Profile later = profile(SECOND, PLAYER, Gamemode.SOLO, 200);
        Profile latest = profile(UUID.randomUUID(), PLAYER, Gamemode.SOLO, 300);
        assertEquals(SECOND, GardenOwners.pickProfile(PLAYER, List.of(latest, ironman, later)));
    }

    @Test
    void onlyIronmanProfilesFallBackToTheOldest() {
        Profile a = profile(FIRST, PLAYER, Gamemode.IRONMAN, 200);
        Profile b = profile(SECOND, PLAYER, Gamemode.IRONMAN, 100);
        assertEquals(SECOND, GardenOwners.pickProfile(PLAYER, List.of(a, b)));
        assertNull(GardenOwners.pickProfile(PLAYER, List.of()));
    }

    @Test
    void aCoopCountsFromWhenThePlayerJoinedIt() {
        Profile coop = profile(FIRST, UUID.randomUUID(), Gamemode.COOP, 100);
        coop.putMember(new ProfileMember(PLAYER, "p", IslandRole.MEMBER, 500));
        Profile own = profile(SECOND, PLAYER, Gamemode.SOLO, 300);
        assertEquals(SECOND, GardenOwners.pickProfile(PLAYER, List.of(coop, own)));
    }

    @Test
    void idsAreStableAndDifferPerPlayerAndProfile() {
        UUID garden = owners.gardenFor(PLAYER, FIRST);
        assertEquals(garden, owners.gardenFor(PLAYER, FIRST));
        assertNotEquals(garden, owners.gardenFor(PLAYER, SECOND));
        assertNotEquals(garden, owners.gardenFor(UUID.randomUUID(), FIRST), "coop members share the profile id");
    }

    @Test
    void theOldGardenKeepsItsIdAndSurvivesARestart() {
        assertFalse(owners.initialised());
        assertTrue(owners.initialise(List.of(PLAYER)));
        owners.open();
        assertTrue(owners.initialised());
        assertEquals(PLAYER, GardenOwners.forAdmin(PLAYER), "found before it is given to a profile");
        assertTrue(owners.assign(PLAYER, PLAYER, FIRST));
        owners.deactivate();

        owners = start();
        assertEquals(Set.of(), owners.pending());
        assertEquals(PLAYER, owners.gardenFor(PLAYER, FIRST));
        assertNotEquals(PLAYER, owners.gardenFor(PLAYER, SECOND));
        assertEquals(PLAYER, GardenOwners.playerOf(PLAYER));
        assertEquals(FIRST, GardenOwners.profileOf(PLAYER));
    }

    @Test
    void movingAGardenTradesPlacesAndNeverSharesAnId() {
        owners.initialise(List.of(PLAYER));
        owners.open();
        owners.assign(PLAYER, PLAYER, FIRST);
        assertTrue(owners.assign(PLAYER, PLAYER, SECOND));
        assertEquals(PLAYER, owners.gardenFor(PLAYER, SECOND));
        UUID fresh = owners.gardenFor(PLAYER, FIRST);
        assertNotEquals(PLAYER, fresh);

        UUID stranger = UUID.randomUUID();
        assertFalse(owners.assign(PLAYER, stranger, FIRST), "never to another player");
    }

    @Test
    void aPayoutMovesTheGardenAndCanRepeat() {
        owners.initialise(List.of(PLAYER));
        owners.open();
        owners.assign(PLAYER, PLAYER, FIRST);
        used.add(PLAYER);
        owners.paidOut(PLAYER, FIRST, SECOND);
        owners.paidOut(PLAYER, FIRST, SECOND);
        assertEquals(PLAYER, owners.gardenFor(PLAYER, SECOND));
        assertNotEquals(PLAYER, owners.gardenFor(PLAYER, FIRST), "rejoining the coop starts a new one");
    }

    @Test
    void deletingAProfileDeletesOnlyThatPlayersGarden() {
        owners.initialise(List.of(PLAYER));
        owners.open();
        owners.assign(PLAYER, PLAYER, FIRST);
        used.add(PLAYER);
        owners.delete(UUID.randomUUID(), FIRST, "test");
        assertEquals(List.of(), deleted);
        owners.setDeleteWithProfile(false);
        owners.delete(PLAYER, FIRST, "test");
        assertEquals(List.of(), deleted);
        owners.setDeleteWithProfile(true);
        owners.delete(PLAYER, FIRST, "test");
        assertEquals(List.of(PLAYER), deleted);
        assertNull(GardenOwners.forAdmin(PLAYER));
    }

    @Test
    void aDeleteThatFailsIsTriedAgainOnTheNextStart() {
        owners.open();
        owners.onDelete((garden, why) -> CompletableFuture.failedFuture(new java.io.IOException("disk full")));
        owners.initialise(List.of(PLAYER));
        owners.assign(PLAYER, PLAYER, FIRST);
        used.add(PLAYER);
        owners.delete(PLAYER, FIRST, "test");
        assertNotEquals(PLAYER, owners.gardenFor(PLAYER, FIRST), "nobody gets it back meanwhile");
        owners.deactivate();

        owners = start();
        assertEquals(List.of(), deleted);
        assertNotEquals(PLAYER, owners.gardenFor(PLAYER, FIRST));
        owners.open();
        owners.retryDeletes();
        assertEquals(List.of(PLAYER), deleted);
        owners.deactivate();

        deleted.clear();
        owners = start();
        owners.retryDeletes();
        assertEquals(List.of(), deleted, "done once");
    }

    @Test
    void anUnreadableIndexRefusesToLoad() throws Exception {
        Files.writeString(new File(folder, "profile-gardens.yml").toPath(), "gardens: [broken\n  - :");
        assertFalse(new GardenOwners(plugin(), folder, Logger.getLogger("test")).load());
    }
}
