package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalgarden.storage.DatabaseRecords;
import com.mystipixel.royalgarden.storage.DatabaseRecords.Claim;
import com.mystipixel.royalgarden.storage.DatabaseTest;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import com.mystipixel.royalgarden.storage.GardenRow;
import com.mystipixel.royalgarden.storage.Wire;
import com.mystipixel.royalskyblock.api.ProfileDeleteEvent;
import com.mystipixel.royalskyblock.api.ProfileInfo;
import com.mystipixel.royalskyblock.api.ProfileSwitchEvent;
import com.mystipixel.royalskyblock.profile.Gamemode;
import com.mystipixel.royalskyblock.profile.Profile;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Players and their Gardens with the Gardens in a database, next to a second server that is only its records. */
@EnabledIfEnvironmentVariable(named = "RSB_TEST_MYSQL_PORT", matches = "[0-9]+")
class SharedOwnersTest extends DatabaseTest {

    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID FIRST = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001");
    private static final UUID SECOND = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002");
    private static final UUID THIRD = UUID.fromString("cccccccc-0000-4000-8000-000000000003");
    private static final UUID GARDEN = GardenOwners.derive(PLAYER, FIRST);

    private final Map<UUID, Player> online = new HashMap<>();
    private final Map<UUID, UUID> active = new HashMap<>();
    private final Set<UUID> guests = new HashSet<>();
    private final List<Profile> profiles = new ArrayList<>(List.of(
            new Profile(FIRST, PLAYER, "Apple", Gamemode.IRONMAN, 100),
            new Profile(SECOND, PLAYER, "Banana", Gamemode.SOLO, 200)));
    private final Set<UUID> worlds = new HashSet<>();
    private final Set<UUID> opening = new HashSet<>();
    private final List<Player> kept = new ArrayList<>();
    private final List<UUID> arrivals = new ArrayList<>();
    private final List<UUID> departures = new ArrayList<>();
    private final List<String> elsewhere = new ArrayList<>();
    private final List<UUID> deleted = new ArrayList<>();
    private Server before;
    private Wire wire;
    private DatabaseRecords here;
    private DatabaseRecords there;
    private GardenOwners owners;
    private GardenHolds holds;

