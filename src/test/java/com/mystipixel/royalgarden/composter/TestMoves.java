package com.mystipixel.royalgarden.composter;

import com.mystipixel.royalgarden.garden.ItemMoves;

import java.util.UUID;

public final class TestMoves {

    private TestMoves() {
    }

    public static void set(ComposterService service, ItemMoves moves) {
        service.setMoves(moves);
    }

    /** How many moves of the Garden are not done with. */
    public static int open(ComposterService composter, UUID garden) {
        return composter.store().get(garden).moves().size();
    }
}
