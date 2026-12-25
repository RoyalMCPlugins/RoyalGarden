package com.mystipixel.royalgarden.storage;

import com.mystipixel.royalgarden.garden.GardenOwners;
import com.mystipixel.royalgarden.storage.GardenDatabase.Host;
import com.mystipixel.royalgarden.storage.GardenDatabase.Text;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Moves the Gardens between this server's files and the database, a whole set at a time: into it on the first start
 * with {@code storage.type: mysql} (or on command, from a second server), and back with {@code /garden storage export}.
 *
 * <p>A move is one transaction, read back before it is committed, and files are only renamed ({@code .migrated}), never
 * deleted. Worlds are not touched: they are wherever RoyalSkyblock keeps its worlds. Everything here blocks.
 */
public final class StorageMove {

    /** Why the Gardens stay closed; for the admin to read. */
    public static final class RefusedException extends Exception {
        RefusedException(String why) {
            super(why);
        }
    }

    public record Imported(int added, List<UUID> skipped) {
    }

    private static final String INDEX = "profile-gardens.yml";
    private static final String MIGRATED = ".migrated";
    private static final String MARKER = "storage-moved.txt";
    // names the move whose files are still to be renamed or put in place
    private static final String MOVING = "storage-moving.txt";
    private static final String EXPORTING = "exporting";
    // meta key of a move that was committed
    private static final String MOVE = "move:";
    private static final int BATCH = 200;

    private final SqlSettings settings;
    private final File folder;
    private final String server;
    private final Logger logger;
    private final long takeOverAfter;

    public StorageMove(SqlSettings settings, File folder, String server, Logger logger,
                       DatabaseRecords.Timing timing) {
        this.settings = settings;
        this.folder = folder;
        this.server = server;
        this.logger = logger;
        this.takeOverAfter = timing.takeOverAfter();
    }

    /**
     * Whether this server's Gardens were moved into a database and are not back: files would start everyone on an empty
     * Garden.
     */
    public static boolean movedAway(File folder) {
        return new File(folder, MARKER).exists() && !hasFiles(folder);
    }

    /** Whether a move was cut short, so only the database can tell which files are the right ones. */
    public static boolean isUnfinished(File folder) {
        return new File(folder, MOVING).exists();
    }

