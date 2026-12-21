package com.necnion8.otherinventory.inventory;

import com.necnion8.otherinventory.OtherInventoryPlugin;
import com.necnion8.otherinventory.database.InventoryRepository;
import com.necnion8.otherinventory.database.LockLostException;
import com.necnion8.otherinventory.database.LockResult;
import com.necnion8.otherinventory.database.StoredItem;
import com.necnion8.otherinventory.config.PluginSettings;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 共有インベントリのセッション (読み込み・保存・ロック) を管理する。
 * <p>
 * データベース処理はすべて単一スレッドの Executor で順番に実行する。
 * これにより「閉じた直後に開き直す」場合でも、保存が完了してから読み込みが行われる。
 */
public final class SessionManager {

    private static final int SAVE_ATTEMPTS = 3;

    private final OtherInventoryPlugin plugin;
    private final Logger logger;
    private final ExecutorService executor;
    /**
     * ハートビート専用のスレッド。保存処理 (再試行の待機を含む) の完了を待たずにロックを延長するため、
     * 通常の DB 処理とは分けて実行する。ハートビートは他の処理と順序を揃える必要が無い。
     */
    private final ExecutorService heartbeatExecutor;

    /** 開いているセッション (メインスレッドのみ) */
    private final Map<UUID, InventorySession> sessions = new HashMap<>();
    /** 読み込み中のインベントリと、読み込み後に開くプレイヤー (viewer UUID → 編集可否, メインスレッドのみ) */
    private final Map<UUID, Map<UUID, Boolean>> loading = new HashMap<>();

    private BukkitTask heartbeatTask;
    private BukkitTask autosaveTask;
    private volatile boolean shuttingDown;

