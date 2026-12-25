package com.mystipixel.royalgarden.storage;

import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The tables, and every statement on them. Each method runs inside its caller's transaction (see {@link Link}).
 *
 * <p>Several servers may share the database, so a Garden is <b>held</b> by one server at a time: its row in {@code
 * royalgarden_hosts} names the server, and {@code epoch} goes up each time a server takes it. Every save locks that
 * row and checks that it is still the same stay, so a server that lost a Garden can't overwrite what came after.
 *
 * <p>Rows of records, hosts and gardens are never deleted, only emptied: a version or epoch that started again would
 * let old changes in. All times are the database's own.
 */
final class GardenDatabase {

    static final int SCHEMA = 1;
    static final String IMPORTED = "imported-at";
    static final String EXPORTED = "exported-at";
    static final String FILE_WORLDS = "file-worlds-server";

    static final String NOW = "CAST(UNIX_TIMESTAMP(NOW(3)) * 1000 AS SIGNED)";

    private GardenDatabase() {
    }

    /**
     * Who has a Garden.
     *
     * @param server blank when nobody does
     * @param age    milliseconds since the server last said it is still there
     */
    record Host(String server, String run, long epoch, long age) {

        boolean isFree() {
            return server.isEmpty();
        }
    }

    record Text(long version, @Nullable String text) {
    }

    /** This server: its name, and this start of it. */
    record Self(String server, String run) {
    }

