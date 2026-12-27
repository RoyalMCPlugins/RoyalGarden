package com.mystipixel.royalgarden.storage;

import com.mystipixel.royalgarden.garden.GardenOwners;
import com.mystipixel.royalgarden.storage.DatabaseRecords.Claim;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "RSB_TEST_MYSQL_PORT", matches = "[0-9]+")
class StorageMoveTest extends DatabaseTest {

    private static final UUID ONE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID TWO = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID FIRST = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001");
    private static final UUID SECOND = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002");

    private StorageMove move(String server) {
        return new StorageMove(settings(port()), dir(server), server, logger, FAST);
    }

    private void file(String server, Kind kind, UUID garden, String text) throws IOException {
        Path file = dir(server).toPath().resolve(kind.folder()).resolve(garden + ".yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    // one Garden per profile of player ONE, a waiting one of TWO's, one being deleted
    private void gardens(String server) throws IOException {
        UUID second = GardenOwners.derive(ONE, SECOND);
        UUID going = new UUID(9, 9);
        Files.writeString(dir(server).toPath().resolve("profile-gardens.yml"), """
                gardens:
                  %s: {player: %s, profile: %s}
                  %s: {player: %s, profile: %s}
                  %s: {player: %s, profile: %s}
                deleting:
                  %s: their profile was deleted
                pending:
                - %s
                last:
                  %s: %s
                """.formatted(ONE, ONE, FIRST, second, ONE, SECOND, going, ONE, new UUID(8, 8), going, TWO, ONE, second));
        file(server, Kind.GARDEN, ONE, "xp: 1\nfriends: {x: \"\u00e9\ud83c\udf3e\"}\n");
        file(server, Kind.PESTS, ONE, "kills: 7\n");
        file(server, Kind.GARDEN, second, "xp: 2\n");
        file(server, Kind.GARDEN, TWO, "xp: 3\n");
        file(server, Kind.GARDEN, going, "xp: 4\n");
    }

    private String lastMove() throws Exception {
        return sql(c -> {
            try (var s = c.createStatement();
                 var row = s.executeQuery("SELECT k FROM royalgarden_meta WHERE k LIKE 'move:%'")) {
                String token = null;
                while (row.next()) {
                    if (seen.add(row.getString(1))) {
                        token = row.getString(1).substring("move:".length());
                    }
                }
                return token;
            }
        });
    }

    // moves that are not the last one any more
    private final Set<String> seen = new java.util.HashSet<>();

    private Map<String, String> files(File folder) throws IOException {
        Map<String, String> out = new TreeMap<>();
        for (Kind kind : Kind.values()) {
            File[] files = new File(folder, kind.folder()).listFiles();
            for (File file : files == null ? new File[0] : files) {
                out.put(kind.folder() + "/" + file.getName(), Files.readString(file.toPath()));
            }
        }
        return out;
    }

    private Set<GardenRow> rows(File folder) {
        GardenOwners owners = new GardenOwners(null, folder, logger);
        assertTrue(owners.load());
        return Set.copyOf(owners.rows());
    }

    @Test
    void thereAndBackIsTheSame() throws Exception {
        gardens("a");
        Map<String, String> before = files(dir("a"));
        Set<GardenRow> rows = rows(dir("a"));
        move("a").prepare(Set.of(ONE), false);
        assertEquals(Map.of(), files(dir("a")));
        assertTrue(new File(dir("a"), "gardens.migrated/" + ONE + ".yml").exists());
        assertTrue(StorageMove.movedAway(dir("a")));
        GardenRow one = sql(c -> GardenDatabase.row(c, ONE));
        assertTrue(one.world());
        assertEquals(FIRST, one.profile());
        assertNull(sql(c -> GardenDatabase.row(c, TWO)).profile());

        DatabaseRecords a = server("a");
        assertInstanceOf(Claim.Ours.class, get(a.claim(TWO, TWO, FIRST)));
        assertEquals("xp: 3\n", a.load(Kind.GARDEN, TWO));
        assertThrows(StorageMove.RefusedException.class, () -> move("a").export(), "a Garden is open");
        assertFalse(sql(GardenDatabase::isExported));
        a.release(TWO);
        a.close();

        assertEquals(4, move("a").export());
        assertEquals(before, files(dir("a")));
        assertFalse(StorageMove.movedAway(dir("a")));
        Set<UUID> owned = Set.copyOf(rows(dir("a")).stream().map(GardenRow::garden).toList());
        assertEquals(Set.copyOf(rows.stream().map(GardenRow::garden).toList()), owned);
        assertEquals("their profile was deleted", rows(dir("a")).stream().filter(row -> row.deleting() != null)
                .findFirst().orElseThrow().deleting());

        // nobody plays on what was moved out, and it can be moved in again with what changed since
        assertThrows(StorageMove.RefusedException.class, () -> move("b").prepare(Set.of(), false));
        file("a", Kind.GARDEN, ONE, "xp: 100\n");
        move("a").prepare(Set.of(ONE), false);
        assertEquals("xp: 100\n", sql(c -> GardenDatabase.records(c, ONE)).get(Kind.GARDEN).text());
        assertEquals("kills: 7\n", sql(c -> GardenDatabase.records(c, ONE)).get(Kind.PESTS).text());
    }

    @Test
    void gardensFromBeforeProfilesWaitForTheirPlayers() throws Exception {
        file("a", Kind.GARDEN, ONE, "xp: 1\n");
        move("a").prepare(Set.of(ONE, TWO), false);
        for (UUID garden : List.of(ONE, TWO)) {
            GardenRow row = sql(c -> GardenDatabase.row(c, garden));
            assertEquals(garden, row.player());
            assertNull(row.profile());
            assertTrue(row.world());
        }
    }

    @Test
    void aMoveThatDidNotCommitChangesNothing() throws Exception {
        gardens("a");
        Map<String, String> before = files(dir("a"));
        Files.writeString(dir("a").toPath().resolve("storage-moving.txt"), "never committed");
        Files.createDirectories(dir("a").toPath().resolve("exporting/gardens"));
        sql(c -> {
            GardenDatabase.createTables(c);
            GardenDatabase.setMeta(c, GardenDatabase.IMPORTED, "1");
            return null;
        });
        move("a").prepare(Set.of(), false);
        assertEquals(before, files(dir("a")));
        assertFalse(new File(dir("a"), "exporting").exists());
        assertTrue(logged("/garden storage import"));
    }

    @Test
    void aCrashAfterTheCommitIsFinishedOnTheNextStart() throws Exception {
        gardens("a");
        move("a").prepare(Set.of(), false);
        String token = lastMove();
        // as if only some of the renames had happened
        Files.move(dir("a").toPath().resolve("gardens.migrated"), dir("a").toPath().resolve("gardens"));
        Files.move(dir("a").toPath().resolve("profile-gardens.yml.migrated"),
                dir("a").toPath().resolve("profile-gardens.yml"));
        Files.delete(dir("a").toPath().resolve("storage-moved.txt"));
        Files.writeString(dir("a").toPath().resolve("storage-moving.txt"), token + "\nin\n");
        move("a").prepare(Set.of(), false);
        assertTrue(StorageMove.movedAway(dir("a")));
        assertFalse(logged("/garden storage import"));
    }

    @Test
    void aCrashInTheMiddleOfAnExportIsFinishedToo() throws Exception {
        gardens("a");
        Map<String, String> before = files(dir("a"));
        move("a").prepare(Set.of(), false);
        lastMove();
        move("a").export();
        String token = lastMove();
        Files.createDirectories(dir("a").toPath().resolve("exporting"));
        Files.move(dir("a").toPath().resolve("profile-gardens.yml"),
                dir("a").toPath().resolve("exporting/profile-gardens.yml"));
        Files.move(dir("a").toPath().resolve("pests"), dir("a").toPath().resolve("exporting/pests"));
        Files.writeString(dir("a").toPath().resolve("storage-moving.txt"), token + "\nout\n");
        assertTrue(StorageMove.isUnfinished(dir("a")));
        move("a").prepare(Set.of(), false);            // finishes it, and then moves the files in again
        assertEquals("xp: 1\nfriends: {x: \"\u00e9\ud83c\udf3e\"}\n",
                sql(c -> GardenDatabase.records(c, ONE)).get(Kind.GARDEN).text());
        assertEquals("kills: 7\n", sql(c -> GardenDatabase.records(c, ONE)).get(Kind.PESTS).text());
        assertEquals(before.size(), 5);
    }

    @Test
    void aSecondServerAddsWhatIsMissing() throws Exception {
        gardens("a");
        move("a").prepare(Set.of(), false);
        gardens("b");
        file("b", Kind.GARDEN, ONE, "xp: 999\n");
        UUID extra = GardenOwners.derive(TWO, SECOND);
        Files.writeString(dir("b").toPath().resolve("profile-gardens.yml"), """
                gardens:
                  %s: {player: %s, profile: %s}
                  %s: {player: %s, profile: %s}
                """.formatted(ONE, ONE, FIRST, extra, TWO, SECOND));
        file("b", Kind.GARDEN, extra, "xp: 5\n");
        move("b").prepare(Set.of(), false);
        assertTrue(new File(dir("b"), "profile-gardens.yml").exists());
        StorageMove.Imported done = move("b").addFiles(Set.of());
        assertEquals(1, done.added());
        assertEquals(List.of(ONE), done.skipped());
        assertEquals("xp: 5\n", sql(c -> GardenDatabase.records(c, extra)).get(Kind.GARDEN).text());
        assertEquals(SECOND, sql(c -> GardenDatabase.row(c, extra)).profile());
        assertTrue(sql(c -> GardenDatabase.records(c, ONE)).get(Kind.GARDEN).text().startsWith("xp: 1\n"));
    }

    @Test
    void twoServersThatStartTogetherMoveInOnce() throws Exception {
        for (String server : List.of("a", "b")) {
            Files.writeString(dir(server).toPath().resolve("profile-gardens.yml"),
                    "gardens:\n  %s: {player: %s, profile: %s}\n".formatted(ONE, ONE, FIRST));
            file(server, Kind.GARDEN, ONE, "from: " + server + "\n");
        }
        List<CompletableFuture<Boolean>> both = java.util.stream.Stream.of("a", "b")
                .map(server -> CompletableFuture.supplyAsync(() -> {
                    try {
                        move(server).prepare(Set.of(), false);
                        return true;
                    } catch (StorageMove.RefusedException refused) {
                        return false;
                    } catch (Exception failed) {
                        throw new AssertionError(failed);
                    }
                })).toList();
        both.forEach(CompletableFuture::join);
        String text = sql(c -> GardenDatabase.records(c, ONE)).get(Kind.GARDEN).text();
        String winner = text.contains("a") ? "a" : "b";
        String other = winner.equals("a") ? "b" : "a";
        assertTrue(StorageMove.movedAway(dir(winner)));
        assertTrue(new File(dir(other), "gardens/" + ONE + ".yml").exists());
        move(other).prepare(Set.of(), false);          // a warning from now on, not a move
        assertEquals(text, sql(c -> GardenDatabase.records(c, ONE)).get(Kind.GARDEN).text());
    }

    @Test
    void gardensWithWorldsInFilesStayOnTheirServer() throws Exception {
        move("a").prepare(Set.of(), true);
        move("a").prepare(Set.of(), true);
        assertThrows(StorageMove.RefusedException.class, () -> move("b").prepare(Set.of(), true));
        assertThrows(StorageMove.RefusedException.class, () -> move("b").prepare(Set.of(), false));
        move("a").prepare(Set.of(), false);
        move("b").prepare(Set.of(), false);
    }

    @Test
    void changesSavedAfterAMoveInAreNewerThanWhatCameBefore() throws Exception {
        gardens("a");
        move("a").prepare(Set.of(), false);
        DatabaseRecords a = server("a");
        get(a.claim(ONE, null, null));
        a.writeNow(Kind.GARDEN, ONE, "xp: 55\n");
        a.close();
        move("a").export();
        assertEquals("xp: 55\n", files(dir("a")).get("gardens/" + ONE + ".yml"));
        file("a", Kind.GARDEN, ONE, "xp: 56\n");
        move("a").prepare(Set.of(), false);
        assertEquals("xp: 56\n", sql(c -> GardenDatabase.records(c, ONE)).get(Kind.GARDEN).text());
    }

    @Test
    void aCrashAtTheVeryEndOfAnExportLeavesTheFilesInPlace() throws Exception {
        gardens("a");
        Map<String, String> before = files(dir("a"));
        move("a").prepare(Set.of(), false);
        lastMove();
        move("a").export();
        // everything was in place, only the note about it was left
        Files.writeString(dir("a").toPath().resolve("storage-moving.txt"), lastMove() + "\nout\n");
        assertThrows(StorageMove.RefusedException.class, () -> move("a").export(), "there are files again");
        assertEquals(before, files(dir("a")));
        assertFalse(StorageMove.isUnfinished(dir("a")));
    }

    @Test
    void anExportThatCouldNotPutItsFilesInPlaceIsFinishedByTheNextTry() throws Exception {
        gardens("a");
        Map<String, String> before = files(dir("a"));
        move("a").prepare(Set.of(), false);
        lastMove();
        move("a").export();
        Path folder = dir("a").toPath();
        Files.createDirectory(folder.resolve("exporting"));
        for (String name : List.of("gardens", "milestones", "visitors", "upgrades", "composter", "pests",
                "profile-gardens.yml")) {
            Files.move(folder.resolve(name), folder.resolve("exporting").resolve(name));
        }
        Files.writeString(folder.resolve("storage-moving.txt"), lastMove() + "\nout\n");
        // another server moved something since
        sql(c -> {
            GardenDatabase.setMeta(c, "move:" + UUID.randomUUID(), "b");
            return null;
        });
        assertThrows(StorageMove.RefusedException.class, () -> move("a").export());
        assertEquals(before, files(dir("a")));
    }

    @Test
    void aFailedMoveInLeavesNothingToFinish() throws Exception {
        file("a", Kind.GARDEN, ONE, "xp: 1 # \ud83c\udf3e\n");
        SqlSettings normal = settings(port());
        SqlSettings latin = new SqlSettings(normal.host(), normal.port(), normal.database(), normal.username(),
                normal.password(), "useSSL=false&characterEncoding=latin1&allowPublicKeyRetrieval=true");
        assertThrows(java.sql.SQLException.class,
                () -> new StorageMove(latin, dir("a"), "a", logger, FAST).prepare(Set.of(), false));
        assertFalse(StorageMove.isUnfinished(dir("a")), "back to local must work without the database");
        assertEquals(1, files(dir("a")).size());
        assertNull(sql(c -> GardenDatabase.meta(c, GardenDatabase.IMPORTED)));
    }

    @Test
    void aGardenOpenedJustBeforeAnImportIsNotTakenOutOfTheWay() throws Exception {
        move("a").prepare(Set.of(), false);
        UUID there = GardenOwners.derive(ONE, FIRST);
        DatabaseRecords a = server("a");
        assertInstanceOf(Claim.Ours.class, get(a.claim(there, ONE, FIRST)));
        gardens("b");
        assertThrows(StorageMove.RefusedException.class, () -> move("b").addFiles(Set.of()));
        assertFalse(StorageMove.isUnfinished(dir("b")));
        a.release(there);
        a.close();
        assertEquals(List.of(), move("b").addFiles(Set.of()).skipped());
        assertEquals(FIRST, sql(c -> GardenDatabase.row(c, ONE)).profile());
    }
}
