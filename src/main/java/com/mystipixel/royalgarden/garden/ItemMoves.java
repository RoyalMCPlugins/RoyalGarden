package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.api.CoopPayoutEvent;
import com.mystipixel.royalskyblock.api.RoyalSkyblockApi;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/**
 * Keeps a Garden and its player's inventory in step. The two are saved apart: the Garden here, the inventory with the
 * profile in RoyalSkyblock. So whoever moves items between them
 * <ol>
 * <li>takes an id from {@link #begin}, which is noted with the profile and stored in the same row as the inventory,</li>
 * <li>saves the Garden with the change and that id, and moves the items in the same tick,</li>
 * <li>asks for a {@link #save} of the player and drops the id from the Garden once that is done.</li>
 * </ol>
 * An id still in a Garden that was just loaded was cut short, and {@link #check} says whether the inventory the player
 * was given has that change. Main thread.
 */
public final class ItemMoves {

    /** What became of a move that was cut short. */
    public enum Found {
        MADE,
        NOT_MADE,
        /** Not known yet; ask again. */
        UNKNOWN,
        /** Nothing can tell any more: what the Garden says stands. */
        UNTRACKED
    }

    /** Where notes and inventories are saved; RoyalSkyblock outside tests. */
    public interface Profiles {
        /** Whether notes exist at all. */
        boolean hasNotes();

        /** Blank if there is none, null while no profile is loaded for them. */
        @Nullable String note(UUID player);

        /**
         * The note saved with a profile the player is not on: blank if there is none, null if nothing is saved of that
         * profile. Fails if it can't be read now. Completes on any thread.
         */
        CompletableFuture<String> noteOf(UUID player, UUID profile);

        /** False if notes can't be kept. */
        boolean setNote(UUID player, String value);

        /**
         * Completes on the main thread: true if the player as they are now is saved, and what they are given next will
         * be saved too.
         */
        CompletableFuture<Boolean> save(UUID player);
    }

    /** More than this may not wait for their save, see {@link #KEPT}. */
    public static final int MAX_OPEN = 20;
    // Ids stay in the note for a while after they are done, as the Garden may be a save behind. The oldest come first.
    private static final int KEPT = 6 * MAX_OPEN;
    private static final String NOTE = "royalgarden:moves";

    private static final long ANSWER_MILLIS = 60_000L;
    // some of eco's older versions can never say what is stored
    private static final long GIVE_UP_MILLIS = 5 * 60_000L;

    private final Profiles profiles;
    private final Map<UUID, Asked> asked = new HashMap<>();
    private final Map<UUID, Failing> failing = new HashMap<>();
    private final LongSupplier clock;

    private record Failing(long since, long last) {
    }

    // the note of another profile of a player, good for a moment
    private record Asked(UUID profile, CompletableFuture<String> note, long since) {
    }

    public ItemMoves(Profiles profiles) {
        this(profiles, System::currentTimeMillis);
    }

    ItemMoves(Profiles profiles, LongSupplier clock) {
        this.profiles = profiles;
        this.clock = clock;
    }

    /** With notes if this RoyalSkyblock has them (newer than 2026.52.1). */
    public static ItemMoves withHost() {
        return new ItemMoves(new Profiles() {
            private final boolean noted = notesExist();

            @Override
            public boolean hasNotes() {
                return noted;
            }

            @Override
            public @Nullable String note(UUID player) {
                return noted ? RoyalSkyblockApi.profileNote(player, NOTE) : null;
            }

            @Override
            public CompletableFuture<String> noteOf(UUID player, UUID profile) {
                try {
                    return RoyalSkyblockApi.profileNoteOf(player, profile, NOTE);
                } catch (LinkageError older) {
                    return CompletableFuture.completedFuture(null);
                }
            }

            @Override
            public boolean setNote(UUID player, String value) {
                return noted && RoyalSkyblockApi.setProfileNote(player, NOTE, value);
            }

            @Override
            public CompletableFuture<Boolean> save(UUID player) {
                try {
                    // no active profile: they are being handed to another server, or this one is stopping
                    return RoyalSkyblockApi.savePlayerNowAsync(player)
                            .thenApply(saved -> saved && RoyalSkyblockApi.activeProfileId(player) != null);
                } catch (LinkageError older) {
                    return CompletableFuture.completedFuture(false);
                }
            }
        });
    }

    private static boolean notesExist() {
        try {
            RoyalSkyblockApi.class.getMethod("setProfileNote", UUID.class, String.class, String.class);
            return true;
        } catch (NoSuchMethodException | LinkageError older) {
            return false;
        }
    }

    /** False while what the player carries is not being saved, as after their items could not be read. */
    public boolean mayMove(UUID player) {
        return !profiles.hasNotes() || profiles.note(player) != null;
    }

