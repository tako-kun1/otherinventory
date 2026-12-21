package com.necnion8.otherinventory.config;

import java.util.Map;
import java.util.Objects;

/**
 * データベース接続設定
 */
public final class DatabaseSettings {

    private final String host;
    private final int port;
    private final String database;
    private final String username;
    private final String password;
    private final String tablePrefix;
    private final String jdbcUrl;
    private final Map<String, String> properties;
    private final int maximumPoolSize;
    private final int minimumIdle;
    private final long connectionTimeoutMs;
    private final long maxLifetimeMs;

    public DatabaseSettings(String host, int port, String database, String username, String password,
                            String tablePrefix, String jdbcUrl, Map<String, String> properties,
                            int maximumPoolSize, int minimumIdle, long connectionTimeoutMs, long maxLifetimeMs) {
        this.host = host;
        this.port = port;
        this.database = database;
        this.username = username;
        this.password = password;
        this.tablePrefix = tablePrefix;
        this.jdbcUrl = jdbcUrl;
        this.properties = properties;
        this.maximumPoolSize = maximumPoolSize;
        this.minimumIdle = minimumIdle;
        this.connectionTimeoutMs = connectionTimeoutMs;
        this.maxLifetimeMs = maxLifetimeMs;
    }

    /**
     * 接続に使用する JDBC URL を返す
     */
    public String resolveJdbcUrl() {
        if (jdbcUrl != null && !jdbcUrl.trim().isEmpty()) {
            return jdbcUrl.trim();
        }
        return "jdbc:mariadb://" + host + ":" + port + "/" + database;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String database() {
        return database;
    }

    public String username() {
        return username;
    }

    public String password() {
        return password;
    }

    public String tablePrefix() {
        return tablePrefix;
    }

    public String jdbcUrl() {
        return jdbcUrl;
    }

    public Map<String, String> properties() {
        return properties;
    }

    public int maximumPoolSize() {
        return maximumPoolSize;
    }

    public int minimumIdle() {
        return minimumIdle;
    }

    public long connectionTimeoutMs() {
        return connectionTimeoutMs;
    }

    public long maxLifetimeMs() {
        return maxLifetimeMs;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DatabaseSettings)) return false;
        DatabaseSettings that = (DatabaseSettings) o;
        return port == that.port
                && maximumPoolSize == that.maximumPoolSize
                && minimumIdle == that.minimumIdle
                && connectionTimeoutMs == that.connectionTimeoutMs
                && maxLifetimeMs == that.maxLifetimeMs
                && Objects.equals(host, that.host)
                && Objects.equals(database, that.database)
                && Objects.equals(username, that.username)
                && Objects.equals(password, that.password)
                && Objects.equals(tablePrefix, that.tablePrefix)
                && Objects.equals(jdbcUrl, that.jdbcUrl)
                && Objects.equals(properties, that.properties);
    }

    @Override
    public int hashCode() {
        return Objects.hash(host, port, database, username, password, tablePrefix, jdbcUrl, properties,
                maximumPoolSize, minimumIdle, connectionTimeoutMs, maxLifetimeMs);
    }
}
