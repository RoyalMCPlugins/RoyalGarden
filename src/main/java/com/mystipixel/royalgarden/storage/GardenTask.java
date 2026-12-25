package com.mystipixel.royalgarden.storage;

import java.util.UUID;

/** A player left a coop profile and was paid out on another of theirs: their Garden has to follow. */
public record GardenTask(long id, UUID player, UUID from, UUID to) {
}
