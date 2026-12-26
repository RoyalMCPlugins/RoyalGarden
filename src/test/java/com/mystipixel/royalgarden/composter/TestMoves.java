package com.mystipixel.royalgarden.composter;

import com.mystipixel.royalgarden.garden.ItemMoves;

public final class TestMoves {

    private TestMoves() {
    }

    public static void set(ComposterService service, ItemMoves moves) {
        service.setMoves(moves);
    }
}
