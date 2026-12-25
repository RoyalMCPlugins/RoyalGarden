package com.mystipixel.royalgarden.storage;

import com.mystipixel.royalgarden.garden.YamlWriter;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/** {@code storage.type: local}: {@code <kind>/<garden id>.yml} in the extension's folder. */
public final class LocalRecords implements GardenRecords {

    private static final Runnable NOTHING = () -> {
    };

    private final File folder;
    private final Logger logger;
    private final YamlWriter writer;

    public LocalRecords(File folder, Logger logger, YamlWriter writer) {
        this.folder = folder;
        this.logger = logger;
        this.writer = writer;
        for (Kind kind : Kind.values()) {
            File dir = new File(folder, kind.folder());
            if (!dir.exists() && !dir.mkdirs()) {
                logger.warning("Could not create " + dir + "; what belongs there will not be saved.");
            }
        }
    }

    private File file(Kind kind, UUID garden) {
        return new File(new File(folder, kind.folder()), garden + ".yml");
    }

    @Override
    public boolean ready(UUID garden) {
        return true;
    }

    @Override
    public boolean mayPay(UUID garden) {
        return true;
    }

    @Override
    public boolean known(UUID garden) {
        return true;
    }

    @Override
    public boolean exists(Kind kind, UUID garden) {
        return writer.exists(file(kind, garden));
    }

    @Override
    public @Nullable String load(Kind kind, UUID garden) throws IOException {
        File file = file(kind, garden);
        String pending = writer.pending(file.toPath());
        if (pending != null) {
            return pending;
        }
        // not readString: it refuses a file with a stray byte, which YAML reads fine
        return file.exists() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : null;
    }

    @Override
    public @Nullable String peek(Kind kind, UUID garden) throws IOException {
        return load(kind, garden);
    }

    @Override
    public void write(Kind kind, UUID garden, String text, Runnable onFailure) {
        writer.write(file(kind, garden).toPath(), text, onFailure == null ? NOTHING : onFailure);
    }

    @Override
    public void writeNow(Kind kind, UUID garden, String text) throws IOException {
        writer.writeNow(file(kind, garden).toPath(), text);
    }

    @Override
    public void reset(Kind kind, UUID garden) {
        File file = file(kind, garden);
        writer.flush(file.toPath());
        if (!file.exists() || file.renameTo(new File(file.getPath() + ".reset-" + System.currentTimeMillis()))) {
            return;
        }
        logger.warning("Could not move " + file + " aside; deleting it instead.");
        if (!file.delete()) {
            logger.severe("Could not delete " + file + " either; the reset will not stick.");
        }
    }

    @Override
    public void remove(Kind kind, UUID garden) throws IOException {
        File file = file(kind, garden);
        writer.flush(file.toPath());
        Files.deleteIfExists(file.toPath());
    }

    @Override
    public String keepBroken(Kind kind, UUID garden) {
        File file = file(kind, garden);
        File aside = new File(file.getPath() + ".broken-" + System.currentTimeMillis());
        try {
            Files.copy(file.toPath(), aside.toPath());
        } catch (IOException copyFailed) {
            logger.log(Level.WARNING, "Could not copy " + file + " aside", copyFailed);
        }
        return aside.getName();
    }

    @Override
    public void close() {
        writer.close();
    }
}
