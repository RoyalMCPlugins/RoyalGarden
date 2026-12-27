package com.mystipixel.royalgarden.storage;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Where a Garden's saved texts are kept: one YAML text per Garden and {@link Kind}. {@link LocalRecords} keeps them
 * in files, {@link DatabaseRecords} in a MySQL or MariaDB database several servers may share. The stores hold the
 * parsed data and don't know which it is.
 */
public interface GardenRecords {

    /** What a text is about; each has a folder of its own when kept in files. */
    enum Kind {
        GARDEN("gardens"), MILESTONES("milestones"), VISITORS("visitors"), UPGRADES("upgrades"),
        COMPOSTER("composter"), PESTS("pests");

        private final String folder;

        Kind(String folder) {
            this.folder = folder;
        }

        public String folder() {
            return folder;
        }

        public static @Nullable Kind of(String folder) {
            for (Kind kind : values()) {
                if (kind.folder.equals(folder)) {
                    return kind;
                }
            }
            return null;
        }
    }

    /** Whether this server may read and change the Garden now. Always true for files. */
    boolean ready(UUID garden);

    /**
     * Whether anything may be charged or paid out for the Garden now: false while its changes can't be saved. Ask
     * before taking money or items, and before giving a reward.
     */
    boolean mayPay(UUID garden);

    /** Whether {@link #peek} can answer for it yet; if not, it is fetched, so ask again a little later. */
    boolean known(UUID garden);

    boolean exists(Kind kind, UUID garden);

    /** The newest text of a {@link #ready} Garden, saved or still on its way; null if there is none. */
    @Nullable String load(Kind kind, UUID garden) throws IOException;

    /** As {@link #load} for any Garden, to look at only. May be up to half a minute old. Any thread. */
    @Nullable String peek(Kind kind, UUID garden) throws IOException;

    /** Save soon. onFailure runs, on any thread, if this text could not be saved. */
    void write(Kind kind, UUID garden, String text, Runnable onFailure);

    /** Save before returning, for a caller that is about to move money or items. Throws if that isn't possible. */
    void writeNow(Kind kind, UUID garden, String text) throws IOException;

    /** Completes, on any thread, once what was saved of the Garden so far is where it is kept; fails if it won't. */
    default CompletableFuture<Void> sent(UUID garden) {
        return CompletableFuture.completedFuture(null);
    }

    /** Starts over: the saved text is put aside in a file, not lost. */
    void reset(Kind kind, UUID garden);

    /** Removes a deleted Garden's text, once it was kept elsewhere. Blocks on files. */
    void remove(Kind kind, UUID garden) throws IOException;

    /** Copies a text that can't be read to a file, and returns the file's name. */
    String keepBroken(Kind kind, UUID garden);

    /** Everything still on its way is saved. Plugin disable, after the last save. */
    void close();

    /** The text parsed; null if there is none. */
    static @Nullable YamlConfiguration parse(@Nullable String text) throws InvalidConfigurationException {
        if (text == null) {
            return null;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }
}
