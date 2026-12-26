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
        /** Blank if there is none, null while no profile is loaded for them. */
        @Nullable String note(UUID player);

        /** False if notes can't be kept. */
        boolean setNote(UUID player, String value);

        /** Completes on the main thread, with whether the player as they are now is saved. */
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
            private boolean noted = true;

            @Override
            public @Nullable String note(UUID player) {
                try {
                    return RoyalSkyblockApi.profileNote(player, NOTE);
                } catch (LinkageError older) {
                    return null;
                }
            }

            @Override
            public boolean setNote(UUID player, String value) {
                if (noted) {
                    try {
                        return RoyalSkyblockApi.setProfileNote(player, NOTE, value);
                    } catch (LinkageError older) {
                        noted = false;
                    }
                }
                return false;
            }

            @Override
            public CompletableFuture<Boolean> save(UUID player) {
                try {
                    return RoyalSkyblockApi.savePlayerNowAsync(player);
                } catch (LinkageError older) {
                    return CompletableFuture.completedFuture(false);
                }
            }
        });
    }

    /** An id for a move that follows in this tick, or null if it can't be followed: then just {@link #save} after it. */
    public @Nullable String begin(UUID player) {
        String note = profiles.note(player);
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
