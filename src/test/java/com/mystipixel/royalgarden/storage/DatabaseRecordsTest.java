package com.mystipixel.royalgarden.storage;

import com.mystipixel.royalgarden.storage.DatabaseRecords.Claim;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "RSB_TEST_MYSQL_PORT", matches = "[0-9]+")
class DatabaseRecordsTest extends DatabaseTest {

    private static final UUID GARDEN = UUID.fromString("99999999-0000-4000-8000-000000000001");
    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID FIRST = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001");
    private static final UUID SECOND = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002");

    private static final class Heard implements DatabaseRecords.Listener {
        final Set<UUID> lost = ConcurrentHashMap.newKeySet();
        final Set<UUID> wanted = ConcurrentHashMap.newKeySet();
        final List<GardenRow> rows = java.util.Collections.synchronizedList(new ArrayList<>());

        @Override
        public void lost(UUID garden) {
            lost.add(garden);
        }

        @Override
        public void wanted(List<UUID> gardens) {
            wanted.addAll(gardens);
        }

        @Override
        public void changed(List<GardenRow> changed) {
            rows.addAll(changed);
        }
    }

    private static Heard listen(DatabaseRecords records) {
        Heard heard = new Heard();
        records.setListener(heard);
        return heard;
    }

    private static void claimed(DatabaseRecords records, UUID garden) throws Exception {
        assertInstanceOf(Claim.Ours.class, get(records.claim(garden, null, null)));
    }

    private String stored(Kind kind) throws Exception {
        return sql(c -> {
            var text = GardenDatabase.records(c, GARDEN).get(kind);
            return text == null ? null : text.text();
        });
    }

    private File[] unsent(String server, Kind kind) {
        File[] files = new File(dir(server), "unsent/" + kind.folder()).listFiles(File::isFile);
        return files == null ? new File[0] : files;
    }

    @Test
    void whatOneServerSavedTheNextOneReads() throws Exception {
        DatabaseRecords a = server("a");
        DatabaseRecords b = server("b");
        assertInstanceOf(Claim.Ours.class, get(a.claim(GARDEN, PLAYER, FIRST)));
        assertNull(a.load(Kind.GARDEN, GARDEN));
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        a.write(Kind.PESTS, GARDEN, "kills: 2 # \u00e9\ud83c\udf3e", () -> {
            throw new AssertionError();
        });
        assertEquals("xp: 1", a.load(Kind.GARDEN, GARDEN));
        a.release(GARDEN);
        assertFalse(a.ready(GARDEN));
        await("a let go of it", () -> {
            try {
                return get(b.claim(GARDEN, null, null)) instanceof Claim.Ours;
            } catch (Exception failed) {
                throw new AssertionError(failed);
            }
        });
        assertEquals("xp: 1", b.load(Kind.GARDEN, GARDEN));
        assertEquals("kills: 2 # \u00e9\ud83c\udf3e", b.load(Kind.PESTS, GARDEN));
        assertEquals(0, unsent("a", Kind.GARDEN).length);
        assertThrows(IOException.class, () -> a.writeNow(Kind.GARDEN, GARDEN, "xp: 9"));
        assertFalse(a.mayPay(GARDEN));
        assertTrue(b.mayPay(GARDEN));
    }

    @Test
    void aGardenInUseIsAskedForAndHandedOver() throws Exception {
        DatabaseRecords a = server("a");
        DatabaseRecords b = server("b");
        Heard heard = listen(a);
        claimed(a, GARDEN);
        assertEquals(new Claim.Elsewhere("a"), get(b.claim(GARDEN, null, null)));
        await("a hears of it", () -> heard.wanted.contains(GARDEN));
        a.writeNow(Kind.VISITORS, GARDEN, "last: true");
        a.release(GARDEN);
        await("b gets it", () -> {
            try {
                return get(b.claim(GARDEN, null, null)) instanceof Claim.Ours;
            } catch (Exception failed) {
                throw new AssertionError(failed);
            }
        });
        assertEquals("last: true", b.load(Kind.VISITORS, GARDEN));
        assertTrue(heard.lost.isEmpty());
    }