    /** Whether any Garden is saved in files here. */
    static boolean hasFiles(File folder) {
        if (new File(folder, INDEX).exists()) {
            return true;
        }
        for (Kind kind : Kind.values()) {
            if (!GardenOwners.idsIn(new File(folder, kind.folder())).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Makes the tables and, if the database has never had the Gardens (or no longer has them), moves this server's
     * files into it.
     *
     * @param worlds     the Gardens that have a world in RoyalSkyblock's world storage
     * @param fileWorlds that storage is files on this server, so no other server can have these Gardens
     */
    public void prepare(Set<UUID> worlds, boolean fileWorlds) throws SQLException, IOException, RefusedException {
        try (Link link = new Link(settings)) {
            link.transaction(c -> {
                GardenDatabase.createTables(c);
                return null;
            });
            String owner = link.transaction(c -> {
                String pinned = GardenDatabase.meta(c, GardenDatabase.FILE_WORLDS);
                if (pinned == null || pinned.isEmpty() || (!fileWorlds && pinned.equals(server))) {
                    GardenDatabase.setMeta(c, GardenDatabase.FILE_WORLDS, fileWorlds ? server : "");
                    return "";
                }
                return pinned.equals(server) ? "" : pinned;
            });
            if (!owner.isEmpty()) {
                throw new RefusedException("the worlds of these Gardens are in files on the server '" + owner + "'."
                        + " To share Gardens, set world.slime-data-source to mysql in RoyalSkyblock's config.yml on every"
                        + " server and copy that server's worlds with /is admin worlds copy");
            }
            settleLast(link);
            boolean files = hasFiles(folder);
            String imported = link.transaction(c -> GardenDatabase.meta(c, GardenDatabase.IMPORTED));
            boolean exported = link.transaction(GardenDatabase::isExported);
            if (exported && !files) {
                throw new RefusedException("the Gardens were moved out of this database with /garden storage export, to"
                        + " the files of the server that ran it. Set storage.type to local there, or start that server"
                        + " with mysql to move them back in");
            }
            if (imported == null || exported) {
                if (files) {
                    moveIn(link, worlds);
                } else {
                    link.transaction(c -> {
                        GardenDatabase.setMeta(c, GardenDatabase.IMPORTED, String.valueOf(GardenDatabase.now(c)));
                        return null;
                    });
                }
            } else if (files) {
                logger.warning("The database has Gardens already, so the ones in this server's files were left alone and"
                        + " are not used. /garden storage import adds them for every profile that has none there.");
            }
        }
    }

    // ---- files to database ----

    private record Local(List<GardenRow> rows, Map<UUID, Map<Kind, String>> texts) {
    }

    private Local read(Set<UUID> worlds) throws IOException, RefusedException {
        Map<UUID, Map<Kind, String>> texts = new HashMap<>();
        for (Kind kind : Kind.values()) {
            File dir = new File(folder, kind.folder());
            for (UUID garden : GardenOwners.idsIn(dir)) {
                byte[] bytes = Files.readAllBytes(new File(dir, garden + ".yml").toPath());
                texts.computeIfAbsent(garden, id -> new EnumMap<>(Kind.class))
                        .put(kind, new String(bytes, StandardCharsets.UTF_8));
            }
        }
        GardenOwners index = new GardenOwners(null, folder, logger);
        if (!index.load()) {
            throw new RefusedException(INDEX + " could not be read, see above");
        }
        List<GardenRow> rows = new ArrayList<>();
        Set<UUID> known = new HashSet<>();
        for (GardenRow row : index.rows()) {
            known.add(row.garden());
            rows.add(new GardenRow(row.garden(), row.player(), row.profile(), row.wasProfile(), row.deleting(), false,
                    worlds.contains(row.garden()) || hadWorld(texts.get(row.garden())), row.lastPlayed(), 0));
        }
        Set<UUID> rest = new HashSet<>(texts.keySet());
        if (!index.initialised()) {
            // from before Gardens belonged to profiles: each is given to one as its player joins
            rest.addAll(worlds);
            rest.forEach(id -> rows.add(new GardenRow(id, id, null, null, null, false, true, 1, 0)));
            rest.clear();
        }
        rest.removeAll(known);
        if (!rest.isEmpty()) {
            logger.warning(rest.size() + " Garden file(s) belong to no player in " + INDEX + " and are not moved: "
                    + rest);
            rest.forEach(texts::remove);
        }
        return new Local(rows, texts);
    }

    // Whether a Garden was ever built, by its own file. Its world may not be in the world storage now, if that was
    // changed too; then an empty one must not take its place.
    private static boolean hadWorld(@Nullable Map<Kind, String> texts) {
        String text = texts == null ? null : texts.get(Kind.GARDEN);
        if (text == null) {
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text);
        } catch (InvalidConfigurationException unreadable) {
            return true;
        }
        return yaml.getBoolean("legacy-walls-cleared") || yaml.getStringList("unlocked").size() > 1;
    }

    private void moveIn(Link link, Set<UUID> worlds) throws SQLException, IOException, RefusedException {
        Local local = read(worlds);
        logger.info("Moving " + local.rows().size() + " Garden(s) from this server's files to the database "
                + settings.where() + "; /garden is closed until that is done.");
        String token = startMove(false);
        try {
            link.transaction(c -> {
                lock(c);
                if (GardenDatabase.meta(c, GardenDatabase.IMPORTED) != null && !GardenDatabase.isExported(c)) {
                    throw new RefusedNow("another server moved its Gardens into the database at the same time");
                }
                requireNobody(c);
                Map<UUID, Map<Kind, Long>> versions = versions(c);
                // rows are never deleted, so what an earlier move left is emptied
                GardenDatabase.run(c, "UPDATE royalgarden_gardens SET was_profile = COALESCE(was_profile, profile),"
                        + " profile = NULL, gone = 1, world = 0, updated_at = GREATEST(updated_at + 1, "
                        + GardenDatabase.NOW + ")");
                GardenDatabase.run(c, "UPDATE royalgarden_records SET contents = NULL, version = version + 1");
                GardenDatabase.run(c, "UPDATE royalgarden_hosts SET epoch = epoch + 1");
                GardenDatabase.run(c, "DELETE FROM royalgarden_tasks");
                for (GardenRow row : local.rows()) {
                    put(c, row, local.texts().getOrDefault(row.garden(), Map.of()),
                            versions.getOrDefault(row.garden(), Map.of()));
                }
                compare(c, local);
                GardenDatabase.setMeta(c, GardenDatabase.IMPORTED, String.valueOf(GardenDatabase.now(c)));
                GardenDatabase.setMeta(c, MOVE + token, server);
                GardenDatabase.setExported(c, false);
                return null;
            });
        } catch (SQLException | RuntimeException failed) {
            settleFailed(failed);
        }
        finishMove(true);
        List<UUID> without = local.rows().stream().filter(row -> row.world() && !worlds.contains(row.garden()))
                .map(GardenRow::garden).toList();
        if (!without.isEmpty()) {
            logger.severe(without.size() + " Garden(s) have no world in RoyalSkyblock's world storage and can't be opened"
                    + " until they do. If world.slime-data-source was changed as well, copy the worlds with /is admin"
                    + " worlds copy.");
        }
        logger.info("Moved " + local.rows().size() + " Garden(s). The files are kept with " + MIGRATED
                + " behind their names. /garden storage export moves the Gardens back to files.");
    }

    /**
     * Adds this server's files to a database that has Gardens already, for every profile that has none there or one
     * nothing was ever done with.
     */
    public Imported addFiles(Set<UUID> worlds) throws SQLException, IOException, RefusedException {
        try (Link link = new Link(settings)) {
            settleLast(link);
        }
        if (!hasFiles(folder)) {
            throw new RefusedException("there are no Garden files on this server");
        }
        Local local = read(worlds);
        List<UUID> skipped = new ArrayList<>();
        String token = startMove(false);
        try (Link link = new Link(settings)) {
            link.transaction(c -> {
                skipped.clear();
                lock(c);
                Map<UUID, Map<Kind, Long>> versions = versions(c);
                Set<UUID> open = open(c);
                for (GardenRow row : local.rows()) {
                    if (!makeRoom(c, row, open)) {
                        skipped.add(row.garden());
                        continue;
                    }
                    GardenDatabase.lockOrAdd(c, row.garden());
                    GardenDatabase.run(c, "UPDATE royalgarden_hosts SET epoch = epoch + 1 WHERE garden = ?", row.garden());
                    put(c, row, local.texts().getOrDefault(row.garden(), Map.of()),
                            versions.getOrDefault(row.garden(), Map.of()));
                }
                GardenDatabase.setMeta(c, MOVE + token, server);
                return null;
            });
        } catch (SQLException | RuntimeException failed) {
            settleFailed(failed);
        }
        finishMove(true);
        if (!skipped.isEmpty()) {
            logger.warning("Not added, because the database has a Garden for that player and profile already: " + skipped
                    + ". Their files are kept with " + MIGRATED + " behind the names of their folders.");
        }
        return new Imported(local.rows().size() - skipped.size(), skipped);
    }

    // Whether the row can go in. Takes an unused Garden out of its way.
    private boolean makeRoom(Connection c, GardenRow row, Set<UUID> open) throws SQLException {
        for (GardenRow there : GardenDatabase.ofPlayer(c, row.player())) {
            boolean same = there.garden().equals(row.garden());
            boolean sameProfile = row.profile() != null && row.profile().equals(there.profile());
            if (there.gone() || (!same && !sameProfile)) {
                continue;
            }
            Map<Kind, Text> texts = GardenDatabase.records(c, there.garden());
            if (there.deleting() != null || used(texts) || (!same && row.deleting() != null)) {
                return false;
            }
            if (open.contains(there.garden())) {
                throw new RefusedNow("Garden " + there.garden() + " is open on a server. Try again while the players"
                        + " whose Gardens are in the files are offline");
            }
            Host host = GardenDatabase.lockOrAdd(c, there.garden());
            if (!host.isFree() && host.age() < takeOverAfter) {
                throw new RefusedNow("Garden " + there.garden() + " was opened just now. Try again");
            }
            GardenDatabase.run(c, "UPDATE royalgarden_hosts SET epoch = epoch + 1 WHERE garden = ?", there.garden());
            GardenDatabase.gone(c, there.garden());
        }
        return GardenDatabase.row(c, row.garden()) == null
                || GardenDatabase.row(c, row.garden()).player().equals(row.player());
    }

    private static boolean used(Map<Kind, Text> texts) {
        for (Kind kind : List.of(Kind.GARDEN, Kind.MILESTONES, Kind.UPGRADES)) {
            if (texts.get(kind) != null && texts.get(kind).text() != null) {
                return true;
            }
        }
        return false;
    }

    private static void put(Connection c, GardenRow row, Map<Kind, String> texts, Map<Kind, Long> versions)
            throws SQLException {
        GardenDatabase.run(c, "INSERT INTO royalgarden_gardens (garden, player, profile, was_profile, deleting, gone, world,"
                + " last_played, updated_at) VALUES (?, ?, ?, ?, ?, 0, ?, ?, " + GardenDatabase.NOW + ")"
                + " ON DUPLICATE KEY UPDATE profile = VALUES(profile), was_profile = VALUES(was_profile),"
                + " deleting = VALUES(deleting), gone = 0, world = VALUES(world), last_played = VALUES(last_played),"
                + " updated_at = GREATEST(updated_at + 1, VALUES(updated_at))", row.garden(), row.player(), row.profile(),
                row.wasProfile(), row.deleting(), row.world() ? 1 : 0, row.lastPlayed());
        for (Kind kind : Kind.values()) {
            String text = texts.get(kind);
            Long version = versions.get(kind);
            if (text != null || version != null) {
                GardenDatabase.save(c, row.garden(), kind, (version == null ? 0 : version) + 2, text);
            }
        }
    }

    private static Map<UUID, Map<Kind, Long>> versions(Connection c) throws SQLException {
        Map<UUID, Map<Kind, Long>> out = new HashMap<>();
        try (PreparedStatement s = c.prepareStatement("SELECT garden, kind, version FROM royalgarden_records");
             ResultSet row = s.executeQuery()) {
            while (row.next()) {
                Kind kind = Kind.of(row.getString(2));
                if (kind != null) {
                    out.computeIfAbsent(UUID.fromString(row.getString(1)), id -> new EnumMap<>(Kind.class))
                            .put(kind, row.getLong(3));
                }
            }
        }
        return out;
    }

    private static void compare(Connection c, Local local) throws SQLException {
        Map<UUID, GardenRow> rows = new HashMap<>();
        GardenDatabase.all(c).forEach(row -> rows.put(row.garden(), row));
        if (rows.size() != local.rows().size()) {
            throw new SQLException("the database has " + rows.size() + " of " + local.rows().size() + " Gardens");
        }
        List<UUID> ids = new ArrayList<>();
        for (GardenRow want : local.rows()) {
            GardenRow have = rows.get(want.garden());
            if (have == null || !have.player().equals(want.player()) || !Objects.equals(have.profile(), want.profile())
                    || !Objects.equals(have.deleting(), want.deleting())) {
                throw new SQLException("Garden " + want.garden() + " did not arrive as it was sent");
            }
            ids.add(want.garden());
        }
        for (int from = 0; from < ids.size(); from += BATCH) {
            List<UUID> batch = ids.subList(from, Math.min(ids.size(), from + BATCH));
            Map<UUID, Map<Kind, Text>> read = GardenDatabase.records(c, batch);
            for (UUID garden : batch) {
                for (Kind kind : Kind.values()) {
                    Text have = read.getOrDefault(garden, Map.of()).get(kind);
                    if (!Objects.equals(have == null ? null : have.text(),
                            local.texts().getOrDefault(garden, Map.of()).get(kind))) {
                        throw new SQLException("Garden " + garden + " (" + kind.folder() + ") did not arrive as it was"
                                + " sent; does the database use utf8mb4?");
                    }
                }
            }
        }
    }

    // ---- database to files ----

    /**
     * Writes everything in the database to this server's files and closes the database, so nothing is changed in both.
     * Nobody may have a Garden open anywhere. Returns how many Gardens.
     */
    public int export() throws SQLException, IOException, RefusedException {
        try (Link link = new Link(settings)) {
            settleLast(link);
        }
        if (hasFiles(folder)) {
            throw new RefusedException("this server has Garden files already; move " + INDEX + " and the folders gardens,"
                    + " milestones, visitors, upgrades, composter and pests somewhere else first");
        }
        File into = new File(folder, EXPORTING);
        String token = startMove(true);
        int[] count = new int[1];
        try (Link link = new Link(settings)) {
            link.transaction(c -> {
                lock(c);
                if (GardenDatabase.isExported(c)) {
                    throw new RefusedNow("the Gardens were moved out of the database already");
                }
                GardenDatabase.setExported(c, true);   // first: from here on nobody can take a Garden
                requireNobody(c);
                try {
                    count[0] = write(c, into);
                } catch (IOException failed) {
                    throw new RefusedNow("the files could not be written: " + failed);
                }
                GardenDatabase.setMeta(c, MOVE + token, server);
                return null;
            });
        } catch (SQLException | RuntimeException failed) {
            settleFailed(failed);
        }
        finishMove(true);
        return count[0];
    }

    private int write(Connection c, File into) throws SQLException, IOException {
        List<GardenRow> rows = GardenDatabase.all(c);
        Files.createDirectories(into.toPath());
        GardenOwners index = new GardenOwners(null, into, logger);
        index.fill(rows);
        if (!index.saveNow()) {
            throw new IOException("see the error above");
        }
        for (Kind kind : Kind.values()) {
            Files.createDirectories(into.toPath().resolve(kind.folder()));
        }
        for (int from = 0; from < rows.size(); from += BATCH) {
            List<UUID> batch = rows.subList(from, Math.min(rows.size(), from + BATCH)).stream().map(GardenRow::garden).toList();
            for (Map.Entry<UUID, Map<Kind, Text>> garden : GardenDatabase.records(c, batch).entrySet()) {
                for (Map.Entry<Kind, Text> text : garden.getValue().entrySet()) {
                    if (text.getValue().text() != null) {
                        Files.writeString(into.toPath().resolve(text.getKey().folder()).resolve(garden.getKey() + ".yml"),
                                text.getValue().text(), StandardCharsets.UTF_8);
                    }
                }
            }
        }
        return rows.size();
    }

    // ---- the files of a move ----

    private String startMove(boolean out) throws IOException {
        clear(folder.toPath().resolve(EXPORTING));
        String token = UUID.randomUUID().toString();
        Files.writeString(folder.toPath().resolve(MOVING), token + "\n" + (out ? "out" : "in") + "\n");
        return token;
    }

    private List<String> moving() throws IOException {
        Path moving = folder.toPath().resolve(MOVING);
        return Files.exists(moving) ? Files.readAllLines(moving) : List.of();
    }

    /** Finishes or undoes what is left of a move, whichever the database says. */
    private void settleLast(Link link) throws SQLException, IOException {
        List<String> moving = moving();
        if (!moving.isEmpty()) {
            finishMove(link.transaction(c -> {
                lock(c);                               // a commit whose answer got lost may still be under way
                return GardenDatabase.meta(c, MOVE + moving.getFirst().trim()) != null;
            }));
        } else {
            clear(folder.toPath().resolve(EXPORTING));
        }
    }

    /** Returns if the move was committed after all, and throws if it was not. */
    private void settleFailed(Exception failed) throws SQLException, IOException, RefusedException {
        boolean done = false;
        try (Link link = new Link(settings)) {
            String token = moving().isEmpty() ? "" : moving().getFirst().trim();
            done = link.transaction(c -> {
                lock(c);
                return GardenDatabase.meta(c, MOVE + token) != null;
            });
            if (!done) {
                finishMove(false);
            }
        } catch (SQLException unknown) {
            failed.addSuppressed(unknown);             // settled by the next start that reaches the database
        }
        if (!done) {
            throw why(failed);
        }
    }

    /** The database has our move: gives the files their new names, also after a crash in between. */
    private void finishMove(boolean done) throws IOException {
        Path moving = folder.toPath().resolve(MOVING);
        if (!Files.exists(moving)) {
            return;
        }
        List<String> lines = moving();
        if (done) {
            Path exported = folder.toPath().resolve(EXPORTING);
            boolean out = lines.size() > 1 && lines.get(1).trim().equals("out");
            for (String name : names()) {
                Path from = (out ? exported : folder.toPath()).resolve(name);
                if (!Files.exists(from)) {
                    continue;
                }
                Path to = folder.toPath().resolve(out ? name : name + MIGRATED);
                if (Files.exists(to)) {
                    if (out && isEmpty(to)) {
                        Files.delete(to);
                    } else {
                        to = to.resolveSibling(to.getFileName() + "-" + System.currentTimeMillis());
                    }
                }
                Files.move(from, to);
            }
            Path marker = folder.toPath().resolve(MARKER);
            if (out) {
                Files.deleteIfExists(exported);
                Files.deleteIfExists(marker);
            } else {
                Files.writeString(marker, "The Gardens of this server were moved to the database " + settings.where()
                        + ".\nThe files they were in are still here, with " + MIGRATED + " behind their names, but are"
                        + " out of date.\nTo go back to files, run /garden storage export.\n");
            }
        } else {
            clear(folder.toPath().resolve(EXPORTING)); // it was never committed
        }
        Files.deleteIfExists(moving);
    }

    // the index last: until it is in place, a start with files would see no Gardens rather than too few
    private static List<String> names() {
        List<String> names = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            names.add(kind.folder());
        }
        names.add(INDEX);
        return names;
    }

    private static boolean isEmpty(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (var inside = Files.list(dir)) {
            return inside.findAny().isEmpty();
        }
    }

    private static void clear(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var inside = Files.walk(dir)) {
            for (Path path : inside.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    // ---- one at a time ----

    // to get out of a transaction with a RefusedException
    private static final class RefusedNow extends RuntimeException {
        RefusedNow(String why) {
            super(why);
        }
    }

    private static RefusedException why(Exception failed) throws SQLException {
        if (failed instanceof SQLException sql) {
            throw sql;
        }
        if (failed instanceof RefusedNow refused) {
            return new RefusedException(refused.getMessage());
        }
        throw (RuntimeException) failed;
    }

    // until the transaction ends
    private static void lock(Connection c) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT v FROM royalgarden_meta WHERE k = 'schema' FOR UPDATE");
             ResultSet row = s.executeQuery()) {
            row.next();
        }
    }

    private Set<UUID> open(Connection c) throws SQLException {
        Set<UUID> out = new HashSet<>();
        try (PreparedStatement s = c.prepareStatement("SELECT garden FROM royalgarden_hosts WHERE server_id <> ''"
                + " AND renewed_at > " + GardenDatabase.NOW + " - ? FOR UPDATE")) {
            s.setLong(1, takeOverAfter);
            try (ResultSet row = s.executeQuery()) {
                while (row.next()) {
                    out.add(UUID.fromString(row.getString(1)));
                }
            }
        }
        return out;
    }

    private void requireNobody(Connection c) throws SQLException {
        Set<UUID> open = open(c);
        if (!open.isEmpty()) {
            List<Host> servers = GardenDatabase.others(c, new GardenDatabase.Self(server, ""), takeOverAfter);
            throw new RefusedNow(open.size() + " Garden(s) are open on "
                    + String.join(", ", servers.stream().map(Host::server).distinct().sorted().toList())
                    + ". Nobody may be on a Garden's profile: do this with every player offline, a minute after the last one"
                    + " left");
        }
    }
}
