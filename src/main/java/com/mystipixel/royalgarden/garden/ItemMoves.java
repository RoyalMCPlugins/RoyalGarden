package com.mystipixel.royalgarden.garden;

import com.mystipixel.royalskyblock.api.RoyalSkyblockApi;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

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
    public enum Found { MADE, NOT_MADE, UNKNOWN }

    /** Where notes and inventories are saved; RoyalSkyblock outside tests. */
    public interface Profiles {
        /** Whether notes exist at all. */
        boolean hasNotes();

        /** Blank if there is none, null while no profile is loaded for them. */
        @Nullable String note(UUID player);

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
    // Ids stay in the note for a while after they are done, as the Garden may be a save behind.
    private static final int KEPT = 3 * MAX_OPEN;
    private static final String NOTE = "royalgarden:moves";

    private final Profiles profiles;

    public ItemMoves(Profiles profiles) {
        this.profiles = profiles;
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
        List<String> ids = new ArrayList<>(note.isBlank() ? List.of() : List.of(note.split(" ")));
        String id = "m" + UUID.randomUUID().toString().substring(0, 8);
        ids.add(id);
        List<String> kept = ids.subList(Math.max(0, ids.size() - KEPT), ids.size());
        return profiles.setNote(player, String.join(" ", kept)) ? id : null;
    }

    /** @param profile the one the move was made on */
    public Found check(UUID garden, @Nullable UUID profile, String id) {
        if (profile != null && !profile.equals(GardenOwners.profileOf(garden))) {
            return Found.MADE;                         // the Garden is on another profile since, whose note can't tell
        }
        String note = profiles.note(GardenOwners.playerOf(garden));
        return note == null ? Found.UNKNOWN : List.of(note.split(" ")).contains(id) ? Found.MADE : Found.NOT_MADE;
    }

    public CompletableFuture<Boolean> save(UUID player) {
        return profiles.save(player);
    }
}
