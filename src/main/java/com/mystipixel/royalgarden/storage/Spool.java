package com.mystipixel.royalgarden.storage;

import com.mystipixel.royalgarden.garden.GardenStore;
import com.mystipixel.royalgarden.storage.GardenRecords.Kind;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * {@code unsent/}: changes on their way to the database. What was paid for is in a file here before the money moves,
 * and stays until the database has it, so a crash in between loses nothing: it is sent on the next start. One file per
 * Garden and kind, holding the newest text. The caller makes sure only one thread at a time handles a Garden.
 */
final class Spool {

    private static final String FOLDER = "unsent";
    private static final String REFUSED = "refused";

    /**
     * @param epoch which of the Garden's stays on a server it was saved in; see {@link GardenDatabase}
     * @param text  null when it was reset
     */
    record Unsent(Kind kind, UUID garden, long epoch, long version, @Nullable String text) {
    }

    private final Path folder;
    private final Logger logger;

    Spool(File dataFolder, Logger logger) {
        this.folder = dataFolder.toPath().resolve(FOLDER);
        this.logger = logger;
    }

    private Path file(Kind kind, UUID garden) {
        return folder.resolve(kind.folder()).resolve(garden + ".yml");
    }

    void put(Unsent unsent) throws IOException {
        Path file = file(unsent.kind(), unsent.garden());
        Files.createDirectories(file.getParent());
        GardenStore.writeAtomically(file, "# " + unsent.epoch() + " " + unsent.version() + " "
                + (unsent.text() == null ? "reset" : "text") + "\n" + (unsent.text() == null ? "" : unsent.text()));
    }

    void drop(Kind kind, UUID garden) throws IOException {
        Files.deleteIfExists(file(kind, garden));
    }

    /** Every file an earlier run left. One that can't be read is put aside. */
    List<Unsent> left() throws IOException {
        List<Unsent> out = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            File[] files = folder.resolve(kind.folder()).toFile().listFiles((dir, name) -> name.endsWith(".yml"));
            for (File file : files == null ? new File[0] : files) {
                Unsent unsent = parse(kind, file.toPath());
                if (unsent != null) {
                    out.add(unsent);
                } else {
                    logger.warning(file + " can't be read, so it was put aside in " + FOLDER + "/" + REFUSED + "/.");
                    aside(kind, file.toPath());
                }
            }
        }
        return out;
    }

    private static @Nullable Unsent parse(Kind kind, Path file) throws IOException {
        String all = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        int end = all.indexOf('\n');
        String[] head = end < 0 ? new String[0] : all.substring(0, end).trim().split(" ");
        String name = file.getFileName().toString();
        try {
            if (head.length != 4) {
                return null;
            }
            return new Unsent(kind, UUID.fromString(name.substring(0, name.length() - 4)), Long.parseLong(head[1]),
                    Long.parseLong(head[2]), head[3].equals("reset") ? null : all.substring(end + 1));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    /** Keeps a text that may not go into the database any more where an admin can find it. Returns its name. */
    String refuse(Unsent unsent) {
        try {
            put(unsent);
            return FOLDER + "/" + REFUSED + "/" + aside(unsent.kind(), file(unsent.kind(), unsent.garden()));
        } catch (IOException failed) {
            logger.log(Level.SEVERE, "Could not keep an unsent change to Garden " + unsent.garden() + " ("
                    + unsent.kind().folder() + ")", failed);
            return "(not kept, see above)";
        }
    }

    private String aside(Kind kind, Path file) throws IOException {
        Path refused = folder.resolve(REFUSED);
        Files.createDirectories(refused);
        String id = file.getFileName().toString().replace(".yml", "");
        Path to = refused.resolve(kind.folder() + "-" + id + "-" + System.currentTimeMillis() + ".yml");
        Files.move(file, to, StandardCopyOption.REPLACE_EXISTING);
        return to.getFileName().toString();
    }
}