    public SessionManager(OtherInventoryPlugin plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "OtherInventory-DB");
            thread.setDaemon(true);
            return thread;
        });
        this.heartbeatExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "OtherInventory-Heartbeat");
            thread.setDaemon(true);
            return thread;
        });
    }

    // ------------------------------------------------------------------
    //  定期処理
    // ------------------------------------------------------------------

    public void startTasks() {
        stopTasks();
        PluginSettings settings = plugin.settings();
        long heartbeatTicks = settings.heartbeatSeconds() * 20L;
        heartbeatTask = Bukkit.getScheduler().runTaskTimer(plugin, this::heartbeat, heartbeatTicks, heartbeatTicks);
        if (settings.autosaveSeconds() > 0) {
            long autosaveTicks = settings.autosaveSeconds() * 20L;
            autosaveTask = Bukkit.getScheduler().runTaskTimer(plugin, this::autosave, autosaveTicks, autosaveTicks);
        }
    }

    public void stopTasks() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel();
            heartbeatTask = null;
        }
        if (autosaveTask != null) {
            autosaveTask.cancel();
            autosaveTask = null;
        }
    }

    private void heartbeat() {
        // ハートビート送信時点のセッションを控えておき、結果が返るまでに開き直された新しいセッションを誤って閉じないようにする
        Map<UUID, InventorySession> snapshot = new HashMap<>(sessions);
        Set<UUID> owners = new LinkedHashSet<>(snapshot.keySet());
        owners.addAll(loading.keySet());
        if (owners.isEmpty()) return;
        InventoryRepository repository = plugin.repository();
        heartbeatExecutor.execute(() -> {
            try {
                Set<UUID> lost = repository.heartbeat(owners);
                for (UUID owner : lost) {
                    logger.warning("排他ロックのハートビート更新時に対象レコードが見つかりませんでした (playerUuid=" + owner
                            + ", serverId=" + repository.serverId()
                            + ")。ロック期限切れまたは他サーバーによる奪取の可能性があるため、このサーバーのセッションを強制終了します。");
                    InventorySession session = snapshot.get(owner);
                    if (session != null) {
                        runSync(() -> onLockLost(session));
                    }
                }
            } catch (Exception e) {
                logger.log(Level.WARNING, "排他ロックのハートビート更新クエリ (locks テーブル UPDATE) に失敗しました", e);
            }
        });
    }

    /**
     * ロックを失ったセッションを強制終了する (メインスレッド)。
     * <p>
     * 他サーバーが同じインベントリを開いている可能性があるため、これ以上の操作・保存はさせない。
     * 閉じた時点の内容はデータベースには書き込まず、最後の保存依頼以降に変更があれば failed-saves へ退避する。
     */
    private void onLockLost(InventorySession session) {
        if (session.isClosed()) return;
        // 閉じる前に、直前の操作で配置されたアイテムも含めた内容を確定させる
        InventorySession.Snapshot snapshot = takeSnapshot(session);
        session.markClosed();
        sessions.remove(session.owner(), session);

        for (HumanEntity viewer : session.viewers()) {
            viewer.closeInventory();
            if (viewer instanceof Player) {
                plugin.messages().send((Player) viewer, "lock-lost", "player", session.ownerName());
            }
        }

        if (snapshot.dirty()) {
            UUID owner = session.owner();
            String ownerName = session.ownerName();
            executor.execute(() -> writeBackup(owner, ownerName, snapshot.items()));
        }
    }

    private void autosave() {
        for (InventorySession session : sessions.values()) {
            if (session.isClosed()) continue;
            InventorySession.Snapshot snapshot = takeSnapshot(session);
            if (snapshot.dirty()) {
                session.markSaveRequested(snapshot);
                submitSave(session, snapshot, false);
            }
        }
    }

    // ------------------------------------------------------------------
    //  開く
    // ------------------------------------------------------------------

    /**
     * viewer に ownerId の共有インベントリを編集可能モードで開かせる
     */
    public void open(Player viewer, UUID ownerId, String ownerName) {
        open(viewer, ownerId, ownerName, true);
    }

    /**
     * viewer に ownerId の共有インベントリを開かせる
     *
     * @param editable true なら編集可能、false なら閲覧専用
     */
    public void open(Player viewer, UUID ownerId, String ownerName, boolean editable) {
        if (shuttingDown) return;

        InventorySession session = sessions.get(ownerId);
        if (session != null && !session.isClosed()) {
            openSessionFor(viewer, session, editable);
            return;
        }

        Map<UUID, Boolean> waiting = loading.get(ownerId);
        if (waiting != null) {
            waiting.put(viewer.getUniqueId(), editable);
            return;
        }
        waiting = new LinkedHashMap<>();
        waiting.put(viewer.getUniqueId(), editable);
        loading.put(ownerId, waiting);

        plugin.messages().send(viewer, "loading");
        beginLoad(ownerId, ownerName, 0);
    }

    private void openSessionFor(Player viewer, InventorySession session, boolean editable) {
        session.openFor(viewer, 0, editable);
        if (!editable) {
            plugin.messages().send(viewer, "opening-readonly", "player", session.ownerName());
        }
    }

    private void beginLoad(UUID ownerId, String ownerName, int attempt) {
        PluginSettings settings = plugin.settings();
        int size = settings.inventorySize();
        int rowsPerPage = settings.rowsPerPage();
        InventoryRepository repository = plugin.repository();

        executor.execute(() -> {
            LockResult lock;
            try {
                lock = repository.tryLock(ownerId);
            } catch (Exception e) {
                logger.log(Level.SEVERE, "排他ロック取得クエリ (locks テーブル) の実行に失敗しました (playerUuid=" + ownerId + ")", e);
                runSync(() -> onLoadFailed(ownerId));
                return;
            }

            if (!lock.acquired()) {
                runSync(() -> onLockDenied(ownerId, ownerName, attempt, lock.holder()));
                return;
            }

            Map<Integer, StoredItem> data;
            try {
                data = repository.load(ownerId, size);
            } catch (Exception e) {
                logger.log(Level.SEVERE, "インベントリスロット (items テーブル) の SELECT 読み込みに失敗しました (playerUuid=" + ownerId + ")", e);
                try {
                    repository.releaseLock(ownerId);
                } catch (Exception ignored) {
                }
                runSync(() -> onLoadFailed(ownerId));
                return;
            }

            // GZIP 展開・DataFixer によるアップグレード・予備データの解析は重いため、
            // 対応環境 (Paper 1.15+) ではメインスレッドを止めないよう DB スレッドで済ませておく
            Map<Integer, org.bukkit.inventory.ItemStack> predecoded = predecode(data, size);

            runSync(() -> onLoaded(ownerId, ownerName, PageLayout.of(size, rowsPerPage), data, predecoded));
        });
    }

    /**
     * メインスレッド以外でアイテムを復元できる環境であれば、事前に復元しておく (DB スレッド)。
     *
     * @return 全体スロット番号 → アイテム (null は読み込めないアイテム)。事前復元しない場合は null。
     *         復元中に予期しない例外が発生したスロットは含めない (メインスレッドで改めて復元する)
     */
    private Map<Integer, org.bukkit.inventory.ItemStack> predecode(Map<Integer, StoredItem> data, int size) {
        if (!ItemCodec.supportsAsyncDecode() || data.isEmpty()) {
            return null;
        }
        Map<Integer, org.bukkit.inventory.ItemStack> result = new HashMap<>();
        for (Map.Entry<Integer, StoredItem> entry : data.entrySet()) {
            int slot = entry.getKey();
            if (slot < 0 || slot >= size) continue;
            try {
                result.put(slot, ItemCodec.decode(entry.getValue(), logger));
            } catch (Throwable t) {
                logger.log(Level.FINE, "アイテムの事前復元に失敗したため、メインスレッドで復元します (slot=" + slot + ")", t);
            }
        }
        return result;
    }

    private void onLockDenied(UUID ownerId, String ownerName, int attempt, String holder) {
        if (!loading.containsKey(ownerId)) return;
        PluginSettings settings = plugin.settings();
        if (attempt < settings.lockRetryCount()) {
            // サーバー移動直後は移動元の保存が終わっていない可能性があるため、少し待って再試行する
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!shuttingDown && loading.containsKey(ownerId)) {
                    beginLoad(ownerId, ownerName, attempt + 1);
                }
            }, settings.lockRetryIntervalTicks());
            return;
        }
        for (Player player : takeWaitingPlayers(ownerId)) {
            plugin.messages().send(player, "locked", "server", holder);
        }
    }

    private void onLoadFailed(UUID ownerId) {
        for (Player player : takeWaitingPlayers(ownerId)) {
            plugin.messages().send(player, "load-failed");
        }
    }

    private void onLoaded(UUID ownerId, String ownerName, PageLayout layout, Map<Integer, StoredItem> data,
                          Map<Integer, org.bukkit.inventory.ItemStack> predecoded) {
        PluginSettings settings = plugin.settings();
        PageLayout current = PageLayout.of(settings.inventorySize(), settings.rowsPerPage());
        if (layout.totalSlots() != current.totalSlots() || layout.slotsPerPage() != current.slotsPerPage()) {
            // 読み込み中に /oi reload でサイズ・ページ構成が変更された: 新しい設定で読み込み直す (ロックは保持したまま)
            beginLoad(ownerId, ownerName, 0);
            return;
        }
        List<WaitingViewer> viewers = takeWaitingViewers(ownerId);

        InventorySession session = new InventorySession(ownerId, ownerName, layout, data, predecoded,
                plugin.guiItems(), settings.title(), settings.titlePaged(),
                settings.titleReadonly(), settings.titleReadonlyPaged(),
                plugin.repository().serverId(), logger);
        sessions.put(ownerId, session);

        for (WaitingViewer viewer : viewers) {
            openSessionFor(viewer.player, session, viewer.editable);
        }
        if (!session.hasViewers()) {
            // 読み込み中に全員ログアウトした等
            finalizeSession(session);
        }
    }

    private List<Player> takeWaitingPlayers(UUID ownerId) {
        List<Player> players = new ArrayList<>();
        for (WaitingViewer viewer : takeWaitingViewers(ownerId)) {
            players.add(viewer.player);
        }
        return players;
    }

    private List<WaitingViewer> takeWaitingViewers(UUID ownerId) {
        List<WaitingViewer> viewers = new ArrayList<>();
        Map<UUID, Boolean> waiting = loading.remove(ownerId);
        if (waiting != null) {
            for (Map.Entry<UUID, Boolean> entry : waiting.entrySet()) {
                Player player = Bukkit.getPlayer(entry.getKey());
                if (player != null && player.isOnline()) {
                    viewers.add(new WaitingViewer(player, Boolean.TRUE.equals(entry.getValue())));
                }
            }
        }
        return viewers;
    }

    // ------------------------------------------------------------------
    //  ページ切り替え / 閉じる
    // ------------------------------------------------------------------

    public void switchPage(Player player, InventorySession session, int page) {
        switchPage(player, session, page, true);
    }

    public void switchPage(Player player, InventorySession session, int page, boolean editable) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!session.isClosed() && player.isOnline()) {
                session.openFor(player, page, editable);
            }
        });
    }

    /**
     * いずれかのページが閉じられた時に呼ばれる。
     * ページ切り替えの可能性があるため、1 tick 後に誰も開いていなければセッションを終了する。
     */
    public void onInventoryClosed(InventorySession session) {
        if (shuttingDown || session.isClosed()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!shuttingDown && !session.isClosed() && !session.hasViewers()) {
                finalizeSession(session);
            }
        });
    }

    /**
     * セッションを終了し、保存とロック解放を行う
     */
    private void finalizeSession(InventorySession session) {
        if (session.isClosed()) return;
        session.markClosed();
        sessions.remove(session.owner(), session);
        InventorySession.Snapshot snapshot = takeSnapshot(session);
        session.markSaveRequested(snapshot);
        submitSave(session, snapshot, true);
    }

    /**
     * 開いているすべてのセッションを閉じて保存する (設定再読み込み時)
     */
    public void closeAllSessions() {
        for (InventorySession session : new ArrayList<>(sessions.values())) {
            List<HumanEntity> viewers = session.viewers();
            finalizeSession(session);
            for (HumanEntity viewer : viewers) {
                viewer.closeInventory();
            }
        }
    }

    private void submitSave(InventorySession session, InventorySession.Snapshot snapshot, boolean release) {
        UUID owner = session.owner();
        int size = session.size();
        InventoryRepository repository = plugin.repository();

        executor.execute(() -> {
            if (!snapshot.dirty()) {
                if (release) {
                    try {
                        repository.releaseLock(owner);
                    } catch (Exception e) {
                        logger.log(Level.WARNING, "未変更セッション終了時の排他ロック解放 (locks テーブル DELETE) に失敗しました (playerUuid=" + owner + ")", e);
                    }
                }
                return;
            }

            for (int attempt = 1; attempt <= SAVE_ATTEMPTS; attempt++) {
                try {
                    // DB の内容が確定している場合は差分のみを書き込む (不明な場合は全スロットを書き直す)
                    repository.save(owner, size, snapshot.items(), release, session.confirmedOnDatabase());
                    session.setConfirmedOnDatabase(snapshot.items());
                    return;
                } catch (LockLostException e) {
                    session.setConfirmedOnDatabase(null);
                    logger.severe("排他ロック所有権の喪失により DB トランザクションをロールバックしました (playerUuid=" + owner
                            + ", currentHolder=" + (e.holder() != null ? e.holder() : "なし")
                            + ")。ロールバックされたスナップショットを failed-saves ディレクトリへローカル退避し、セッションを強制終了します。");
                    writeBackup(owner, session.ownerName(), snapshot.items());
                    // 自動保存中だった場合は、開いたままのセッションを閉じて二重編集を防ぐ
                    // (このスナップショット以降に変更があった分は onLockLost 側で追加退避される)
                    runSync(() -> onLockLost(session));
                    return;
                } catch (Exception e) {
                    // コミットの成否が不明な場合もあるため、次回 (再試行を含む) は全スロットを書き直す
                    session.setConfirmedOnDatabase(null);
                    logger.log(Level.WARNING, "インベントリ DB 保存トランザクションに失敗しました (試行 "
                            + attempt + "/" + SAVE_ATTEMPTS + ", playerUuid=" + owner + ")", e);
                    if (attempt < SAVE_ATTEMPTS) {
                        try {
                            Thread.sleep(1000L * attempt);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }
            session.markSaveFailed();
            writeBackup(owner, session.ownerName(), snapshot.items());
        });
    }

    /**
     * セッションの内容を取得する (メインスレッド)。
     * シリアライズできなかったアイテムがあれば、Bukkit 標準の YAML 形式で failed-saves へ退避する。
     */
    private InventorySession.Snapshot takeSnapshot(InventorySession session) {
        InventorySession.Snapshot snapshot = session.snapshot();
        if (!snapshot.unserializable().isEmpty()) {
            writeUnserializableBackup(session, snapshot.unserializable());
        }
        return snapshot;
    }

    /**
     * シリアライズできなかったアイテムを書き出す (メインスレッド。ItemStack の YAML 変換は Bukkit API を使うため)
     */
    private void writeUnserializableBackup(InventorySession session, Map<Integer, org.bukkit.inventory.ItemStack> items) {
        try {
            File dir = new File(plugin.getDataFolder(), "failed-saves");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("ディレクトリを作成できません: " + dir);
            }
            String time = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date());
            File file = new File(dir, session.owner() + "-" + time + "-unserializable.yml");
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("owner", session.owner().toString());
            yaml.set("owner-name", session.ownerName());
            yaml.set("server-id", plugin.repository().serverId());
            for (Map.Entry<Integer, org.bukkit.inventory.ItemStack> entry : items.entrySet()) {
                yaml.set("items." + entry.getKey(), entry.getValue());
            }
            yaml.save(file);
            logger.severe("シリアライズできなかったアイテムを退避しました: " + file.getPath());
        } catch (Throwable t) {
            logger.log(Level.SEVERE, "シリアライズできなかったアイテムの退避に失敗しました (playerUuid=" + session.owner() + ")", t);
        }
    }

    /**
     * 保存できなかったデータをファイルに書き出す (手動復旧用)
     */
    private void writeBackup(UUID owner, String ownerName, Map<Integer, StoredItem> items) {
        try {
            File dir = new File(plugin.getDataFolder(), "failed-saves");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("ディレクトリを作成できません: " + dir);
            }
            String time = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date());
            File file = new File(dir, owner + "-" + time + ".yml");
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("owner", owner.toString());
            yaml.set("owner-name", ownerName);
            yaml.set("server-id", plugin.repository().serverId());
            for (Map.Entry<Integer, StoredItem> entry : items.entrySet()) {
                String path = "items." + entry.getKey();
                yaml.set(path + ".data-version", entry.getValue().dataVersion());
                yaml.set(path + ".data", Base64.getEncoder().encodeToString(entry.getValue().data()));
                if (entry.getValue().fallback() != null) {
                    yaml.set(path + ".fallback", entry.getValue().fallback());
                }
            }
            yaml.save(file);
            logger.severe("インベントリのバックアップを保存しました: " + file.getPath());
        } catch (Exception e) {
            logger.log(Level.SEVERE, "インベントリのバックアップ作成に失敗しました: " + owner, e);
        }
    }

    // ------------------------------------------------------------------
    //  汎用
    // ------------------------------------------------------------------

    /**
     * データベース処理を非同期で実行し、結果をメインスレッドで受け取る
     */
    public <T> void query(DatabaseTask<T> task, Consumer<T> onSuccess, Consumer<Exception> onError) {
        executor.execute(() -> {
            try {
                T result = task.run(plugin.repository());
                runSync(() -> onSuccess.accept(result));
            } catch (Exception e) {
                runSync(() -> onError.accept(e));
            }
        });
    }

    /**
     * データベース処理を非同期で実行する (結果不要)
     */
    public void execute(DatabaseTask<?> task) {
        executor.execute(() -> {
            try {
                task.run(plugin.repository());
            } catch (Exception e) {
                logger.log(Level.WARNING, "データベース処理に失敗しました", e);
            }
        });
    }

    private void runSync(Runnable runnable) {
        if (shuttingDown || !plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(plugin, runnable);
        } catch (IllegalStateException ignored) {
            // プラグイン停止中
        }
    }

    public boolean isShuttingDown() {
        return shuttingDown;
    }

    /**
     * プラグイン停止時の処理。開いているインベントリをすべて保存し、ロックを解放する。
     */
    public void shutdown() {
        shuttingDown = true;
        stopTasks();
        heartbeatExecutor.shutdownNow();

        for (InventorySession session : new ArrayList<>(sessions.values())) {
            if (session.isClosed()) continue;
            session.markClosed();
            InventorySession.Snapshot snapshot = takeSnapshot(session);
            List<HumanEntity> viewers = session.viewers();
            for (HumanEntity viewer : viewers) {
                viewer.closeInventory();
            }
            submitSave(session, snapshot, true);
        }
        sessions.clear();
        loading.clear();

        InventoryRepository repository = plugin.repository();
        executor.execute(() -> {
            try {
                repository.releaseAllLocks();
            } catch (Exception e) {
                logger.log(Level.WARNING, "ロックの解放に失敗しました", e);
            }
        });

        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                logger.severe("データベース処理が 30 秒以内に完了しませんでした。一部のデータが保存されていない可能性があります。");
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class WaitingViewer {
        private final Player player;
        private final boolean editable;

        private WaitingViewer(Player player, boolean editable) {
            this.player = player;
            this.editable = editable;
        }
    }

    @FunctionalInterface
    public interface DatabaseTask<T> {
        T run(InventoryRepository repository) throws Exception;
    }
}
