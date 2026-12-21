package com.necnion8.otherinventory.database;

import com.necnion8.otherinventory.config.DatabaseSettings;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * HikariCP によるコネクションプールとテーブル作成を管理する
 */
public final class DatabaseManager {

    private final DatabaseSettings settings;
    private HikariDataSource dataSource;

    public DatabaseManager(DatabaseSettings settings) {
        this.settings = settings;
    }

    public void connect() {
        HikariConfig config = new HikariConfig();
        config.setPoolName("OtherInventory-Pool");
        // クラス参照にすることで shade のリロケーション後も正しいクラス名になる
        config.setDriverClassName(org.mariadb.jdbc.Driver.class.getName());
        config.setJdbcUrl(settings.resolveJdbcUrl());
        config.setUsername(settings.username());
        config.setPassword(settings.password());
        config.setMaximumPoolSize(settings.maximumPoolSize());
        config.setMinimumIdle(Math.min(settings.minimumIdle(), settings.maximumPoolSize()));
        config.setConnectionTimeout(settings.connectionTimeoutMs());
        config.setMaxLifetime(settings.maxLifetimeMs());
        settings.properties().forEach(config::addDataSourceProperty);
        this.dataSource = new HikariDataSource(config);
    }

    public Connection getConnection() throws SQLException {
        if (dataSource == null) {
            throw new SQLException("データベースに接続されていません");
        }
        return dataSource.getConnection();
    }

    public String tablePrefix() {
        return settings.tablePrefix();
    }

    public DatabaseSettings settings() {
        return settings;
    }

    public void createTables() throws SQLException {
        String p = settings.tablePrefix();
        try (Connection connection = getConnection(); Statement st = connection.createStatement()) {
            // スロット単位でアイテムを保存する (サイズ変更時に範囲外のアイテムを保持するため)
            st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + p + "items` ("
                    + "`player_uuid` CHAR(36) NOT NULL,"
                    + "`slot` INT NOT NULL,"
                    + "`data_version` INT NOT NULL,"
                    + "`item` MEDIUMBLOB NOT NULL,"
                    + "`fallback` MEDIUMTEXT NULL,"
                    + "`updated_at` BIGINT NOT NULL,"
                    + "PRIMARY KEY (`player_uuid`, `slot`)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            // 旧バージョンのテーブルに予備データ列を追加
            if (!columnExists(connection, p + "items", "fallback")) {
                st.executeUpdate("ALTER TABLE `" + p + "items` ADD COLUMN `fallback` MEDIUMTEXT NULL AFTER `item`");
            }

            // サーバー間の同時編集を防ぐためのロック (時刻は DB サーバー基準)
            st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + p + "locks` ("
                    + "`player_uuid` CHAR(36) NOT NULL,"
                    + "`server_id` VARCHAR(64) NOT NULL,"
                    + "`locked_at` BIGINT NOT NULL,"
                    + "PRIMARY KEY (`player_uuid`)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

            // 他サーバーにしか参加していないプレイヤーも名前で検索できるようにする
            st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + p + "players` ("
                    + "`player_uuid` CHAR(36) NOT NULL,"
                    + "`player_name` VARCHAR(16) NOT NULL,"
                    + "`updated_at` BIGINT NOT NULL,"
                    + "PRIMARY KEY (`player_uuid`),"
                    + "INDEX `idx_player_name` (`player_name`)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        }
    }

    private static boolean columnExists(Connection connection, String table, String column) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.COLUMNS"
                        + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?")) {
            ps.setString(1, table);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    public void close() {
        if (dataSource != null) {
            dataSource.close();
            dataSource = null;
        }
    }
}