    static void createTables(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS royalgarden_meta (k VARCHAR(64) NOT NULL PRIMARY KEY,"
                    + " v VARCHAR(255) NOT NULL) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            s.execute("CREATE TABLE IF NOT EXISTS royalgarden_gardens (garden CHAR(36) NOT NULL PRIMARY KEY,"
                    + " player CHAR(36) NOT NULL, profile CHAR(36) NULL, was_profile CHAR(36) NULL,"
                    + " deleting VARCHAR(255) NULL, gone TINYINT NOT NULL DEFAULT 0, world TINYINT NOT NULL DEFAULT 0,"
                    + " last_played BIGINT NOT NULL DEFAULT 0, updated_at BIGINT NOT NULL,"
                    + " UNIQUE KEY royalgarden_owner (player, profile), KEY royalgarden_updated (updated_at))"
                    + " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            s.execute("CREATE TABLE IF NOT EXISTS royalgarden_records (garden CHAR(36) NOT NULL, kind VARCHAR(16) NOT NULL,"
                    + " version BIGINT NOT NULL, contents MEDIUMTEXT NULL, updated_at BIGINT NOT NULL,"
                    + " PRIMARY KEY (garden, kind)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            s.execute("CREATE TABLE IF NOT EXISTS royalgarden_hosts (garden CHAR(36) NOT NULL PRIMARY KEY,"
                    + " server_id VARCHAR(64) NOT NULL DEFAULT '', run_id CHAR(36) NOT NULL DEFAULT '',"
                    + " epoch BIGINT NOT NULL DEFAULT 0, renewed_at BIGINT NOT NULL DEFAULT 0,"
                    + " wanted_by VARCHAR(64) NOT NULL DEFAULT '', wanted_at BIGINT NOT NULL DEFAULT 0,"
                    + " KEY royalgarden_server (server_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            s.execute("CREATE TABLE IF NOT EXISTS royalgarden_tasks (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,"
                    + " player CHAR(36) NOT NULL, from_profile CHAR(36) NOT NULL, to_profile CHAR(36) NOT NULL,"
                    + " UNIQUE KEY royalgarden_task (player, from_profile)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        }
        String schema = meta(c, "schema");
        if (schema == null) {
            setMeta(c, "schema", String.valueOf(SCHEMA));
            setExported(c, false);                     // always there, see isExported
        } else if (Integer.parseInt(schema) > SCHEMA) {
            throw new SQLException("the Garden tables were written by a newer RoyalGarden (version " + schema
                    + " of the tables, this one knows " + SCHEMA + "); update RoyalGarden on this server");
        }
    }

    // ---- meta ----

    static @Nullable String meta(Connection c, String key) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT v FROM royalgarden_meta WHERE k = ?")) {
            s.setString(1, key);
            try (ResultSet row = s.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    static void setMeta(Connection c, String key, String value) throws SQLException {
        run(c, "INSERT INTO royalgarden_meta (k, v) VALUES (?, ?) ON DUPLICATE KEY UPDATE v = VALUES(v)", key, value);
    }

    /**
     * Whether the Gardens were moved out of this database. The row stays locked against {@link #setExported} until the
     * transaction ends, so nobody takes a Garden while it is being moved out.
     */
    static boolean isExported(Connection c) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT v FROM royalgarden_meta WHERE k = ? LOCK IN SHARE MODE")) {
            s.setString(1, EXPORTED);
            try (ResultSet row = s.executeQuery()) {
                return row.next() && !row.getString(1).isEmpty();
            }
        }
    }

    static void setExported(Connection c, boolean exported) throws SQLException {
        setMeta(c, EXPORTED, exported ? String.valueOf(now(c)) : "");
    }

    // ---- hosts ----

    /** Locks the Garden's row until the transaction ends. Null if no server ever had it. */
    static @Nullable Host lock(Connection c, UUID garden) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT server_id, run_id, epoch, " + NOW + " - renewed_at"
                + " FROM royalgarden_hosts WHERE garden = ? FOR UPDATE")) {
            s.setString(1, garden.toString());
            try (ResultSet row = s.executeQuery()) {
                return row.next() ? new Host(row.getString(1), row.getString(2), row.getLong(3), row.getLong(4)) : null;
            }
        }
    }

    /** As {@link #lock}, adding the row first if there is none. */
    static Host lockOrAdd(Connection c, UUID garden) throws SQLException {
        Host host = lock(c, garden);
        if (host == null) {
            run(c, "INSERT IGNORE INTO royalgarden_hosts (garden) VALUES (?)", garden);
            host = lock(c, garden);
        }
        return host;
    }

    /** Only with the row locked. */
    static void take(Connection c, UUID garden, Self self, long epoch) throws SQLException {
        run(c, "UPDATE royalgarden_hosts SET server_id = ?, run_id = ?, epoch = ?, renewed_at = " + NOW
                + ", wanted_by = '', wanted_at = 0 WHERE garden = ?", self.server(), self.run(), epoch, garden);
    }

    static boolean isOurs(@Nullable Host host, Self self, long epoch) {
        return host != null && host.server().equals(self.server()) && host.run().equals(self.run())
                && host.epoch() == epoch;
    }

    static void free(Connection c, UUID garden, Self self, long epoch) throws SQLException {
        run(c, "UPDATE royalgarden_hosts SET server_id = '', run_id = '', wanted_by = '', wanted_at = 0"
                + " WHERE garden = ? AND server_id = ? AND run_id = ? AND epoch = ?",
                garden, self.server(), self.run(), epoch);
    }

    /** Says we are still here, for every Garden we have; returns those, with their epochs. */
    static Map<UUID, Long> renew(Connection c, Self self) throws SQLException {
        run(c, "UPDATE royalgarden_hosts SET renewed_at = " + NOW + " WHERE server_id = ? AND run_id = ?",
                self.server(), self.run());
        Map<UUID, Long> ours = new HashMap<>();
        try (PreparedStatement s = c.prepareStatement(
                "SELECT garden, epoch FROM royalgarden_hosts WHERE server_id = ? AND run_id = ?")) {
            s.setString(1, self.server());
            s.setString(2, self.run());
            try (ResultSet row = s.executeQuery()) {
                while (row.next()) {
                    ours.put(UUID.fromString(row.getString(1)), row.getLong(2));
                }
            }
        }
        return ours;
    }

    static void want(Connection c, UUID garden, Self self) throws SQLException {
        run(c, "UPDATE royalgarden_hosts SET wanted_by = ?, wanted_at = " + NOW + " WHERE garden = ? AND server_id <> ''",
                self.server(), garden);
    }

    /** The Gardens we have that another server asked for lately. */
    static List<UUID> wanted(Connection c, Self self, long withinMillis) throws SQLException {
        List<UUID> out = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement("SELECT garden FROM royalgarden_hosts WHERE server_id = ?"
                + " AND run_id = ? AND wanted_by <> '' AND wanted_at > " + NOW + " - ?")) {
            s.setString(1, self.server());
            s.setString(2, self.run());
            s.setLong(3, withinMillis);
            try (ResultSet row = s.executeQuery()) {
                while (row.next()) {
                    out.add(UUID.fromString(row.getString(1)));
                }
            }
        }
        return out;
    }