    @Test
    void onlyOneOfManyGetsIt() throws Exception {
        List<DatabaseRecords> servers = List.of(server("a"), server("b"), server("c"), server("d"));
        for (int round = 0; round < 25; round++) {
            UUID garden = new UUID(7, round);
            List<CompletableFuture<Claim>> claims = servers.stream().map(s -> s.claim(garden, PLAYER,
                    new UUID(8, garden.getLeastSignificantBits()))).toList();
            int ours = 0;
            for (CompletableFuture<Claim> claim : claims) {
                if (get(claim) instanceof Claim.Ours) {
                    ours++;
                }
            }
            assertEquals(1, ours, "round " + round);
        }
    }

    @Test
    void aCrashedServersGardenIsFreeAfterAWhileAndItsRestartGetsItAtOnce() throws Exception {
        DatabaseRecords a = server("a");
        DatabaseRecords b = server("b");
        claimed(a, GARDEN);
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        await("sent", () -> unsent("a", Kind.GARDEN).length == 0);
        a.kill();
        assertInstanceOf(Claim.Elsewhere.class, get(b.claim(GARDEN, null, null)));
        DatabaseRecords again = server("a");
        claimed(again, GARDEN);                        // the same folder: its old self can't be running
        assertEquals("xp: 1", again.load(Kind.GARDEN, GARDEN));
        again.kill();
        await("nobody renewed it", () -> {
            try {
                return get(b.claim(GARDEN, null, null)) instanceof Claim.Ours;
            } catch (Exception failed) {
                throw new AssertionError(failed);
            }
        });
        assertEquals("xp: 1", b.load(Kind.GARDEN, GARDEN));
    }

    @Test
    void anOutageIsRiddenOut() throws Exception {
        Wire wire = closing(new Wire(port()));
        DatabaseRecords a = server("a", wire.port());
        claimed(a, GARDEN);
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        await("sent", () -> unsent("a", Kind.GARDEN).length == 0);
        wire.cut();
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 2");      // nobody knows of the outage yet: it counts, and is in a file
        assertEquals(1, unsent("a", Kind.GARDEN).length);
        await("purchases stop", () -> !a.mayPay(GARDEN));
        assertThrows(IOException.class, () -> a.writeNow(Kind.GARDEN, GARDEN, "xp: 3"));
        assertEquals("xp: 2", a.load(Kind.GARDEN, GARDEN));
        a.write(Kind.PESTS, GARDEN, "kills: 5", null);  // progress goes on
        wire.mend();
        await("purchases go on", () -> a.mayPay(GARDEN));
        await("all sent", () -> unsent("a", Kind.GARDEN).length == 0 && unsent("a", Kind.PESTS).length == 0);
        assertEquals("xp: 2", stored(Kind.GARDEN));
        assertEquals("kills: 5", stored(Kind.PESTS));
    }

    @Test
    void sentAnswersOnlyOnceTheDatabaseHasIt() throws Exception {
        Wire wire = closing(new Wire(port()));
        DatabaseRecords a = server("a", wire.port());
        claimed(a, GARDEN);
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        get(a.sent(GARDEN));
        assertEquals("xp: 1", stored(Kind.GARDEN));
        wire.cut();
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 2");
        var sent = a.sent(GARDEN);
        await("purchases stop although little time has passed", () -> !a.mayPay(GARDEN));
        assertFalse(sent.isDone());
        wire.mend();
        get(sent);
        assertEquals("xp: 2", stored(Kind.GARDEN));
        a.release(GARDEN);
        assertThrows(Exception.class, () -> get(a.sent(GARDEN)));
    }