    @BeforeEach
    void start() throws Exception {
        before = Bukkit.getServer();
        // a proxy each time, with a disabled plugin: what is for the main thread waits for tick()
        server((Server) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLogger" -> Logger.getLogger("test");
                    case "isPrimaryThread" -> true;
                    case "getOnlinePlayers" -> List.copyOf(online.values());
                    case "getPlayer" -> args[0] instanceof UUID id ? online.get(id) : null;
                    case "getName", "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "test";
                    default -> null;
                }));
        wire = closing(new Wire(port()));
        here = server("here", wire.port());
        there = server("there");
        owners = new GardenOwners((Plugin) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Plugin.class}, (proxy, method, args) -> method.getReturnType() == boolean.class ? false
                : null), dir("here"), logger);
        holds = new GardenHolds((Plugin) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Plugin.class}, (proxy, method, args) -> method.getReturnType() == boolean.class ? false
                : null), here, new GardenHolds.Here() {
                    @Override
                    public boolean needs(UUID garden) {
                        return hasOwner(garden) || hasWorld(garden) || isOpening(garden);
                    }

                    @Override
                    public boolean hasOwner(UUID garden) {
                        return GardenOwners.onlineOwner(garden) != null;
                    }

                    @Override
                    public boolean hasPlayers(UUID garden) {
                        return guests.contains(garden);
                    }

                    @Override
                    public boolean hasWorld(UUID garden) {
                        return worlds.contains(garden);
                    }

                    @Override
                    public boolean isOpening(UUID garden) {
                        return opening.contains(garden);
                    }

                    @Override
                    public void closeWorld(UUID garden, boolean save) {
                        worlds.remove(garden);
                    }

                    @Override
                    public void drop(UUID garden) {
                    }

                    @Override
                    public void lost(UUID garden) {
                        owners.lost(garden);
                    }

                    @Override
                    public void changed(List<GardenRow> rows) {
                        owners.changed(rows);
                    }
                });
        owners.share(holds);
        owners.setHost(() -> new GardenOwners.HostProfiles() {
            @Override
            public List<Profile> peekProfiles(UUID player) {
                return List.copyOf(profiles);
            }

            @Override
            public CompletableFuture<List<ProfileInfo>> readProfiles(UUID player) {
                return CompletableFuture.completedFuture(List.of());
            }

            @Override
            public UUID activeProfile(UUID player) {
                return active.get(player);
            }
        });
        owners.setInUse(garden -> here.exists(Kind.GARDEN, garden));
        owners.setOnElsewhere((player, server) -> elsewhere.add(server));
        owners.setOnKept(kept::add);
        owners.onArrive((player, garden) -> {
            assertTrue(here.ready(garden), "arrived on a Garden that is not here");
            arrivals.add(garden);
        });
        owners.onDepart((player, garden) -> departures.add(garden));
        owners.onDelete((garden, why) -> {
            deleted.add(garden);
            try {
                here.remove(Kind.GARDEN, garden);
            } catch (java.io.IOException failed) {
                return CompletableFuture.failedFuture(failed);
            }
            return CompletableFuture.completedFuture(null);
        });
        owners.activate();
        owners.open();
    }

    @AfterEach
    void stop() throws Exception {
        owners.deactivate();
        server(before);
    }

    private static void server(Server server) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, server);
    }

    private void until(String what, BooleanSupplier done) throws Exception {
        await(what, () -> {
            holds.tick();
            owners.tick();
            return done.getAsBoolean();
        });
    }

    private Player join(UUID profile) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(PLAYER);
        when(player.getName()).thenReturn("Alex");
        when(player.isOnline()).thenAnswer(call -> online.get(PLAYER) == player);
        online.put(PLAYER, player);
        active.put(PLAYER, profile);
        owners.onSwitch(new ProfileSwitchEvent(player, null, profile));
        return player;
    }

    private void quit() {
        Player player = online.get(PLAYER);
        PlayerQuitEvent event = mock(PlayerQuitEvent.class);
        when(event.getPlayer()).thenReturn(player);
        owners.onQuit(event);
        online.remove(PLAYER);
        active.remove(PLAYER);
    }

    private void switchTo(UUID profile) {
        UUID from = active.put(PLAYER, profile);
        owners.onSwitch(new ProfileSwitchEvent(online.get(PLAYER), from, profile));
    }

    private boolean thereGets(UUID garden) {
        try {
            return get(there.claim(garden, null, null)) instanceof Claim.Ours;
        } catch (Exception failed) {
            throw new AssertionError(failed);
        }
    }

    private GardenRow row(UUID garden) {
        try {
            return get(there.player(PLAYER)).rows().stream().filter(row -> row.garden().equals(garden)).findFirst()
                    .orElse(null);
        } catch (Exception failed) {
            throw new AssertionError(failed);
        }
    }

    // one from before Gardens belonged to profiles
    private void addOldGarden() throws Exception {
        try (var c = java.sql.DriverManager.getConnection("jdbc:mysql://127.0.0.1:" + port() + "/" + database
                + "?useSSL=false&allowPublicKeyRetrieval=true", System.getenv("RSB_TEST_MYSQL_USER"),
                System.getenv("RSB_TEST_MYSQL_PASSWORD")); var s = c.createStatement()) {
            s.executeUpdate("INSERT INTO royalgarden_gardens (garden, player, updated_at) VALUES ('" + PLAYER + "', '"
                    + PLAYER + "', 1)");
        }
    }

    @Test
    void aPlayerArrivesAndTheirGardenIsFreeAfterTheyLeave() throws Exception {
        join(FIRST);
        assertNull(GardenOwners.of(PLAYER), "not before the database said so");
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertEquals(List.of(GARDEN), arrivals);
        worlds.add(GARDEN);
        assertFalse(thereGets(GARDEN));
        quit();
        assertEquals(List.of(GARDEN), departures);
        // asked for by the other server, so the world is closed without waiting for the usual time
        until("the other server gets it", () -> thereGets(GARDEN));
        assertFalse(worlds.contains(GARDEN));
        assertEquals(GARDEN, GardenOwners.forAdmin(PLAYER));
    }

    @Test
    void aPlayerWaitsForTheServerTheyCameFrom() throws Exception {
        assertInstanceOf(Claim.Ours.class, get(there.claim(GARDEN, PLAYER, FIRST)));
        there.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        join(FIRST);
        until("told", () -> !elsewhere.isEmpty());
        assertEquals(List.of("there"), elsewhere);
        assertNull(GardenOwners.of(PLAYER));
        there.writeNow(Kind.GARDEN, GARDEN, "xp: 2");
        there.release(GARDEN);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertEquals("xp: 2", here.load(Kind.GARDEN, GARDEN));
        assertEquals(1, elsewhere.size());
    }

    @Test
    void switchingProfilesSwitchesGardens() throws Exception {
        join(FIRST);
        until("arrived", () -> arrivals.contains(GARDEN));
        switchTo(SECOND);
        UUID second = GardenOwners.derive(PLAYER, SECOND);
        until("arrived", () -> second.equals(GardenOwners.of(PLAYER)));
        until("the first is free", () -> thereGets(GARDEN));
        // back and forth faster than the database answers: only the last one counts
        switchTo(FIRST);
        switchTo(SECOND);
        until("arrived again", () -> second.equals(GardenOwners.of(PLAYER)));
        assertEquals(List.of(GARDEN, second, second), arrivals);
    }

    @Test
    void theOldGardenGoesToTheOldestProfileThatIsNotIronman() throws Exception {
        there.close();
        addOldGarden();
        join(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertEquals(PLAYER, owners.gardenFor(PLAYER, SECOND));
        switchTo(SECOND);
        until("on the old one", () -> PLAYER.equals(GardenOwners.of(PLAYER)));
    }

    @Test
    void aDatabaseThatIsAwayOnlyDelaysTheArrival() throws Exception {
        wire.cut();
        join(FIRST);
        for (int i = 0; i < 40; i++) {
            holds.tick();
            owners.tick();
            Thread.sleep(10);
        }
        assertNull(GardenOwners.of(PLAYER));
        wire.mend();
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
    }

    @Test
    void aGardenTakenOverDuringAnOutageComesBackToItsPlayer() throws Exception {
        join(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        here.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        until("sent", () -> "xp: 1".equals(there.known(GARDEN) ? there.peek(Kind.GARDEN, GARDEN) : null));
        wire.cut();
        await("taken over", () -> thereGets(GARDEN));
        there.writeNow(Kind.GARDEN, GARDEN, "xp: 5");
        wire.mend();
        until("noticed", () -> departures.contains(GARDEN));
        assertNull(GardenOwners.of(PLAYER));
        there.release(GARDEN);
        until("back", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertEquals("xp: 5", here.load(Kind.GARDEN, GARDEN));
    }

    @Test
    void aProfileDeletedElsewhereTakesItsGardenWithIt() throws Exception {
        assertInstanceOf(Claim.Ours.class, get(there.claim(GARDEN, PLAYER, FIRST)));
        there.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        // the delete is noted here while the other server still has it
        owners.onProfileDelete(new ProfileDeleteEvent(FIRST, PLAYER, Set.of()));
        until("noted", () -> row(GARDEN).deleting() != null);
        assertEquals(List.of(), deleted);
        there.release(GARDEN);
        owners.retryDeletes();
        until("deleted", () -> {
            owners.retryDeletes();
            return row(GARDEN).gone();
        });
        assertEquals(List.of(GARDEN), deleted);
        join(FIRST);
        until("starts again", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertNull(here.load(Kind.GARDEN, GARDEN));
    }

    @Test
    void aPaidOutMembersGardenFollowsOnceItCan() throws Exception {
        assertInstanceOf(Claim.Ours.class, get(there.claim(GARDEN, PLAYER, FIRST)));
        there.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        until("known here", () -> GardenOwners.allOf(PLAYER).contains(GARDEN));
        owners.paidOut(PLAYER, FIRST, SECOND);
        until("written down", () -> {
            try {
                return !get(there.player(PLAYER)).tasks().isEmpty();
            } catch (Exception failed) {
                throw new AssertionError(failed);
            }
        });
        assertEquals(FIRST, row(GARDEN).profile());
        there.release(GARDEN);
        join(SECOND);
        until("arrived on it", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertEquals(SECOND, row(GARDEN).profile());
        assertEquals("xp: 1", here.load(Kind.GARDEN, GARDEN));
        assertTrue(get(there.player(PLAYER)).tasks().isEmpty());
    }

    @Test
    void aPayoutWhileThePlayerIsHereMovesItUnderThem() throws Exception {
        join(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        here.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        owners.paidOut(PLAYER, FIRST, SECOND);
        switchTo(SECOND);
        until("on the same Garden", () -> GARDEN.equals(GardenOwners.of(PLAYER))
                && SECOND.equals(row(GARDEN).profile()));
        assertEquals("xp: 1", here.load(Kind.GARDEN, GARDEN));
    }

    @Test
    void staffMoveGardensOnlyWhenBothAreHere() throws Exception {
        join(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        UUID second = GardenOwners.derive(PLAYER, SECOND);
        assertInstanceOf(Claim.Ours.class, get(there.claim(second, PLAYER, SECOND)));
        until("known here", () -> GardenOwners.allOf(PLAYER).contains(second));
        CompletableFuture<Boolean> refused = owners.move(GARDEN, PLAYER, SECOND);
        until("answered", refused::isDone);
        assertEquals("there", GardenHolds.ElsewhereException.in(refused.exceptionNow()));
        assertEquals(FIRST, row(GARDEN).profile());
        there.release(second);
        until("free", () -> {
            CompletableFuture<Boolean> moved = owners.move(GARDEN, PLAYER, SECOND);
            for (int i = 0; i < 2000 && !moved.isDone(); i++) {
                holds.tick();
                try {
                    Thread.sleep(2);
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            }
            return moved.state() == java.util.concurrent.Future.State.SUCCESS && moved.join();
        });
        assertEquals(SECOND, row(GARDEN).profile());
        assertEquals(FIRST, row(second).profile());
        until("on the other one now", () -> second.equals(GardenOwners.of(PLAYER)));
        assertNotEquals(GARDEN, GardenOwners.of(PLAYER));
    }

    @Test
    void aPayoutRightAfterTheSwitchStillMovesTheGarden() throws Exception {
        join(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        here.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        switchTo(SECOND);
        owners.paidOut(PLAYER, FIRST, SECOND);
        until("on the same Garden", () -> GARDEN.equals(GardenOwners.of(PLAYER))
                && SECOND.equals(row(GARDEN).profile()));
        assertTrue(get(there.player(PLAYER)).tasks().isEmpty());
        assertEquals(List.of(), kept);
    }

    @Test
    void aPlayerIsToldWhenTheirCoopGardenIsKept() throws Exception {
        join(SECOND);
        UUID second = GardenOwners.derive(PLAYER, SECOND);
        until("arrived", () -> second.equals(GardenOwners.of(PLAYER)));
        here.writeNow(Kind.GARDEN, second, "xp: 2");
        switchTo(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        here.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        owners.paidOut(PLAYER, FIRST, SECOND);
        switchTo(SECOND);
        until("told", () -> !kept.isEmpty() && second.equals(GardenOwners.of(PLAYER)));
        assertEquals(1, kept.size());
        assertEquals(FIRST, row(GARDEN).profile());
        assertTrue(get(there.player(PLAYER)).tasks().isEmpty());
    }

    @Test
    void anOldGardenGoesToAnotherProfileIfItsOwnHasOne() throws Exception {
        UUID second = GardenOwners.derive(PLAYER, SECOND);
        assertInstanceOf(Claim.Ours.class, get(there.claim(second, PLAYER, SECOND)));
        there.release(second);
        addOldGarden();
        // the only other profile is Ironman, so the old one waits, and everything else goes on
        join(SECOND);
        until("arrived", () -> second.equals(GardenOwners.of(PLAYER)));
        switchTo(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertNull(row(PLAYER).profile());
        profiles.add(new Profile(THIRD, PLAYER, "Cherry", Gamemode.SOLO, 300));
        switchTo(THIRD);
        until("on the old one", () -> PLAYER.equals(GardenOwners.of(PLAYER)));
        assertEquals(THIRD, row(PLAYER).profile());
    }

    @Test
    void whileArrivingTheGardenBeforeIsNotTheirs() throws Exception {
        join(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        UUID second = GardenOwners.derive(PLAYER, SECOND);
        assertInstanceOf(Claim.Ours.class, get(there.claim(second, PLAYER, SECOND)));
        switchTo(SECOND);
        until("waiting", () -> !elsewhere.isEmpty());
        assertNull(GardenOwners.of(PLAYER));
        assertEquals(second, GardenOwners.forAdmin(PLAYER));
        assertFalse(GardenOwners.isInUse(GARDEN));
    }

    @Test
    void aGardenLostWhileItsWorldOpensIsNotForgottenEarly() throws Exception {
        join(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        opening.add(GARDEN);
        wire.cut();
        await("taken over", () -> thereGets(GARDEN));
        wire.mend();
        until("noticed", () -> departures.contains(GARDEN));
        for (int i = 0; i < 20; i++) {
            holds.tick();
            Thread.sleep(5);
        }
        assertTrue(here.lost().contains(GARDEN), "it can't be claimed again under a world that is still opening");
        there.release(GARDEN);
        opening.remove(GARDEN);
        until("back", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertTrue(here.ready(GARDEN));
    }

    @Test
    void aGardenAskedForTooEarlyOpensOnArrivalOnce() throws Exception {
        List<UUID> visits = new ArrayList<>();
        owners.setOnAwaited(player -> visits.add(player.getUniqueId()));
        thereGets(GARDEN);
        Player player = join(FIRST);
        owners.openOnArrival(player);
        until("told", () -> !elsewhere.isEmpty());
        assertTrue(visits.isEmpty());
        there.release(GARDEN);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        assertEquals(List.of(PLAYER), visits);
        switchTo(SECOND);
        until("on the other one", () -> !GARDEN.equals(GardenOwners.of(PLAYER)) && GardenOwners.of(PLAYER) != null);
        assertEquals(1, visits.size());
    }

    @Test
    void aPlayerWhoChangesServerLeavesNoOpenWorldBehind() throws Exception {
        Player player = join(FIRST);
        until("arrived", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        worlds.add(GARDEN);
        guests.add(GARDEN);
        owners.leavingFor(player);
        quit();
        holds.tick();
        assertTrue(worlds.contains(GARDEN), "someone else is still in it");
        guests.clear();
        player = join(FIRST);
        until("back", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        quit();
        holds.tick();
        assertTrue(worlds.contains(GARDEN), "they only left the game");
        player = join(FIRST);
        until("back", () -> GARDEN.equals(GardenOwners.of(PLAYER)));
        owners.leavingFor(player);
        quit();
        holds.tick();
        assertFalse(worlds.contains(GARDEN));
        await("free", () -> thereGets(GARDEN));
    }
}
