package com.mystipixel.royalgarden.storage;

import com.mystipixel.royalgarden.storage.GardenDatabase.Host;
import com.mystipixel.royalgarden.storage.GardenDatabase.Self;
import com.mystipixel.royalgarden.storage.GardenDatabase.Text;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * {@code storage.type: mysql}. A Garden must be {@link #claim claimed} before it can be read or changed; from then on
 * its texts are in memory here and no other server can have it, until it is {@link #release released} or lost.
 *
 * <p>The main thread never waits for the database. {@link #writeNow} puts the text in a file ({@link Spool}) and
 * returns; a thread of our own then sends it, normally within milliseconds, and removes the file. While the database
 * can't be reached {@link #mayPay} soon says no, so what could be lost with this server stays small.
 *
 * <p>Threads: <i>work</i> does everything about Gardens we have, in order; <i>beat</i> only says we are still here and
 * looks for news, so a slow save never costs us a Garden; <i>bulk</i> does what may take long and what is only looked at.
 */
public final class DatabaseRecords implements GardenRecords {

    /**
     * How long things may take; shorter in tests.
     *
     * @param unsentMax nothing is paid for after this long without word from the database, or with an unsent change
     */
    public record Timing(long renewEvery, long validFor, long takeOverAfter, long unsentMax, long lookEvery,
                         long newsEvery, long wantedFor, long retryEvery, long stopWait) {

        public static final Timing NORMAL = new Timing(10_000, 60_000, 90_000, 3_000, 1_000, 5_000, 15_000, 2_000,
                15_000);
    }

    /** How {@link #claim} went. */
    public sealed interface Claim {
        /**
         * It is ours.
         *
         * @param row null for a Garden nobody recorded
         */
        record Ours(@Nullable GardenRow row) implements Claim {
        }

        /** Another server has it, and was asked to let go of it. */
        record Elsewhere(String server) implements Claim {
        }

        /** The Garden or the profile is somebody else's by now; read the player's rows again. */
        record Outdated() implements Claim {
        }
    }

    /** Told off the main thread. */
    public interface Listener {
        /** Another server has it now: whatever is here of it must go unsaved. Then call {@link #forget}. */
        void lost(UUID garden);

        /** Another server asks for these. */
        void wanted(List<UUID> gardens);

        /** Rows that changed on any server. */
        void changed(List<GardenRow> rows);
    }

    private enum State { CLAIMING, HELD, RELEASING, LOST }

    private static final class Rec {
        private String text;
        private long version;
        private long sent;
        // when the oldest change not in the database yet was made; 0 if there is none
        private long since;
        private boolean inFile;

        boolean unsent() {
            return version > sent;
        }
    }

    // guarded by itself, except the futures' completion
    private static final class Hold {
        private final UUID garden;
        private State state = State.CLAIMING;
        private long epoch;
        private long goodNanos;
        private long goodMillis;
        private long heldSince;
        private GardenRow row;
        private boolean world;
        // its world was saved, and the database has yet to be told
        private boolean worldUnsent;
        private final Map<Kind, Rec> records = new EnumMap<>(Kind.class);
        private CompletableFuture<Claim> claiming = new CompletableFuture<>();
        private final CompletableFuture<Void> over = new CompletableFuture<>();
        private boolean shipping;

        Hold(UUID garden) {
            this.garden = garden;
        }

        Rec record(Kind kind) {
            return records.computeIfAbsent(kind, k -> new Rec());
        }

        boolean unsent() {
            return records.values().stream().anyMatch(Rec::unsent);
        }
    }

    private record Peek(Map<Kind, Text> texts, long at) {
    }

    private static final long PEEK_MILLIS = 30_000;
    private static final long PEEK_KEEP_MILLIS = 10 * 60_000;

    private final SqlSettings settings;
    private final File folder;
    private final Logger logger;
    private final Timing timing;
    private final Self self;
    private final RunFile run;
    private final Spool spool;

    private final Map<UUID, Hold> holds = new ConcurrentHashMap<>();
    private final Map<UUID, Peek> peeks = new ConcurrentHashMap<>();
    private final Map<UUID, Long> peekUsed = new ConcurrentHashMap<>();
    private final Set<UUID> toPeek = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean peeking = new AtomicBoolean();

    private final Link workLink;
    private final Link beatLink;
    private final Link bulkLink;
    private final Link guardLink;
    private final ScheduledExecutorService work = thread("Work");
    private final ScheduledExecutorService beat = thread("Beat");
    private final ScheduledExecutorService bulk = thread("Bulk");

    private volatile Listener listener;
    private volatile boolean closing;
    private volatile boolean started;
    private volatile boolean unreachable;
    // when the database last answered; for paying, which stops much sooner than the hold does
    private volatile long answeredNanos;
    private volatile boolean answering;
    private long newsFrom;

    /** Opens nothing yet; {@link #start} does. Throws if another process uses the same data folder. */
    public DatabaseRecords(SqlSettings settings, File folder, String server, Logger logger, Timing timing)
            throws IOException {
        this.settings = settings;
        this.folder = folder;
        this.logger = logger;
        this.timing = timing;
        this.run = new RunFile(folder);
        this.self = new Self(server, run.id());
        this.spool = new Spool(folder, logger);
        this.workLink = new Link(settings);
        this.beatLink = new Link(settings);
        this.bulkLink = new Link(settings);
        this.guardLink = new Link(settings);
    }

    private static ScheduledExecutorService thread(String name) {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "RoyalGarden-" + name);
            thread.setDaemon(true);
            return thread;
        });
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        return executor;
    }

    public String server() {
        return self.server();
    }

    public SqlSettings settings() {
        return settings;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    // ---- start ----

    /**
     * Sends what an earlier run could not, and begins to renew and look for news. After {@link StorageMove} has made
     * the tables. Blocks; not on the main thread.
     *
     * @return every Garden's row
     */
    public List<GardenRow> start() throws SQLException, IOException {
        if (closing) {
            throw new SQLException("the server is stopping");
        }
        for (Spool.Unsent unsent : spool.left()) {
            replay(unsent);
        }
        List<Host> twins = workLink.transaction(c -> GardenDatabase.others(c, self, timing.takeOverAfter())).stream()
                .filter(host -> host.server().equals(self.server()) && !host.run().equals(run.before())).toList();
        if (!twins.isEmpty()) {
            logger.severe("Another running server is also called '" + self.server() + "'. Every server that shares"
                    + " the database needs a name of its own: set storage.server-id in RoyalSkyblock's config.yml."
                    + " (After moving this server to another folder or machine, this goes away by itself in "
                    + timing.takeOverAfter() / 1000 + " seconds.)");
        }
        List<GardenRow> rows = workLink.transaction(c -> {
            newsFrom = GardenDatabase.now(c);
            return GardenDatabase.all(c);
        });
        answered();
        if (!started) {
            started = true;
            every(timing.renewEvery(), this::renew);
            every(timing.lookEvery(), this::lookForWanted);
            every(timing.newsEvery(), this::lookForNews);
        }
        return rows;
    }

    private void every(long millis, Runnable task) {
        beat.scheduleWithFixedDelay(() -> {
            try {
                task.run();
            } catch (RuntimeException | Error failed) {
                logger.log(Level.WARNING, "Garden storage: a check failed", failed);
            }
        }, millis, millis, TimeUnit.MILLISECONDS);
    }

    private void replay(Spool.Unsent unsent) throws SQLException, IOException {
        Boolean allowed = workLink.transaction(c -> {
            Host host = GardenDatabase.lock(c, unsent.garden());
            if (host == null || host.epoch() != unsent.epoch()) {
                return false;                          // another server had it since
            }
            GardenDatabase.save(c, unsent.garden(), unsent.kind(), unsent.version(), unsent.text());
            return true;
        });
        if (allowed) {
            spool.drop(unsent.kind(), unsent.garden());
            logger.info("Garden " + unsent.garden() + ": saved a change to its " + unsent.kind().folder()
                    + " that was still unsent when the server stopped.");
        } else {
            refused(unsent);
        }
    }

    private void refused(Spool.Unsent unsent) {
        logger.warning("Garden " + unsent.garden() + ": this server's last change to its " + unsent.kind().folder()
                + " never reached the database, and another server has used the Garden since, so that change is not"
                + " applied. It is kept in " + spool.refuse(unsent) + ".");
    }

    // ---- claiming and letting go ----

    /** The Gardens this server has or is getting. */
    public Set<UUID> held() {
        Set<UUID> out = new HashSet<>();
        for (Hold hold : holds.values()) {
            synchronized (hold) {
                if (hold.state == State.HELD) {
                    out.add(hold.garden);
                }
            }
        }
        return out;
    }

    /** Those {@link Listener#lost} was told of that nobody called {@link #forget} for yet. */
    public Set<UUID> lost() {
        Set<UUID> out = new HashSet<>();
        for (Hold hold : holds.values()) {
            synchronized (hold) {
                if (hold.state == State.LOST) {
                    out.add(hold.garden);
                }
            }
        }
        return out;
    }

    /**
     * Makes a Garden this server's, and reads it. Completes on any thread, exceptionally if the database can't be
     * reached. If it is still being released it is taken again once that is done.
     *
     * @param player with {@code profile}: also record the Garden as this player's; null for one that is on record
     */
    public CompletableFuture<Claim> claim(UUID garden, @Nullable UUID player, @Nullable UUID profile) {
        while (true) {
            Hold fresh = new Hold(garden);
            Hold hold = holds.putIfAbsent(garden, fresh);
            if (hold == null) {
                onWork(() -> take(fresh, player, profile));
                return fresh.claiming;
            }
            synchronized (hold) {
                switch (hold.state) {
                    case HELD -> {
                        if (player == null) {
                            return CompletableFuture.completedFuture(new Claim.Ours(hold.row));
                        }
                        return ask(() -> record(garden, player, profile));
                    }
                    case CLAIMING -> {
                        // whoever asked first may not have said whose it is
                        return player == null ? hold.claiming : hold.claiming.thenCompose(claim ->
                                claim instanceof Claim.Ours ? claim(garden, player, profile)
                                        : CompletableFuture.completedFuture(claim));
                    }
                    default -> {
                        if (!hold.over.isDone()) {
                            return hold.over.thenCompose(done -> claim(garden, player, profile));
                        }
                    }
                }
            }
            holds.remove(garden, hold);
        }
    }

    // for a Garden we have already
    private Claim record(UUID garden, UUID player, UUID profile) throws SQLException {
        boolean[] owned = new boolean[1];
        changeNow(garden, c -> owned[0] = GardenDatabase.own(c, garden, player, profile));
        Hold hold = heldNow(garden);
        return owned[0] && hold != null ? new Claim.Ours(hold.row) : new Claim.Outdated();
    }

    private void take(Hold hold, @Nullable UUID player, @Nullable UUID profile) {
        UUID garden = hold.garden;
        long nanos = System.nanoTime();
        long millis = System.currentTimeMillis();
        try {
            if (closing) {
                throw new SQLException("the server is stopping");
            }
            Claim claim = workLink.transaction(c -> {
                if (GardenDatabase.isExported(c)) {
                    throw new SQLException("the Gardens were moved out of this database with /garden storage export");
                }
                Host host = GardenDatabase.lockOrAdd(c, garden);
                boolean before = host.server().equals(self.server())
                        && (host.run().equals(self.run()) || host.run().equals(run.before()));
                if (!host.isFree() && !before && host.age() < timing.takeOverAfter()) {
                    GardenDatabase.want(c, garden, self);
                    return new Claim.Elsewhere(host.server());
                }
                if (player != null && !GardenDatabase.own(c, garden, player, profile)) {
                    return new Claim.Outdated();
                }
                long epoch = host.epoch() + 1;
                GardenDatabase.take(c, garden, self, epoch);
                Map<Kind, Text> texts = GardenDatabase.records(c, garden);
                GardenRow row = GardenDatabase.row(c, garden);
                synchronized (hold) {
                    hold.epoch = epoch;
                    hold.row = row;
                    hold.world = row != null && row.world();
                    hold.records.clear();
                    texts.forEach((kind, text) -> {
                        Rec record = hold.record(kind);
                        record.text = text.text();
                        record.version = text.version();
                        record.sent = text.version();
                    });
                }
                return new Claim.Ours(row);
            });
            if (claim instanceof Claim.Ours) {
                synchronized (hold) {
                    hold.goodNanos = nanos;
                    hold.goodMillis = millis;
                    hold.heldSince = System.nanoTime();
                    hold.state = State.HELD;
                }
                peeks.remove(garden);
            } else {
                holds.remove(garden, hold);
            }
            reached();
            hold.claiming.complete(claim);
        } catch (SQLException | RuntimeException failed) {
            holds.remove(garden, hold);
            hold.claiming.completeExceptionally(failed);
        }
    }

    /**
     * Lets other servers have it, once everything of it is saved. Drop what is cached of it first: from now on it can't
     * be written here.
     */
    public void release(UUID garden) {
        Hold hold = holds.get(garden);
        if (hold == null) {
            return;
        }
        synchronized (hold) {
            if (hold.state != State.HELD) {
                return;
            }
            hold.state = State.RELEASING;
        }
        onWork(() -> finishRelease(hold));
    }

    private void finishRelease(Hold hold) {
        if (!ship(hold)) {
            synchronized (hold) {
                if (hold.state != State.RELEASING) {
                    return;                            // lost
                }
            }
            later(() -> finishRelease(hold));
            return;
        }
        try {
            boolean world;
            synchronized (hold) {
                world = hold.worldUnsent;
            }
            workLink.transaction(c -> {
                if (world && GardenDatabase.isOurs(GardenDatabase.lock(c, hold.garden), self, hold.epoch)) {
                    GardenDatabase.world(c, hold.garden, true);
                }
                GardenDatabase.free(c, hold.garden, self, hold.epoch);
                return null;
            });
        } catch (SQLException failed) {
            unreachable(failed);
            later(() -> finishRelease(hold));
            return;
        }
        holds.remove(hold.garden, hold);
        hold.over.complete(null);
    }

    /** After {@link Listener#lost}, once nothing of it is left on this server. It can be claimed again from now on. */
    public void forget(UUID garden) {
        Hold hold = holds.get(garden);
        if (hold == null) {
            return;
        }
        synchronized (hold) {
            if (hold.state != State.LOST) {
                return;
            }
        }
        holds.remove(garden, hold);
        hold.over.complete(null);
    }

    private void lost(Hold hold) {
        if (holds.get(hold.garden) != hold) {
            return;                                    // released, and perhaps taken again since
        }
        List<Spool.Unsent> unsent = new ArrayList<>();
        synchronized (hold) {
            if (hold.state != State.HELD && hold.state != State.RELEASING) {
                return;
            }
            boolean releasing = hold.state == State.RELEASING;
            hold.state = State.LOST;
            for (Map.Entry<Kind, Rec> entry : hold.records.entrySet()) {
                Rec record = entry.getValue();
                if (record.unsent()) {
                    unsent.add(new Spool.Unsent(entry.getKey(), hold.garden, hold.epoch, record.version, record.text));
                }
            }
            if (releasing) {
                hold.over.complete(null);              // nothing of it is left here
            }
        }
        logger.warning("Garden " + hold.garden + " was taken over by another server, because this one could not reach"
                + " the database for too long.");
        unsent.forEach(this::refused);
        Listener told = listener;
        if (told != null) {
            told.lost(hold.garden);
        }
    }

    // ---- the beat thread ----

    private boolean valid(Hold hold) {
        // both clocks: one of them may not have run while the machine was suspended
        return System.nanoTime() - hold.goodNanos < timing.validFor() * 1_000_000L
                && Math.abs(System.currentTimeMillis() - hold.goodMillis) < timing.validFor();
    }

    private void renew() {
        long nanos = System.nanoTime();
        long millis = System.currentTimeMillis();
        Map<UUID, Long> ours;
        try {
            ours = beatLink.transaction(c -> GardenDatabase.renew(c, self));
        } catch (SQLException failed) {
            unreachable(failed);
            return;
        }
        ours.forEach((garden, epoch) -> {
            if (!holds.containsKey(garden)) {
                onWork(() -> freeUnused(garden, epoch));
            }
        });
        for (Hold hold : holds.values()) {
            boolean gone;
            synchronized (hold) {
                if ((hold.state != State.HELD && hold.state != State.RELEASING) || hold.heldSince - nanos > 0) {
                    continue;                          // not ours yet when we asked
                }
                Long epoch = ours.get(hold.garden);
                gone = epoch == null || epoch != hold.epoch;
                if (!gone) {
                    hold.goodNanos = nanos;
                    hold.goodMillis = millis;
                }
            }
            if (gone) {
                // a release that finished meanwhile looks the same from here, so the work thread decides
                onWork(() -> check(hold));
            }
        }
    }

    // The database says we have it and we don't: the answer to our claim got lost.
    private void freeUnused(UUID garden, long epoch) {
        if (holds.containsKey(garden)) {
            return;                                    // being claimed again; that comes after this
        }
        try {
            workLink.transaction(c -> {
                GardenDatabase.free(c, garden, self, epoch);
                return null;
            });
        } catch (SQLException failed) {
            unreachable(failed);
        }
    }

    private void check(Hold hold) {
        synchronized (hold) {
            if ((hold.state != State.HELD && hold.state != State.RELEASING) || holds.get(hold.garden) != hold) {
                return;
            }
        }
        try {
            if (!workLink.transaction(c -> GardenDatabase.isOurs(GardenDatabase.lock(c, hold.garden), self, hold.epoch))) {
                lost(hold);
            }
        } catch (SQLException failed) {
            unreachable(failed);                       // the next renewal asks again
        }
    }

    private void lookForWanted() {
        try {
            List<UUID> wanted = beatLink.transaction(c -> GardenDatabase.wanted(c, self, timing.wantedFor()));
            answered();
            Listener told = listener;
            if (told != null && !wanted.isEmpty()) {
                told.wanted(wanted);
            }
        } catch (SQLException failed) {
            unreachable(failed);
        }
    }

    // reads a little further back than it has to: a slow transaction shows up later than its time
    private static final long OVERLAP_MILLIS = 30_000;

    private void lookForNews() {
        try {
            List<GardenRow> rows = beatLink.transaction(c -> {
                long now = GardenDatabase.now(c);
                List<GardenRow> changed = GardenDatabase.changedSince(c, newsFrom - OVERLAP_MILLIS);
                newsFrom = now;
                return changed;
            });
            Listener told = listener;
            if (told != null && !rows.isEmpty()) {
                told.changed(rows);
            }
        } catch (SQLException failed) {
            unreachable(failed);
        }
    }

    private void answered() {
        answeredNanos = System.nanoTime();
        answering = true;
    }

    // not for one Garden's trouble, such as a text that is too long
    private static boolean isOutage(Throwable why) {
        for (Throwable t = why; t != null; t = t.getCause()) {
            if (t instanceof IOException || t instanceof SQLTransientConnectionException
                    || t instanceof SQLRecoverableException
                    || t instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("08")) {
                return true;
            }
        }
        return false;
    }

    private void unreachable(Exception why) {
        if (isOutage(why)) {
            answering = false;
        }
        if (!unreachable && !closing) {
            unreachable = true;
            logger.warning("The Garden database can't be reached (" + why.getMessage() + "). Changes are kept here"
                    + " until it can; purchases and rewards wait.");
        }
    }

    private void reached() {
        answered();
        if (unreachable) {
            unreachable = false;
            logger.info("The Garden database can be reached again.");
        }
    }

    // ---- saving ----

    // All unsent texts of one Garden in one transaction. False if some are still unsent.
    private boolean ship(Hold hold) {
        Map<Kind, Rec> batch = new EnumMap<>(Kind.class);
        synchronized (hold) {
            hold.shipping = false;
            if (hold.state != State.HELD && hold.state != State.RELEASING) {
                return false;
            }
            hold.records.forEach((kind, record) -> {
                if (record.unsent()) {
                    Rec copy = new Rec();
                    copy.text = record.text;
                    copy.version = record.version;
                    batch.put(kind, copy);
                }
            });
        }
        if (batch.isEmpty()) {
            return true;
        }
        boolean ours;
        try {
            ours = workLink.transaction(c -> {
                if (!GardenDatabase.isOurs(GardenDatabase.lock(c, hold.garden), self, hold.epoch)) {
                    return false;
                }
                for (Map.Entry<Kind, Rec> entry : batch.entrySet()) {
                    GardenDatabase.save(c, hold.garden, entry.getKey(), entry.getValue().version, entry.getValue().text);
                }
                return true;
            });
        } catch (SQLException failed) {
            unreachable(failed);
            keep(hold);
            return false;
        }
        if (!ours) {
            lost(hold);
            return false;
        }
        reached();
        synchronized (hold) {
            batch.forEach((kind, sent) -> {
                Rec record = hold.record(kind);
                record.sent = Math.max(record.sent, sent.version);
                if (record.unsent()) {
                    // changed again meanwhile; at the earliest just now
                    record.since = System.nanoTime();
                    return;
                }
                record.since = 0;
                if (record.inFile) {
                    try {
                        spool.drop(kind, hold.garden);
                        record.inFile = false;
                    } catch (IOException failed) {
                        // sent again on the next start, where it changes nothing
                        logger.log(Level.WARNING, "Could not remove a sent change of Garden " + hold.garden, failed);
                    }
                }
            });
            return !hold.unsent();
        }
    }

    // What could not be sent goes into files, so it outlives this server.
    private void keep(Hold hold) {
        synchronized (hold) {
            if (hold.state != State.HELD && hold.state != State.RELEASING) {
                return;
            }
            for (Map.Entry<Kind, Rec> entry : hold.records.entrySet()) {
                Rec record = entry.getValue();
                if (!record.unsent()) {
                    continue;
                }
                try {
                    spool.put(new Spool.Unsent(entry.getKey(), hold.garden, hold.epoch, record.version, record.text));
                    record.inFile = true;
                } catch (IOException failed) {
                    logger.log(Level.SEVERE, "Could not keep an unsent change to Garden " + hold.garden, failed);
                }
            }
        }
    }

    private void shipSoon(Hold hold) {
        synchronized (hold) {
            if (hold.shipping) {
                return;
            }
            hold.shipping = true;
        }
        onWork(() -> shipOrRetry(hold));
    }

    private void shipOrRetry(Hold hold) {
        if (!ship(hold)) {
            synchronized (hold) {
                if (hold.state != State.HELD || hold.shipping) {
                    return;                            // a release sends for itself
                }
                hold.shipping = true;
            }
            later(() -> shipOrRetry(hold));
        }
    }

    private void onWork(Runnable task) {
        try {
            work.execute(task);
        } catch (RejectedExecutionException stopped) {
            // everything unsent was put into files by close()
        }
    }

    private void later(Runnable task) {
        try {
            work.schedule(task, closing ? 200 : timing.retryEvery(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopped) {
            // as above
        }
    }

    private @Nullable Hold heldNow(@Nullable UUID garden) {
        Hold hold = garden == null ? null : holds.get(garden);
        if (hold == null) {
            return null;
        }
        synchronized (hold) {
            return hold.state == State.HELD ? hold : null;
        }
    }

    @Override
    public boolean ready(UUID garden) {
        return heldNow(garden) != null;
    }

    @Override
    public boolean mayPay(UUID garden) {
        Hold hold = heldNow(garden);
        if (hold == null) {
            return false;
        }
        synchronized (hold) {
            return hold.state == State.HELD && !closing && canSave(hold);
        }
    }

    private boolean canSave(Hold hold) {
        long now = System.nanoTime();
        if (!valid(hold) || !answering || now - answeredNanos > timing.unsentMax() * 1_000_000L) {
            return false;
        }
        for (Rec record : hold.records.values()) {
            if (record.unsent() && now - record.since > timing.unsentMax() * 1_000_000L) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void write(Kind kind, UUID garden, String text, Runnable onFailure) {
        Hold hold = heldNow(garden);
        if (hold != null) {
            synchronized (hold) {
                if (hold.state == State.HELD) {
                    change(hold.record(kind), text);
                    shipSoon(hold);
                    return;
                }
            }
        }
        if (onFailure != null) {
            onFailure.run();
        }
    }

    private static void change(Rec record, @Nullable String text) {
        if (!record.unsent()) {
            record.since = System.nanoTime();
        }
        record.text = text;
        record.version++;
    }

    @Override
    public void writeNow(Kind kind, UUID garden, String text) throws IOException {
        Hold hold = heldNow(garden);
        if (hold == null) {
            throw new IOException("this server does not have the Garden");
        }
        synchronized (hold) {
            if (hold.state != State.HELD) {
                throw new IOException("this server does not have the Garden");
            }
            if (!canSave(hold)) {
                throw new IOException("the database can't be reached");
            }
            Rec record = hold.record(kind);
            spool.put(new Spool.Unsent(kind, garden, hold.epoch, record.version + 1, text));
            record.inFile = true;
            change(record, text);
        }
        shipSoon(hold);
    }

    @Override
    public CompletableFuture<Void> sent(UUID garden) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Hold hold = heldNow(garden);
        onWork(() -> tellSent(garden, hold, done));
        return done;
    }

    private void tellSent(UUID garden, @Nullable Hold hold, CompletableFuture<Void> done) {
        if (hold == null || heldNow(garden) != hold) {
            done.completeExceptionally(new IOException("this server does not have Garden " + garden));
        } else if (ship(hold)) {
            done.complete(null);
        } else {
            later(() -> tellSent(garden, hold, done));
        }
    }

    @Override
    public @Nullable String load(Kind kind, UUID garden) throws IOException {
        Hold hold = heldNow(garden);
        if (hold == null) {
            throw new IOException("this server does not have the Garden");
        }
        synchronized (hold) {
            Rec record = hold.records.get(kind);
            return record == null ? null : record.text;
        }
    }

    @Override
    public boolean exists(Kind kind, UUID garden) {
        Hold hold = heldNow(garden);
        if (hold != null) {
            synchronized (hold) {
                Rec record = hold.records.get(kind);
                return record != null && record.text != null;
            }
        }
        return peek(kind, garden) != null;
    }

    @Override
    public void reset(Kind kind, UUID garden) {
        Hold hold = heldNow(garden);
        if (hold == null) {
            return;
        }
        synchronized (hold) {
            Rec record = hold.record(kind);
            if (record.text == null) {
                return;
            }
            aside(kind, garden, record.text, "reset");
            change(record, null);
        }
        shipSoon(hold);
    }

    @Override
    public void remove(Kind kind, UUID garden) throws IOException {
        Hold hold = heldNow(garden);
        if (hold == null) {
            throw new IOException("this server does not have Garden " + garden);
        }
        synchronized (hold) {
            if (hold.record(kind).text == null) {
                return;
            }
            change(hold.record(kind), null);
        }
        shipSoon(hold);
    }

    @Override
    public String keepBroken(Kind kind, UUID garden) {
        Hold hold = heldNow(garden);
        if (hold == null) {
            return "(nothing)";
        }
        synchronized (hold) {
            Rec record = hold.records.get(kind);
            return record == null || record.text == null ? "(nothing)" : aside(kind, garden, record.text, "broken");
        }
    }

    private String aside(Kind kind, UUID garden, String text, String why) {
        Path file = folder.toPath().resolve("kept").resolve(kind.folder() + "-" + garden + ".yml." + why + "-"
                + System.currentTimeMillis());
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException failed) {
            logger.log(Level.WARNING, "Could not keep a copy of Garden " + garden + "'s " + kind.folder()
                    + ". Its text was:\n" + text, failed);
        }
        return "kept/" + file.getFileName();
    }

    // ---- looking at Gardens other servers may have ----

    @Override
    public boolean known(UUID garden) {
        if (heldNow(garden) != null) {
            return true;
        }
        long now = System.currentTimeMillis();
        peekUsed.put(garden, now);
        Peek peek = peeks.get(garden);
        if ((peek == null || now - peek.at() > PEEK_MILLIS) && started && !closing) {
            toPeek.add(garden);
            peekSoon(50);
        }
        return peek != null;
    }

    private void peekSoon(long millis) {
        if (closing || toPeek.isEmpty() || !peeking.compareAndSet(false, true)) {
            return;
        }
        try {
            bulk.schedule(this::fetchPeeks, millis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopped) {
            // no more placeholders to answer
        }
    }

    private void fetchPeeks() {
        List<UUID> batch = new ArrayList<>(toPeek);
        batch = batch.subList(0, Math.min(batch.size(), 200));
        long now = System.currentTimeMillis();
        try {
            List<UUID> asked = batch;
            Map<UUID, Map<Kind, Text>> found = bulkLink.transaction(c -> GardenDatabase.records(c, asked));
            for (UUID garden : asked) {
                peeks.put(garden, new Peek(found.getOrDefault(garden, Map.of()), now));
            }
            peeks.keySet().removeIf(garden -> now - peekUsed.getOrDefault(garden, 0L) > PEEK_KEEP_MILLIS);
            peekUsed.values().removeIf(used -> now - used > PEEK_KEEP_MILLIS);
            asked.forEach(toPeek::remove);
        } catch (SQLException failed) {
            unreachable(failed);
        } finally {
            peeking.set(false);
        }
        peekSoon(unreachable ? timing.retryEvery() : 50);
    }

    @Override
    public @Nullable String peek(Kind kind, UUID garden) {
        Hold hold = heldNow(garden);
        if (hold != null) {
            synchronized (hold) {
                Rec record = hold.records.get(kind);
                return record == null ? null : record.text;
            }
        }
        Peek peek = peeks.get(garden);
        Text text = peek == null ? null : peek.texts().get(kind);
        return text == null ? null : text.text();
    }

    // ---- worlds ----

    /** Whether the Garden's world was ever saved, so not finding it means that something is wrong. */
    public boolean hadWorld(UUID garden) {
        Hold hold = heldNow(garden);
        return hold != null && hold.world;
    }

    /** Its world is in the world store now. */
    public void worldSaved(UUID garden) {
        Hold hold = heldNow(garden);
        if (hold == null || hold.world) {
            return;
        }
        synchronized (hold) {
            hold.world = true;
            hold.worldUnsent = true;
        }
        onWork(() -> recordWorld(hold));
    }

    private void recordWorld(Hold hold) {
        synchronized (hold) {
            if (hold.state != State.HELD || !hold.worldUnsent) {
                return;                                // a release tells it by itself
            }
        }
        try {
            guarded(hold, c -> GardenDatabase.world(c, hold.garden, true));
            synchronized (hold) {
                hold.worldUnsent = false;
            }
        } catch (SQLException failed) {
            unreachable(failed);
            later(() -> recordWorld(hold));
        }
    }

    /** Its world is about to be deleted; delete it once this completes. */
    public CompletableFuture<Void> worldGoing(UUID garden) {
        return change(garden, c -> GardenDatabase.world(c, garden, false)).thenRun(() -> {
            Hold hold = heldNow(garden);
            if (hold != null) {
                synchronized (hold) {
                    hold.world = false;
                    hold.worldUnsent = false;
                }
            }
        });
    }

    /**
     * Whether this server may write or delete the Garden's world right now. Asks the database, so not on the main
     * thread unless the server is stopping.
     */
    public boolean mayWriteWorld(UUID garden) throws SQLException {
        Hold hold = holds.get(garden);
        if (hold == null) {
            return false;
        }
        synchronized (hold) {
            if (hold.state != State.HELD) {
                return false;
            }
        }
        // renewed as well, so nobody takes it while the world is being written
        return guardLink.transaction(c -> {
            if (!GardenDatabase.isOurs(GardenDatabase.lock(c, garden), self, hold.epoch)) {
                return false;
            }
            GardenDatabase.run(c, "UPDATE royalgarden_hosts SET renewed_at = " + GardenDatabase.NOW + " WHERE garden = ?",
                    garden);
            return true;
        });
    }

    // ---- whose Gardens are; each on the work thread, after what was asked before it ----

    interface Statements {
        void run(Connection connection) throws SQLException;
    }

    private void guarded(Hold hold, Statements statements) throws SQLException {
        boolean ours = workLink.transaction(c -> {
            if (!GardenDatabase.isOurs(GardenDatabase.lock(c, hold.garden), self, hold.epoch)) {
                return false;
            }
            statements.run(c);
            return true;
        });
        if (!ours) {
            lost(hold);
            throw new SQLException("another server has Garden " + hold.garden + " now");
        }
    }

    // Only while we have the Garden, with everything saved of it so far sent first.
    private CompletableFuture<Void> change(UUID garden, Statements statements) {
        return ask(() -> {
            changeNow(garden, statements);
            return null;
        });
    }

    private void changeNow(UUID garden, Statements statements) throws SQLException {
        Hold hold = heldNow(garden);
        if (hold == null) {
            throw new SQLException("this server does not have Garden " + garden);
        }
        if (!ship(hold)) {
            throw new SQLException("the last changes to Garden " + garden + " can't be saved");
        }
        guarded(hold, statements);
        synchronized (hold) {
            hold.row = null;
        }
        GardenRow row = workLink.transaction(c -> GardenDatabase.row(c, garden));
        synchronized (hold) {
            hold.row = row;
        }
    }

    private interface Asked<T> {
        T get() throws SQLException;
    }

    private <T> CompletableFuture<T> ask(Asked<T> what) {
        CompletableFuture<T> answer = new CompletableFuture<>();
        try {
            work.execute(() -> {
                try {
                    answer.complete(what.get());
                    reached();
                } catch (SQLException | RuntimeException failed) {
                    answer.completeExceptionally(failed);
                }
            });
        } catch (RejectedExecutionException stopped) {
            answer.completeExceptionally(stopped);
        }
        return answer;
    }

    /** What the database has on a player: every row, and what is still to be done. */
    public record PlayerRows(List<GardenRow> rows, List<GardenTask> tasks) {
    }

    public CompletableFuture<PlayerRows> player(UUID player) {
        return ask(() -> workLink.transaction(c -> new PlayerRows(GardenDatabase.ofPlayer(c, player),
                GardenDatabase.tasks(c, player))));
    }

    /** The player is on this Garden now; admin commands about them while they are offline mean this one. */
    public void played(UUID garden) {
        ask(() -> workLink.transaction(c -> {
            GardenDatabase.played(c, garden);
            return null;
        }));
    }

    /** See {@link GardenDatabase#markDeleting}. */
    public CompletableFuture<PlayerRows> markDeleting(UUID player, UUID profile, String why) {
        return ask(() -> workLink.transaction(c -> {
            GardenDatabase.markDeleting(c, player, profile, why);
            return new PlayerRows(GardenDatabase.ofPlayer(c, player), List.of());
        }));
    }

    /** A Garden this server has was deleted, or was never used. */
    public CompletableFuture<Void> gone(UUID garden) {
        return change(garden, c -> GardenDatabase.gone(c, garden));
    }

    /**
     * Gives a Garden to another profile of its player. This server must have it, and {@code other}.
     *
     * @param from      the profile it is on, or null if it was on none
     * @param other     the Garden on {@code to}, which goes to {@code from}
     * @param otherGone nothing was ever done with {@code other}, so it goes nowhere
     * @param task      done with this, or null
     */
    public CompletableFuture<Void> move(UUID garden, @Nullable UUID from, UUID to, @Nullable UUID other,
                                        boolean otherGone, @Nullable GardenTask task) {
        return change(garden, c -> {
            if (other != null) {
                Hold hold = heldNow(other);
                if (hold == null || !GardenDatabase.isOurs(GardenDatabase.lock(c, other), self, hold.epoch)) {
                    throw new SQLException("this server does not have Garden " + other);
                }
            }
            if (otherGone) {
                GardenDatabase.gone(c, other);
            }
            GardenDatabase.move(c, garden, from, to, otherGone ? null : other);
            if (task != null) {
                GardenDatabase.finish(c, task.id());
            }
        });
    }

    public CompletableFuture<PlayerRows> addTask(UUID player, UUID from, UUID to) {
        return ask(() -> workLink.transaction(c -> {
            GardenDatabase.addTask(c, player, from, to);
            return new PlayerRows(GardenDatabase.ofPlayer(c, player), GardenDatabase.tasks(c, player));
        }));
    }

    public CompletableFuture<Void> finish(GardenTask task) {
        return ask(() -> workLink.transaction(c -> {
            GardenDatabase.finish(c, task.id());
            return null;
        }));
    }

    /** Sends everything saved so far. For tests and before a copy of the data is made. */
    CompletableFuture<Boolean> flush(Collection<UUID> gardens) {
        return ask(() -> {
            boolean all = true;
            for (UUID garden : gardens) {
                Hold hold = heldNow(garden);
                all &= hold == null || ship(hold);
            }
            return all;
        });
    }

    // ---- stop ----

    /** For tests: stops as if the process had been killed. */
    void kill() {
        closing = true;
        beat.shutdownNow();
        bulk.shutdownNow();
        work.shutdownNow();
        workLink.close();
        beatLink.close();
        bulkLink.close();
        guardLink.close();
        run.close();
    }

    private void releaseAll() {
        holds.keySet().forEach(this::release);
    }

    private boolean stopping() {
        for (Hold hold : holds.values()) {
            synchronized (hold) {
                if (hold.state != State.LOST) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void close() {
        closing = true;
        beat.shutdownNow();
        bulk.shutdownNow();
        releaseAll();
        onWork(this::releaseAll);                      // a claim that was under way until now
        long until = System.nanoTime() + timing.stopWait() * 1_000_000L;
        try {
            while (stopping() && System.nanoTime() < until) {
                Thread.sleep(10);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (stopping()) {
            logger.warning("The Garden database can't be reached; what is not saved there yet is kept in unsent/ and"
                    + " sent on the next start.");
        }
        boolean stuck = stopping();
        work.shutdownNow();
        if (stuck) {                                   // a database that hangs would hold up the stop for longer
            workLink.abort();
        }
        beatLink.abort();
        bulkLink.abort();
        holds.values().forEach(this::keep);
        workLink.close();
        beatLink.close();
        bulkLink.close();
        guardLink.close();
        run.close();
    }
}
