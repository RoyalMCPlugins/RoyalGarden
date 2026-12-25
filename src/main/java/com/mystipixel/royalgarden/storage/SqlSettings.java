package com.mystipixel.royalgarden.storage;

import org.bukkit.configuration.ConfigurationSection;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;

/**
 * How to reach the MySQL or MariaDB database. {@code properties} are JDBC properties in query-string form, as in
 * RoyalSkyblock's own {@code storage.mysql} block.
 */
public record SqlSettings(String host, int port, String database, String username, String password,
                          String properties) {

    static final String DEFAULT_PROPERTIES = "useSSL=false&characterEncoding=utf8&allowPublicKeyRetrieval=true";
    // what RoyalSkyblock shipped before MySQL 8.4 needed the last option; nobody chose it
    private static final String OLD_DEFAULT = "useSSL=false&characterEncoding=utf8";

    /** From a {@code mysql:} block, RoyalSkyblock's or our own; both use the same keys. */
    public static SqlSettings of(ConfigurationSection mysql, String defaultDatabase) {
        String properties = mysql.getString("properties", DEFAULT_PROPERTIES).trim();
        if (properties.startsWith("?")) {
            properties = properties.substring(1);
        }
        return new SqlSettings(mysql.getString("host", "localhost"), mysql.getInt("port", 3306),
                mysql.getString("database", defaultDatabase), mysql.getString("username", "root"),
                mysql.getString("password", ""), properties.equals(OLD_DEFAULT) ? DEFAULT_PROPERTIES : properties);
    }

    Connection connect() throws SQLException {
        Properties login = new Properties();
        login.setProperty("user", username);
        login.setProperty("password", password);
        login.setProperty("connectTimeout", "5000");
        // a server that stopped answering must not hold up a save for ever
        login.setProperty("socketTimeout", "20000");
        Connection connection = driver().connect("jdbc:mysql://" + host + ":" + port + "/" + database
                + (properties.isEmpty() ? "" : "?" + properties), login);
        if (connection == null) {
            throw new SQLException("the MySQL driver does not accept " + where());
        }
        return connection;
    }

    // by name rather than through DriverManager, which only sees drivers of its own class loader
    private static Driver driver() throws SQLException {
        try {
            return (Driver) Class.forName("com.mysql.cj.jdbc.Driver", true, SqlSettings.class.getClassLoader())
                    .getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError absent) {
            throw new SQLException("this server has no MySQL driver", absent);
        }
    }

    /** For the log; never the password. */
    public String where() {
        return database + " on " + host + ":" + port;
    }

    @Override
    public String toString() {
        return "SqlSettings[" + where() + "]";
    }
}
