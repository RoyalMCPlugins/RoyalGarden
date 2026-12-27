package com.mystipixel.royalgarden.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests on a real MySQL or MariaDB. Annotate each class with {@code @EnabledIfEnvironmentVariable}, so it runs when RSB_TEST_MYSQL_PORT is set; RSB_TEST_MYSQL_USER and
 * RSB_TEST_MYSQL_PASSWORD default to root without a password. The user needs CREATE DATABASE: every test gets a
 * database of its own and drops it afterwards.
 */
public abstract class DatabaseTest {

    /** Everything about 30 times faster than on a server. */
    protected static final DatabaseRecords.Timing FAST =
            new DatabaseRecords.Timing(200, 1_500, 2_500, 500, 50, 100, 1_000, 100, 1_500);

    @TempDir
    protected File folder;
    protected String database;
    protected final List<String> log = java.util.Collections.synchronizedList(new ArrayList<>());
    protected final Logger logger = Logger.getAnonymousLogger();
    private final List<AutoCloseable> open = new ArrayList<>();

    @BeforeEach
    void createDatabase() throws Exception {
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                log.add(record.getLevel() + " " + record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        database = "sdb_gardentest_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        admin("CREATE DATABASE " + database + " CHARACTER SET utf8mb4");
    }

    @AfterEach
    void dropDatabase() throws Exception {
        for (AutoCloseable closeable : open.reversed()) {
            closeable.close();
        }
        admin("DROP DATABASE IF EXISTS " + database);
    }

    protected static int port() {
        return Integer.parseInt(System.getenv("RSB_TEST_MYSQL_PORT"));
    }

    protected SqlSettings settings(int port) {
        return new SqlSettings("127.0.0.1", port, database, System.getenv().getOrDefault("RSB_TEST_MYSQL_USER", "root"),
                System.getenv().getOrDefault("RSB_TEST_MYSQL_PASSWORD", ""), SqlSettings.DEFAULT_PROPERTIES);
    }

    private void admin(String sql) throws SQLException {
        SqlSettings all = settings(port());
        try (Connection c = new SqlSettings(all.host(), all.port(), "", all.username(), all.password(),
                all.properties()).connect(); var s = c.createStatement()) {
            s.execute(sql);
        }
    }

    protected interface Query<T> {
        T run(Connection connection) throws SQLException;
    }

    protected <T> T sql(Query<T> query) throws SQLException {
        try (Connection c = settings(port()).connect()) {
            return query.run(c);
        }
    }

    protected <T extends AutoCloseable> T closing(T what) {
        open.add(what);
        return what;
    }

    protected File dir(String name) {
        File dir = new File(folder, name);
        dir.mkdirs();
        return dir;
    }

    /** A server on its own folder, started. */
    protected DatabaseRecords server(String name) throws Exception {
        return server(name, port());
    }

    protected DatabaseRecords server(String name, int port) throws Exception {
        new StorageMove(settings(port()), dir(name), name, logger, FAST).prepare(java.util.Set.of(), false);
        DatabaseRecords records = new DatabaseRecords(settings(port), dir(name), name, logger, FAST);
        open.add(records::close);
        records.start();
        return records;
    }

    protected static <T> T get(CompletableFuture<T> future) throws Exception {
        return future.get(15, TimeUnit.SECONDS);
    }

    protected static void await(String what, BooleanSupplier until) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (!until.getAsBoolean() && System.nanoTime() < end) {
            Thread.sleep(5);
        }
        assertTrue(until.getAsBoolean(), what);
    }

    protected boolean logged(String part) {
        synchronized (log) {
            return log.stream().anyMatch(line -> line.contains(part));
        }
    }
}
