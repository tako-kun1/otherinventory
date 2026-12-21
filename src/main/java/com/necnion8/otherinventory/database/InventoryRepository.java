package com.necnion8.otherinventory.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * インベントリデータ・ロック・プレイヤー名の読み書きを行う。
 * すべてのメソッドはブロッキングするため、メインスレッド以外から呼び出すこと。
 */
public final class InventoryRepository {

    private final DatabaseManager database;
    private final String serverId;
    private final String itemsTable;
    private final String locksTable;
    private final String playersTable;
    private volatile int lockTimeoutSeconds;

    public InventoryRepository(DatabaseManager database, String serverId, int lockTimeoutSeconds) {
        this.database = database;
        this.serverId = serverId;
        this.lockTimeoutSeconds = lockTimeoutSeconds;
        String p = database.tablePrefix();
        this.itemsTable = "`" + p + "items`";
        this.locksTable = "`" + p + "locks`";
        this.playersTable = "`" + p + "players`";
    }

    public String serverId() {
        return serverId;
    }

    public void setLockTimeoutSeconds(int lockTimeoutSeconds) {
        this.lockTimeoutSeconds = lockTimeoutSeconds;
    }

    // ------------------------------------------------------------------
    //  ロック
    // ------------------------------------------------------------------

    /**
     * インベントリのロック取得を試みる。
     * ロックが存在しない・自サーバーが保持している・期限切れ のいずれかの場合に取得できる。
     */
    public LockResult tryLock(UUID owner) throws SQLException {
        LockResult result = null;
        for (int attempt = 0; attempt < 3 && result == null; attempt++) {
            result = tryLockOnce(owner);
        }
        return result != null ? result : LockResult.denied("unknown");
    }

