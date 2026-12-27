package com.mystipixel.royalgarden.storage;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Whose a Garden is, as the database has it.
 *
 * @param profile    null for one from before Gardens belonged to profiles that waits to be given to one, and for one
 *                   that is being deleted
 * @param wasProfile the profile it was on, while it is being deleted
 * @param deleting   why it is being deleted, or null
 * @param gone       it was deleted; the row stays so its numbers don't start again
 * @param world      its world was saved at least once
 * @param updated    higher on a newer copy of the row
 */
public record GardenRow(UUID garden, UUID player, @Nullable UUID profile, @Nullable UUID wasProfile,
                        @Nullable String deleting, boolean gone, boolean world, long lastPlayed, long updated) {
}
