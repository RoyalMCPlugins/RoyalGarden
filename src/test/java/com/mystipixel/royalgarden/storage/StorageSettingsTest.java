package com.mystipixel.royalgarden.storage;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageSettingsTest {

    @TempDir
    File folder;
    @TempDir
    File hostFolder;

    private static YamlConfiguration yaml(String text) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }

    private StorageSettings read(String config, String host) throws Exception {
        return StorageSettings.read(yaml(config), yaml(host), folder, hostFolder);
    }

    @Test
    void aConfigFromBeforeKeepsUsingFiles() throws Exception {
        assertNull(read("{}", "{}").database());
        assertNull(read("storage: {type: local}", "{}").database());
        assertFalse(StorageSettings.isMysql(folder));
    }

    @Test
    void mariadbIsTheDatabaseForTheWorldsToo() throws Exception {
        String host = "{storage: {server-id: a, mysql: {host: db}}, world: {slime-data-source: MariaDB}}";
        assertFalse(read("storage: {type: mariadb}", host).fileWorlds());
        assertTrue(read("storage: {type: mariadb}", host.replace("MariaDB", "file")).fileWorlds());
    }

    @Test
    void aTypoIsNotTakenForFiles() {
        assertThrows(StorageSettings.InvalidException.class, () -> read("storage: {type: mysq}", "{}"));
    }

    @Test
    void theLoginAndTheNameComeFromRoyalSkyblock() throws Exception {
        String host = """
                storage: {server-id: hub-1, mysql: {host: db, port: 3307, database: sky, username: u, password: p,
                  properties: "?useSSL=true"}}
                world: {slime-data-source: MySQL}
                """;
        StorageSettings read = read("storage: {type: MySQL}", host);
        assertEquals(new SqlSettings("db", 3307, "sky", "u", "p", "useSSL=true"), read.database());
        assertEquals("hub-1", read.server());
        assertFalse(read.fileWorlds());
        assertFalse(read.database().toString().contains("p]"));
        StorageSettings own = read("storage: {type: mysql, use-royalskyblock-login: false, mysql: {host: mine}}", host);
        assertEquals("mine", own.database().host());
        assertEquals("royalgarden", own.database().database());
        assertTrue(read("storage: {type: mysql}", "storage: {mysql: {host: db}}").fileWorlds());
    }

    @Test
    void aServerWithoutANameGetsOneAndKeepsIt() throws Exception {
        String host = "storage: {mysql: {host: db}}";
        String made = read("storage: {type: mysql}", host).server();
        assertTrue(made.startsWith("server-"));
        assertEquals(made, read("storage: {type: mysql}", host).server());
        Files.writeString(new File(hostFolder, "server-id.txt").toPath(), "from-host\n");
        assertEquals("from-host", read("storage: {type: mysql}", host).server());
    }

    @Test
    void theExtensionIsAskedBeforeItStarted() throws Exception {
        Files.writeString(new File(folder, "config.yml").toPath(), "storage:\n  type: mysql\n");
        assertTrue(StorageSettings.isMysql(folder));
    }
}