    /** An id for a move that follows in this tick, or null if it can't be followed: then just {@link #save} after it. */
    public @Nullable String begin(UUID player) {
        String note = profiles.hasNotes() ? profiles.note(player) : null;
        if (note == null) {
            return null;
        }
        asked.remove(player);                          // what was read of other profiles is from before this move
        List<String> ids = ids(note);
        String id = "m" + UUID.randomUUID().toString().substring(0, 8);
        ids.add(id);
        List<String> kept = ids.subList(Math.max(0, ids.size() - KEPT), ids.size());
        return profiles.setNote(player, String.join(" ", kept)) ? id : null;
    }

    /** @param profile the one the move was made on */
    public Found check(UUID garden, @Nullable UUID profile, String id) {
        UUID player = GardenOwners.playerOf(garden);
        String now = profiles.note(player);
        if (profile == null || profile.equals(GardenOwners.profileOf(garden))) {
            return now == null ? Found.UNKNOWN : ids(now).contains(id) ? Found.MADE : Found.NOT_MADE;
        }
        // the Garden is on another profile since; the items stayed on the one from before, unless they were paid out
        if (!profiles.hasNotes()) {
            return Found.UNTRACKED;
        }
        if (now == null) {
            return Found.UNKNOWN;
        }
        if (ids(now).contains(id)) {
            return Found.MADE;
        }
        CompletableFuture<String> before = noteOf(player, profile);
        if (!before.isDone()) {
            return Found.UNKNOWN;
        }
        if (before.isCompletedExceptionally()) {
            asked.remove(player);                      // the next call asks again
            long at = clock.getAsLong();
            Failing so = failing.get(player);
            // counted anew when nobody asked for a while
            so = new Failing(so == null || at - so.last() > GIVE_UP_MILLIS ? at : so.since(), at);
            failing.put(player, so);
            return at - so.since() < GIVE_UP_MILLIS ? Found.UNKNOWN : Found.UNTRACKED;
        }
        failing.remove(player);
        String then = before.join();
        if (then == null) {
            return ids(now).contains(paid(profile)) ? Found.NOT_MADE : Found.UNTRACKED;
        }
        List<String> ids = ids(then);
        // a full note may have had the id once
        return ids.contains(id) ? Found.MADE : ids.size() < KEPT ? Found.NOT_MADE : Found.UNTRACKED;
    }

    private CompletableFuture<String> noteOf(UUID player, UUID profile) {
        long now = clock.getAsLong();
        asked.values().removeIf(one -> now - one.since() > ANSWER_MILLIS && one.note().isDone());
        Asked last = asked.get(player);
        if (last == null || !last.profile().equals(profile)) {
            last = new Asked(profile, profiles.noteOf(player, profile), now);
            asked.put(player, last);
        }
        return last.note();
    }

    /**
     * What the player had on a coop profile was just handed to them on the profile they are on, so what its note says
     * is true of this one's items now.
     *
     * @param note null if it is not known
     */
    public void paidOut(UUID player, UUID coop, @Nullable String note) {
        String now = profiles.note(player);
        if (note == null || now == null) {
            return;
        }
        // In front of the player's own, which must outlast them. The mark says that an id that is missing was never
        // there, so it is the first to go, and a full note, which may have lost some, gets none.
        Set<String> all = new LinkedHashSet<>();
        if (ids(note).size() < KEPT) {
            all.add(paid(coop));
        }
        all.addAll(ids(note));
        List<String> own = ids(now);
        own.remove(paid(coop));
        all.addAll(own);
        if (profiles.setNote(player, String.join(" ", all))) {
            profiles.save(player);
        }
    }

    /** As {@link #paidOut(UUID, UUID, String)}. */
    public void paidOut(CoopPayoutEvent event) {
        String note;
        try {
            note = event.getNote(NOTE);
        } catch (LinkageError older) {
            return;
        }
        paidOut(event.getPlayer().getUniqueId(), event.getFromProfile(), note);
    }

    private static String paid(UUID coop) {
        return "p" + coop.toString().substring(0, 8);
    }

    private static List<String> ids(String note) {
        return new ArrayList<>(note.isBlank() ? List.of() : List.of(note.split(" ")));
    }

    public CompletableFuture<Boolean> save(UUID player) {
        return profiles.save(player);
    }

    /** As {@link #save(UUID)} once {@code garden} is done, so the player's side is never saved for good without it. */
    public CompletableFuture<Boolean> saveAfter(CompletableFuture<Void> garden, UUID player) {
        return garden.handle((done, error) -> error == null).thenCompose(saved ->
                saved ? profiles.save(player) : CompletableFuture.completedFuture(false));
    }
}