    @Test
    void whatWasNotSentWhenTheServerDiedIsSentOnTheNextStart() throws Exception {
        Wire wire = closing(new Wire(port()));
        DatabaseRecords a = server("a", wire.port());
        claimed(a, GARDEN);
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        await("sent", () -> unsent("a", Kind.GARDEN).length == 0);
        wire.cut();
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 2");
        a.kill();
        assertEquals("xp: 1", stored(Kind.GARDEN));
        DatabaseRecords again = server("a");
        assertEquals("xp: 2", stored(Kind.GARDEN));
        assertEquals(0, unsent("a", Kind.GARDEN).length);
        claimed(again, GARDEN);
        assertEquals("xp: 2", again.load(Kind.GARDEN, GARDEN));
    }

    @Test
    void anOldUnsentChangeNeverReplacesWhatAnotherServerDid() throws Exception {
        Wire wire = closing(new Wire(port()));
        DatabaseRecords a = server("a", wire.port());
        claimed(a, GARDEN);
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        await("sent", () -> unsent("a", Kind.GARDEN).length == 0);
        wire.cut();
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 2");
        a.kill();
        DatabaseRecords b = server("b");
        await("b takes over", () -> {
            try {
                return get(b.claim(GARDEN, null, null)) instanceof Claim.Ours;
            } catch (Exception failed) {
                throw new AssertionError(failed);
            }
        });
        b.writeNow(Kind.GARDEN, GARDEN, "xp: 50");
        await("sent", () -> unsent("b", Kind.GARDEN).length == 0);
        server("a");
        assertEquals("xp: 50", stored(Kind.GARDEN));
        assertEquals(0, unsent("a", Kind.GARDEN).length);
        assertEquals(1, new File(dir("a"), "unsent/refused").listFiles().length);
        assertTrue(logged("is not applied"));
    }

    @Test
    void aServerCutOffTooLongLosesItAndNoticesWhenItIsBack() throws Exception {
        Wire wire = closing(new Wire(port()));
        DatabaseRecords a = server("a", wire.port());
        DatabaseRecords b = server("b");
        Heard heard = listen(a);
        claimed(a, GARDEN);
        a.worldSaved(GARDEN);
        assertTrue(a.mayWriteWorld(GARDEN));
        wire.cut();
        a.write(Kind.PESTS, GARDEN, "kills: 5", null);
        await("b takes over", () -> {
            try {
                return get(b.claim(GARDEN, null, null)) instanceof Claim.Ours;
            } catch (Exception failed) {
                throw new AssertionError(failed);
            }
        });
        assertFalse(a.mayPay(GARDEN), "a must have stopped before b could take it");
        b.writeNow(Kind.PESTS, GARDEN, "kills: 1");
        wire.mend();
        await("a notices", () -> heard.lost.contains(GARDEN));
        assertFalse(a.mayWriteWorld(GARDEN));
        assertTrue(b.mayWriteWorld(GARDEN));
        assertEquals(Set.of(GARDEN), a.lost());
        await("sent", () -> unsent("b", Kind.PESTS).length == 0);
        assertEquals("kills: 1", stored(Kind.PESTS));
        assertThrows(IOException.class, () -> a.writeNow(Kind.PESTS, GARDEN, "kills: 9"));
        a.forget(GARDEN);
        assertEquals(new Claim.Elsewhere("b"), get(a.claim(GARDEN, null, null)));
    }

    @Test
    void aWorldIsNotWrittenBySomeoneWhoLostItWithoutKnowing() throws Exception {
        DatabaseRecords a = server("a");
        claimed(a, GARDEN);
        assertTrue(a.mayWriteWorld(GARDEN));
        sql(c -> GardenDatabase.run(c, "UPDATE royalgarden_hosts SET server_id = 'b', run_id = 'x', epoch = epoch + 1"));
        assertFalse(a.mayWriteWorld(GARDEN));
        assertFalse(a.mayWriteWorld(PLAYER));
    }

    @Test
    void stoppingDuringAnOutageKeepsEverything() throws Exception {
        Wire wire = closing(new Wire(port()));
        DatabaseRecords a = server("a", wire.port());
        claimed(a, GARDEN);
        wire.cut();
        a.write(Kind.PESTS, GARDEN, "kills: 5", null);
        a.close();
        assertEquals(1, unsent("a", Kind.PESTS).length);
        DatabaseRecords again = server("a");
        assertEquals("kills: 5", stored(Kind.PESTS));
        claimed(again, GARDEN);
    }