    /** Servers other than this start of ours that have a Garden and were heard of lately. */
    static List<Host> others(Connection c, Self self, long withinMillis) throws SQLException {
        List<Host> out = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement("SELECT server_id, run_id, MAX(epoch), MIN(" + NOW + " - renewed_at)"
                + " FROM royalgarden_hosts WHERE server_id <> '' AND run_id <> ? AND renewed_at > " + NOW
                + " - ? GROUP BY server_id, run_id")) {
            s.setString(1, self.run());
            s.setLong(2, withinMillis);
            try (ResultSet row = s.executeQuery()) {
                while (row.next()) {
                    out.add(new Host(row.getString(1), row.getString(2), row.getLong(3), row.getLong(4)));
                }
            }
        }
        return out;
    }

    // ---- records ----

    static Map<Kind, Text> records(Connection c, UUID garden) throws SQLException {
        return records(c, List.of(garden)).getOrDefault(garden, Map.of());
    }

    static Map<UUID, Map<Kind, Text>> records(Connection c, Collection<UUID> gardens) throws SQLException {
        Map<UUID, Map<Kind, Text>> out = new HashMap<>();
        if (gardens.isEmpty()) {
            return out;
        }
        String marks = String.join(",", java.util.Collections.nCopies(gardens.size(), "?"));
        try (PreparedStatement s = c.prepareStatement(
                "SELECT garden, kind, version, contents FROM royalgarden_records WHERE garden IN (" + marks + ")")) {
            int i = 1;
            for (UUID garden : gardens) {
                s.setString(i++, garden.toString());
            }
            try (ResultSet row = s.executeQuery()) {
                while (row.next()) {
                    Kind kind = Kind.of(row.getString(2));
                    if (kind != null) {
                        out.computeIfAbsent(UUID.fromString(row.getString(1)), id -> new EnumMap<>(Kind.class))
                                .put(kind, new Text(row.getLong(3), row.getString(4)));
                    }
                }
            }
        }
        return out;
    }

    /** Only a newer version replaces what is there. The caller has checked who has the Garden. */
    static void save(Connection c, UUID garden, Kind kind, long version, @Nullable String text) throws SQLException {
        // left to right: contents is decided while version is still the old one
        run(c, "INSERT INTO royalgarden_records (garden, kind, version, contents, updated_at) VALUES (?, ?, ?, ?, " + NOW
                + ") ON DUPLICATE KEY UPDATE contents = IF(version < VALUES(version), VALUES(contents), contents),"
                + " updated_at = IF(version < VALUES(version), VALUES(updated_at), updated_at),"
                + " version = GREATEST(version, VALUES(version))", garden, kind.folder(), version, text);
    }

    // ---- gardens ----

    private static final String ROW = "SELECT garden, player, profile, was_profile, deleting, gone, world, last_played,"
            + " updated_at FROM royalgarden_gardens ";

    static List<GardenRow> all(Connection c) throws SQLException {
        return rows(c, ROW + "WHERE gone = 0");
    }

    static List<GardenRow> changedSince(Connection c, long when) throws SQLException {
        return rows(c, ROW + "WHERE updated_at >= ?", when);
    }

    static List<GardenRow> ofPlayer(Connection c, UUID player) throws SQLException {
        return rows(c, ROW + "WHERE player = ?", player);
    }

    static @Nullable GardenRow row(Connection c, UUID garden) throws SQLException {
        List<GardenRow> found = rows(c, ROW + "WHERE garden = ?", garden);
        return found.isEmpty() ? null : found.getFirst();
    }

    static long now(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet row = s.executeQuery("SELECT " + NOW)) {
            row.next();
            return row.getLong(1);
        }
    }

    // always later than before, so a reader can tell which of two copies of a row is newer
    private static final String TOUCH = "updated_at = GREATEST(updated_at + 1, " + NOW + ")";

    /**
     * Makes sure the Garden is recorded as this player's on this profile.
     *
     * @return false if it, or that profile, is taken: what we know of the player is out of date
     */
    static boolean own(Connection c, UUID garden, UUID player, UUID profile) throws SQLException {
        GardenRow row = row(c, garden);
        try {
            if (row == null) {
                run(c, "INSERT INTO royalgarden_gardens (garden, player, profile, updated_at) VALUES (?, ?, ?, " + NOW + ")",
                        garden, player, profile);
                return true;
            }
            if (!row.player().equals(player)) {
                return false;
            }
            if (row.gone()) {                          // the same profile again after its Garden was deleted
                run(c, "UPDATE royalgarden_gardens SET profile = ?, was_profile = NULL, deleting = NULL, gone = 0,"
                        + " world = 0, " + TOUCH + " WHERE garden = ?", profile, garden);
                return true;
            }
            if (row.deleting() != null) {
                return false;
            }
            if (row.profile() == null) {               // from before Gardens belonged to profiles
                run(c, "UPDATE royalgarden_gardens SET profile = ?, " + TOUCH + " WHERE garden = ?", profile, garden);
                return true;
            }
            return row.profile().equals(profile);
        } catch (SQLException failed) {
            if (Link.isDuplicate(failed)) {
                return false;
            }
            throw failed;
        }
    }

    static void played(Connection c, UUID garden) throws SQLException {
        run(c, "UPDATE royalgarden_gardens SET last_played = " + NOW + ", " + TOUCH + " WHERE garden = ?", garden);
    }

    static void world(Connection c, UUID garden, boolean exists) throws SQLException {
        run(c, "UPDATE royalgarden_gardens SET world = ?, " + TOUCH + " WHERE garden = ?", exists ? 1 : 0, garden);
    }

    /** From here on it is nobody's, and is deleted by the next server that can. */
    static void markDeleting(Connection c, UUID player, UUID profile, String why) throws SQLException {
        run(c, "UPDATE royalgarden_gardens SET was_profile = profile, profile = NULL, deleting = ?, " + TOUCH
                + " WHERE player = ? AND profile = ? AND gone = 0", why, player, profile);
    }

    static void gone(Connection c, UUID garden) throws SQLException {
        run(c, "UPDATE royalgarden_gardens SET was_profile = COALESCE(was_profile, profile), profile = NULL, gone = 1,"
                + " world = 0, " + TOUCH + " WHERE garden = ?", garden);
    }

    /** Gives a Garden to a profile; {@code other}, the one that is there, goes to the profile it came from. */
    static void move(Connection c, UUID garden, @Nullable UUID from, UUID to, @Nullable UUID other) throws SQLException {
        if (other != null) {
            // a player's profile can only be on one row at any moment
            run(c, "UPDATE royalgarden_gardens SET profile = NULL, " + TOUCH + " WHERE garden = ?", other);
        }
        run(c, "UPDATE royalgarden_gardens SET profile = ?, " + TOUCH + " WHERE garden = ?", to, garden);
        if (other != null) {
            run(c, "UPDATE royalgarden_gardens SET profile = ?, " + TOUCH + " WHERE garden = ?", from, other);
        }
    }

    private static List<GardenRow> rows(Connection c, String sql, Object... values) throws SQLException {
        List<GardenRow> out = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement(sql)) {
            fill(s, values);
            try (ResultSet row = s.executeQuery()) {
                while (row.next()) {
                    out.add(new GardenRow(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(2)),
                            id(row.getString(3)), id(row.getString(4)), row.getString(5), row.getInt(6) != 0,
                            row.getInt(7) != 0, row.getLong(8), row.getLong(9)));
                }
            }
        }
        return out;
    }

    // ---- tasks: a coop member who was paid out, whose Garden has yet to follow ----

    static void addTask(Connection c, UUID player, UUID from, UUID to) throws SQLException {
        run(c, "INSERT INTO royalgarden_tasks (player, from_profile, to_profile) VALUES (?, ?, ?)"
                + " ON DUPLICATE KEY UPDATE to_profile = VALUES(to_profile)", player, from, to);
    }

    static List<GardenTask> tasks(Connection c, UUID player) throws SQLException {
        List<GardenTask> out = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement(
                "SELECT id, from_profile, to_profile FROM royalgarden_tasks WHERE player = ? ORDER BY id")) {
            s.setString(1, player.toString());
            try (ResultSet row = s.executeQuery()) {
                while (row.next()) {
                    out.add(new GardenTask(row.getLong(1), player, UUID.fromString(row.getString(2)),
                            UUID.fromString(row.getString(3))));
                }
            }
        }
        return out;
    }

    static void finish(Connection c, long task) throws SQLException {
        run(c, "DELETE FROM royalgarden_tasks WHERE id = ?", task);
    }

    // ---- helpers ----

    static int run(Connection c, String sql, Object... values) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(sql)) {
            fill(s, values);
            return s.executeUpdate();
        }
    }

    private static void fill(PreparedStatement s, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            Object value = values[i];
            if (value instanceof UUID id) {
                s.setString(i + 1, id.toString());
            } else {
                s.setObject(i + 1, value);
            }
        }
    }

    private static @Nullable UUID id(@Nullable String raw) {
        return raw == null ? null : UUID.fromString(raw);
    }
}
