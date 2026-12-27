package com.mystipixel.royalgarden.garden;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** One player's stack of items and note, stored together as RoyalSkyblock does, when a test says so. */
public final class FakeProfiles implements ItemMoves.Profiles {

    public int items;
    private String note = "";
    private int storedItems;
    private String storedNote = "";
    private final List<CompletableFuture<Boolean>> asked = new ArrayList<>();
    public boolean hasNotes = true;
    public boolean loaded = true;

    /** What the profile the player was on before was saved with; null once its row is gone. */
    public CompletableFuture<String> before = new CompletableFuture<>();
    public int read;

    public FakeProfiles(int items) {
        this.items = items;
        this.storedItems = items;
    }

    @Override
    public boolean hasNotes() {
        return hasNotes;
    }

    @Override
    public String note(UUID player) {
        return hasNotes && loaded ? note : null;
    }

    @Override
    public CompletableFuture<String> noteOf(UUID player, UUID profile) {
        read++;
        return before;
    }

    @Override
    public boolean setNote(UUID player, String value) {
        note = value;
        return hasNotes;
    }

    @Override
    public CompletableFuture<Boolean> save(UUID player) {
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        asked.add(answer);
        return answer;
    }

    /** The row is written, and nobody has heard of it. */
    public void store() {
        storedItems = items;
        storedNote = note;
    }

    public void answer(boolean saved) {
        if (saved) {
            store();
        }
        List<CompletableFuture<Boolean>> all = List.copyOf(asked);
        asked.clear();
        all.forEach(one -> one.complete(saved));
    }

    /** The server was killed: whoever comes back has what was stored. */
    public void crash() {
        asked.clear();
        items = storedItems;
        note = storedNote;
    }
}