    @Test
    void stoppingSavesAndLetsGoOfEverything() throws Exception {
        DatabaseRecords a = server("a");
        for (int i = 0; i < 40; i++) {
            UUID garden = new UUID(3, i);
            claimed(a, garden);
            a.write(Kind.PESTS, garden, "kills: " + i, null);
        }
        a.close();
        DatabaseRecords b = server("b");
        for (int i = 0; i < 40; i++) {
            claimed(b, new UUID(3, i));
            assertEquals("kills: " + i, b.load(Kind.PESTS, new UUID(3, i)));
        }
    }

    @Test
    void takenAgainWhileItIsLetGoOf() throws Exception {
        DatabaseRecords a = server("a");
        for (int i = 0; i < 50; i++) {
            claimed(a, GARDEN);
            assertEquals(i == 0 ? null : "n: " + (i - 1), a.load(Kind.GARDEN, GARDEN));
            a.write(Kind.GARDEN, GARDEN, "n: " + i, null);
            a.release(GARDEN);
        }
    }

    @Test
    void aFolderRunsOneServer() throws Exception {
        server("a");
        assertThrows(IOException.class, () -> server("a"));
    }

    @Test
    void twoServersOfTheSameNameStayApart() throws Exception {
        DatabaseRecords a = server("a");
        claimed(a, GARDEN);
        new DatabaseRecords(settings(port()), dir("copy"), "a", logger, FAST).kill();
        DatabaseRecords twin = new DatabaseRecords(settings(port()), dir("copy"), "a", logger, FAST);
        closing((AutoCloseable) twin::close);
        twin.start();
        assertTrue(logged("is also called 'a'"));
        assertInstanceOf(Claim.Elsewhere.class, get(twin.claim(GARDEN, null, null)));
    }

    @Test
    void aProfileHasOneGardenHoweverManyServersMakeOne() throws Exception {
        DatabaseRecords a = server("a");
        DatabaseRecords b = server("b");
        assertInstanceOf(Claim.Ours.class, get(a.claim(new UUID(5, 1), PLAYER, FIRST)));
        assertInstanceOf(Claim.Outdated.class, get(b.claim(new UUID(5, 2), PLAYER, FIRST)));
        assertInstanceOf(Claim.Outdated.class, get(b.claim(new UUID(5, 2), UUID.randomUUID(), FIRST).thenCompose(
                ours -> b.claim(new UUID(5, 2), PLAYER, SECOND))));
    }

    @Test
    void gardensTradePlacesAndOthersHearOfIt() throws Exception {
        DatabaseRecords a = server("a");
        DatabaseRecords b = server("b");
        Heard heard = listen(b);
        UUID one = new UUID(5, 1);
        UUID two = new UUID(5, 2);
        get(a.claim(one, PLAYER, FIRST));
        assertTrue(a.move(one, FIRST, SECOND, two, false, null).handle((done, error) -> error != null).get());
        get(a.claim(two, PLAYER, SECOND));
        get(a.move(one, FIRST, SECOND, two, false, null));
        assertEquals(SECOND, sql(c -> GardenDatabase.row(c, one)).profile());
        assertEquals(FIRST, sql(c -> GardenDatabase.row(c, two)).profile());
        await("b hears of it", () -> {
            synchronized (heard.rows) {
                return heard.rows.stream().anyMatch(row -> row.garden().equals(two) && FIRST.equals(row.profile()));
            }
        });
        GardenTask task = get(a.addTask(PLAYER, SECOND, FIRST)).tasks().getFirst();
        get(a.move(one, SECOND, FIRST, two, true, task));
        assertEquals(FIRST, sql(c -> GardenDatabase.row(c, one)).profile());
        assertTrue(sql(c -> GardenDatabase.row(c, two)).gone());
        assertEquals(List.of(), get(a.player(PLAYER)).tasks());
    }

