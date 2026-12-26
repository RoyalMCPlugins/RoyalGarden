package com.mystipixel.royalgarden.visitor;

import com.mystipixel.royalgarden.garden.ItemMoves;

public final class TestVisitors {

    private TestVisitors() {
    }

    public static void set(VisitorService service, ItemMoves moves) {
        service.setHost(moves, (player, owner, visitor, count) -> { });
    }
}