    /**
     * @return 結果。確認中にロックが解放され判定できなかった場合は null
     */
    private LockResult tryLockOnce(UUID owner) throws SQLException {
        String uuid = owner.toString();
        try (Connection c = database.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT IGNORE INTO " + locksTable + " (player_uuid, server_id, locked_at) VALUES (?, ?, UNIX_TIMESTAMP())")) {
                ps.setString(1, uuid);
                ps.setString(2, serverId);
                if (ps.executeUpdate() > 0) {
                    return LockResult.success();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE " + locksTable + " SET server_id = ?, locked_at = UNIX_TIMESTAMP()"
                            + " WHERE player_uuid = ? AND (server_id = ? OR locked_at < UNIX_TIMESTAMP() - ?)")) {
                ps.setString(1, serverId);
                ps.setString(2, uuid);
                ps.setString(3, serverId);
                ps.setInt(4, lockTimeoutSeconds);
                if (ps.executeUpdate() > 0) {
                    return LockResult.success();
                }
            }
            String holder = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT server_id FROM " + locksTable + " WHERE player_uuid = ?")) {
                ps.setString(1, uuid);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        holder = rs.getString(1);
                    }
                }
            }
            if (serverId.equals(holder)) {
                // 自サーバーが保持している (affected rows の扱いの差異対策)
                return LockResult.success();
            }
            if (holder == null) {
                // 確認の間にロックが解放された → 再試行
                return null;
            }
            return LockResult.denied(holder);
        }
    }

    /**
     * 自サーバーが保持しているロックを解放する
     */
    public void releaseLock(UUID owner) throws SQLException {
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM " + locksTable + " WHERE player_uuid = ? AND server_id = ?")) {
            ps.setString(1, owner.toString());
            ps.setString(2, serverId);
            ps.executeUpdate();
        }
    }

    /**
     * 自サーバーが保持しているすべてのロックを解放する (起動時・停止時)
     */
    public int releaseAllLocks() throws SQLException {
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM " + locksTable + " WHERE server_id = ?")) {
            ps.setString(1, serverId);
            return ps.executeUpdate();
        }
    }

    /**
     * ロックの有効期限を延長する
     *
     * @return ロックを失っていたプレイヤーの UUID
     */
    public Set<UUID> heartbeat(Collection<UUID> owners) throws SQLException {
        Set<UUID> lost = new HashSet<>();
        if (owners.isEmpty()) {
            return lost;
        }
        List<UUID> list = new ArrayList<>(owners);
        try (Connection c = database.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE " + locksTable + " SET locked_at = UNIX_TIMESTAMP() WHERE player_uuid = ? AND server_id = ?")) {
                for (UUID owner : list) {
                    ps.setString(1, owner.toString());
                    ps.setString(2, serverId);
                    ps.addBatch();
                }
                // バッチ実行の戻り値はドライバー設定 (一括実行時の SUCCESS_NO_INFO、useAffectedRows 等) に
                // 左右されるため、喪失判定には使わず、下の SELECT で実際の保持状況を確認する
                ps.executeBatch();
            }

            Set<String> held = new HashSet<>();
            StringBuilder placeholders = new StringBuilder();
            for (int i = 0; i < list.size(); i++) {
                placeholders.append(i == 0 ? "?" : ", ?");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT player_uuid FROM " + locksTable + " WHERE server_id = ? AND player_uuid IN (" + placeholders + ")")) {
                ps.setString(1, serverId);
                for (int i = 0; i < list.size(); i++) {
                    ps.setString(i + 2, list.get(i).toString());
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        held.add(rs.getString(1));
                    }
                }
            }
            for (UUID owner : list) {
                if (!held.contains(owner.toString())) {
                    lost.add(owner);
                }
            }
        }
        return lost;
    }

    // ------------------------------------------------------------------
    //  アイテム
    // ------------------------------------------------------------------

    /**
     * 0 〜 size-1 のスロットのアイテムを読み込む
     */
    public Map<Integer, StoredItem> load(UUID owner, int size) throws SQLException {
        Map<Integer, StoredItem> items = new HashMap<>();
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT slot, data_version, item, fallback FROM " + itemsTable + " WHERE player_uuid = ? AND slot >= 0 AND slot < ?")) {
            ps.setString(1, owner.toString());
            ps.setInt(2, size);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.put(rs.getInt(1), new StoredItem(rs.getInt(2), rs.getBytes(3), rs.getString(4)));
                }
            }
        }
        return items;
    }

    /**
     * 0 〜 size-1 のスロットの内容を置き換えて保存する。
     * size 以上のスロット (設定でサイズを減らした場合など) のデータは変更しない。
     *
     * @param release 保存後にロックを解放するか
     * @throws LockLostException ロックが他サーバーに取得されていた、またはロックが存在しなかった場合 (データは書き込まれない)
     */
    public void save(UUID owner, int size, Map<Integer, StoredItem> items, boolean release)
            throws SQLException, LockLostException {
        save(owner, size, items, release, null);
    }

    /**
     * 0 〜 size-1 のスロットの内容を保存する。
     * <p>
     * {@code previous} (現在データベースに保存されている内容) が分かっている場合は、
     * 変更・追加されたスロットのみを書き込み、空になったスロットのみを削除する (差分保存)。
     * 不明な場合 (null) は範囲内のスロットをすべて置き換える。
     *
     * @param previous 現在データベースに保存されている 0 〜 size-1 の内容 (不明な場合は null)
     * @param release  保存後にロックを解放するか
     * @throws LockLostException ロックが他サーバーに取得されていた、またはロックが存在しなかった場合 (データは書き込まれない)
     */
    public void save(UUID owner, int size, Map<Integer, StoredItem> items, boolean release,
                     Map<Integer, StoredItem> previous) throws SQLException, LockLostException {
        String uuid = owner.toString();
        try (Connection c = database.getConnection()) {
            c.setAutoCommit(false);
            try {
                // ロックの所有権を確認 (行ロックを取得し、他サーバーの介入を防ぐ)
                String holder = null;
                boolean exists = false;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT server_id FROM " + locksTable + " WHERE player_uuid = ? FOR UPDATE")) {
                    ps.setString(1, uuid);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            exists = true;
                            holder = rs.getString(1);
                        }
                    }
                }
                // ロック行が存在しない場合も所有権を失ったものとして扱う。
                // (期限切れ後に他サーバーがロックを取得 → 保存 → 解放した可能性があり、
                //  ここで書き込むと他サーバーが保存した新しい内容を古い内容で上書きしてしまう)
                if (!exists || !serverId.equals(holder)) {
                    c.rollback();
                    throw new LockLostException(holder);
                }

                if (previous != null) {
                    writeDiff(c, uuid, size, items, previous);
                } else {
                    writeAll(c, uuid, size, items);
                }

                try (PreparedStatement ps = c.prepareStatement(release
                        ? "DELETE FROM " + locksTable + " WHERE player_uuid = ? AND server_id = ?"
                        : "UPDATE " + locksTable + " SET locked_at = UNIX_TIMESTAMP() WHERE player_uuid = ? AND server_id = ?")) {
                    ps.setString(1, uuid);
                    ps.setString(2, serverId);
                    ps.executeUpdate();
                }

                c.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    c.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    /**
     * 範囲内のスロットをすべて削除してから書き込む
     */
    private void writeAll(Connection c, String uuid, int size, Map<Integer, StoredItem> items) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM " + itemsTable + " WHERE player_uuid = ? AND slot >= 0 AND slot < ?")) {
            ps.setString(1, uuid);
            ps.setInt(2, size);
            ps.executeUpdate();
        }

        if (!items.isEmpty()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO " + itemsTable + " (player_uuid, slot, data_version, item, fallback, updated_at)"
                            + " VALUES (?, ?, ?, ?, ?, UNIX_TIMESTAMP())")) {
                for (Map.Entry<Integer, StoredItem> entry : items.entrySet()) {
                    if (entry.getKey() < 0 || entry.getKey() >= size) continue;
                    ps.setString(1, uuid);
                    ps.setInt(2, entry.getKey());
                    ps.setInt(3, entry.getValue().dataVersion());
                    ps.setBytes(4, entry.getValue().data());
                    ps.setString(5, entry.getValue().fallback());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
    }

    /**
     * 前回保存した内容との差分のみを書き込む。
     * 変更・追加は UPSERT とするため、previous が実際の内容とずれていても書き込み漏れは起きない。
     */
    private void writeDiff(Connection c, String uuid, int size, Map<Integer, StoredItem> items,
                           Map<Integer, StoredItem> previous) throws SQLException {
        List<Integer> removed = new ArrayList<>();
        for (Integer slot : previous.keySet()) {
            if (slot >= 0 && slot < size && !items.containsKey(slot)) {
                removed.add(slot);
            }
        }
        if (!removed.isEmpty()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM " + itemsTable + " WHERE player_uuid = ? AND slot = ?")) {
                for (Integer slot : removed) {
                    ps.setString(1, uuid);
                    ps.setInt(2, slot);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }

        boolean any = false;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO " + itemsTable + " (player_uuid, slot, data_version, item, fallback, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, UNIX_TIMESTAMP())"
                        + " ON DUPLICATE KEY UPDATE data_version = VALUES(data_version), item = VALUES(item),"
                        + " fallback = VALUES(fallback), updated_at = VALUES(updated_at)")) {
            for (Map.Entry<Integer, StoredItem> entry : items.entrySet()) {
                int slot = entry.getKey();
                if (slot < 0 || slot >= size) continue;
                if (entry.getValue().equals(previous.get(slot))) continue;
                ps.setString(1, uuid);
                ps.setInt(2, slot);
                ps.setInt(3, entry.getValue().dataVersion());
                ps.setBytes(4, entry.getValue().data());
                ps.setString(5, entry.getValue().fallback());
                ps.addBatch();
                any = true;
            }
            if (any) {
                ps.executeBatch();
            }
        }
    }

    // ------------------------------------------------------------------
    //  プレイヤー名
    // ------------------------------------------------------------------

    public void updatePlayerName(UUID uuid, String name) throws SQLException {
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + playersTable + " (player_uuid, player_name, updated_at) VALUES (?, ?, UNIX_TIMESTAMP())"
                             + " ON DUPLICATE KEY UPDATE player_name = VALUES(player_name), updated_at = VALUES(updated_at)")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, name);
            ps.executeUpdate();
        }
    }

    /**
     * 名前からプレイヤーを検索する (大文字・小文字は区別しない)
     */
    public PlayerProfile findPlayerByName(String name) throws SQLException {
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT player_uuid, player_name FROM " + playersTable
                             + " WHERE player_name = ? ORDER BY updated_at DESC LIMIT 1")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new PlayerProfile(UUID.fromString(rs.getString(1)), rs.getString(2));
                }
            }
        }
        return null;
    }

    public static final class PlayerProfile {
        private final UUID uuid;
        private final String name;

        public PlayerProfile(UUID uuid, String name) {
            this.uuid = uuid;
            this.name = name;
        }

        public UUID uuid() {
            return uuid;
        }

        public String name() {
            return name;
        }
    }
}