    @Test
    void aDeletedGardenComesBackEmptyForTheSameProfile() throws Exception {
        DatabaseRecords a = server("a");
        get(a.claim(GARDEN, PLAYER, FIRST));
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        GardenRow row = get(a.markDeleting(PLAYER, FIRST, "why")).rows().getFirst();
        assertEquals("why", row.deleting());
        assertInstanceOf(Claim.Outdated.class, get(a.claim(GARDEN, PLAYER, FIRST)));
        a.remove(Kind.GARDEN, GARDEN);
        get(a.gone(GARDEN));
        Claim.Ours again = assertInstanceOf(Claim.Ours.class, get(a.claim(GARDEN, PLAYER, FIRST)));
        assertNull(again.row().deleting());
        assertNull(a.load(Kind.GARDEN, GARDEN));
    }

    @Test
    void lookingAtAGardenOfAnotherServer() throws Exception {
        DatabaseRecords a = server("a");
        DatabaseRecords b = server("b");
        claimed(a, GARDEN);
        a.writeNow(Kind.GARDEN, GARDEN, "xp: 1");
        await("sent", () -> unsent("a", Kind.GARDEN).length == 0);
        await("read", () -> b.known(GARDEN));
        assertEquals("xp: 1", b.peek(Kind.GARDEN, GARDEN));
        assertTrue(b.exists(Kind.GARDEN, GARDEN));
        assertFalse(b.exists(Kind.PESTS, GARDEN));
        assertFalse(b.ready(GARDEN));
    }

    @Test
    void aClaimWhoseAnswerGotLostIsNotHeldForever() throws Exception {
        Wire wire = closing(new Wire(port()));
        DatabaseRecords a = server("a", wire.port());
        DatabaseRecords b = server("b");
        wire.loseAnswerTo("SET server_id = 'a'");
        assertThrows(java.util.concurrent.ExecutionException.class, () -> get(a.claim(GARDEN, PLAYER, FIRST)));
        assertEquals("a", sql(c -> GardenDatabase.lockOrAdd(c, GARDEN)).server(), "it has it without knowing");
        assertEquals(Set.of(), a.held());
        await("free", () -> {
            try {
                return get(b.claim(GARDEN, null, null)) instanceof Claim.Ours;
            } catch (Exception failed) {
                throw new AssertionError(failed);
            }
        });
    }

    @Test
    void aWorldRecordedLateNeverCostsTheGarden() throws Exception {
        Wire wire = closing(new Wire(port()));
        DatabaseRecords a = server("a", wire.port());
        Heard heard = listen(a);
        for (int i = 0; i < 10; i++) {
            UUID garden = new UUID(5, i);
            UUID profile = new UUID(6, i);
            get(a.claim(garden, PLAYER, profile));
            wire.cut();
            a.worldSaved(garden);
            Thread.sleep(3 + i * 8);
            a.release(garden);
            var again = a.claim(garden, PLAYER, profile);
            Thread.sleep(150 + i * 5);
            wire.mend();
            assertInstanceOf(Claim.Ours.class, get(again));
            await("told", () -> {
                try {
                    return sql(c -> GardenDatabase.row(c, garden)).world();
                } catch (Exception failed) {
                    throw new AssertionError(failed);
                }
            });
            assertFalse(heard.lost.contains(garden));
            assertTrue(a.ready(garden));
        }
    }

    @Test
    void placeholdersAskedFromSeveralThreadsAreAllAnswered() throws Exception {
        DatabaseRecords a = server("a");
        for (int i = 0; i < 100; i++) {
            UUID one = UUID.randomUUID();
            UUID two = UUID.randomUUID();
            var together = new java.util.concurrent.CyclicBarrier(2);
            Thread other = Thread.ofVirtual().start(() -> {
                try {
                    together.await();
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                a.known(one);
            });
            together.await();
            a.known(two);
            other.join();
            await("answered, round " + i, () -> a.known(one) & a.known(two));
        }
    }
}
