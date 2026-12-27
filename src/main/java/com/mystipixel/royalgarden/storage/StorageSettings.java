package com.mystipixel.royalgarden.storage;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * The {@code storage:} block of config.yml, with what it takes over from RoyalSkyblock's own config.
 *
 * @param database   null for local files
 * @param server     this server's name in the database
 * @param fileWorlds RoyalSkyblock keeps its worlds in files, so no other server can open these Gardens
 */
public record StorageSettings(@Nullable SqlSettings database, String server, boolean fileWorlds) {

    /** What is wrong with the block, for the admin. */
    public static final class InvalidException extends Exception {
        InvalidException(String why) {
            super(why);
        }
    }

    private static final String SERVER_ID = "server-id.txt";
    private static final int MAX_NAME = 64;

    /**
     * @param config     our config.yml
     * @param host       RoyalSkyblock's config.yml
     * @param folder     our folder
     * @param hostFolder RoyalSkyblock's
     */
    public static StorageSettings read(ConfigurationSection config, ConfigurationSection host, File folder,
                                       File hostFolder) throws InvalidException {
        if (!isMysql(config)) {
            return new StorageSettings(null, "", true);
        }
        SqlSettings database;
        if (config.getBoolean("storage.use-royalskyblock-login", true)) {
            ConfigurationSection mysql = host.getConfigurationSection("storage.mysql");
            if (mysql == null) {
                throw new InvalidException("RoyalSkyblock's config.yml has no storage.mysql block to take the login from");
            }
            database = SqlSettings.of(mysql, "royalskyblock");
        } else {
            ConfigurationSection mysql = config.getConfigurationSection("storage.mysql");
            if (mysql == null) {
                throw new InvalidException("config.yml has no storage.mysql block");
            }
            database = SqlSettings.of(mysql, "royalgarden");
        }
        return new StorageSettings(database, server(host, folder, hostFolder),
                !worldsInDatabase(host.getString("world.slime-data-source", "file").trim()));
    }

    // RoyalSkyblock versions up to 2026.52.5 read mariadb as a typo there and keep the worlds in files
    private static boolean worldsInDatabase(String source) {
        if (!namesDatabase(source) || source.equalsIgnoreCase("mysql")) {
            return namesDatabase(source);
        }
        try {
            com.mystipixel.royalskyblock.data.SqlSettings.class.getMethod("isMysql", String.class);
            return true;
        } catch (NoSuchMethodException | LinkageError older) {
            return false;
        }
    }

    private static boolean namesDatabase(String type) {
        return type.equalsIgnoreCase("mysql") || type.equalsIgnoreCase("mariadb");
    }

    private static boolean isMysql(ConfigurationSection config) throws InvalidException {
        String type = config.getString("storage.type", "local").trim();
        if (namesDatabase(type)) {
            return true;
        }
        if (type.equalsIgnoreCase("local")) {
            return false;
        }
        throw new InvalidException("storage.type is '" + type + "' in config.yml; it can be local or mysql");
    }

    /** Whether the config.yml in {@code folder} says mysql; for before the extension has started. */
    public static boolean isMysql(File folder) {
        try {
            return isMysql(YamlConfiguration.loadConfiguration(new File(folder, "config.yml")));
        } catch (InvalidException neither) {
            return false;
        }
    }

    // The name RoyalSkyblock goes by, so both plugins mean the same server. It makes up one of its own only while its
    // database is shared; then we do.
    private static String server(ConfigurationSection host, File folder, File hostFolder) throws InvalidException {
        String name = host.getString("storage.server-id", "").trim();
        try {
            for (File file : new File[]{new File(hostFolder, SERVER_ID), new File(folder, SERVER_ID)}) {
                if (name.isEmpty() && file.exists()) {
                    name = Files.readString(file.toPath()).trim();
                }
            }
            if (name.isEmpty()) {
                name = "server-" + UUID.randomUUID().toString().substring(0, 8);
                Path own = new File(folder, SERVER_ID).toPath();
                Files.writeString(own, name);
            }
        } catch (IOException failed) {
            throw new InvalidException("this server's name could not be read or saved (" + failed + ")");
        }
        if (name.length() > MAX_NAME) {
            throw new InvalidException("storage.server-id in RoyalSkyblock's config.yml is longer than " + MAX_NAME
                    + " characters");
        }
        return name;
    }
}
