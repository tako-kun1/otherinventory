package com.necnion8.otherinventory;

import com.necnion8.otherinventory.command.OICommand;
import com.necnion8.otherinventory.config.Messages;
import com.necnion8.otherinventory.config.PluginSettings;
import com.necnion8.otherinventory.database.DatabaseManager;
import com.necnion8.otherinventory.database.InventoryRepository;
import com.necnion8.otherinventory.inventory.GuiItems;
import com.necnion8.otherinventory.inventory.ItemCodec;
import com.necnion8.otherinventory.inventory.SessionManager;
import com.necnion8.otherinventory.listener.InventoryListener;
import com.necnion8.otherinventory.listener.PlayerListener;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Level;

/**
 * OtherInventory - 複数サーバー間で共有できる追加インベントリ
 */
public final class OtherInventoryPlugin extends JavaPlugin {

    private static OtherInventoryPlugin instance;

    private PluginSettings settings;
    private Messages messages;
    private GuiItems guiItems;
    private DatabaseManager database;
    private InventoryRepository repository;
    private SessionManager sessionManager;
    private String serverId;

    public static OtherInventoryPlugin getInstance() {
        return instance;
    }

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        loadConfiguration();

        try {
            serverId = resolveServerId();
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "サーバー ID の読み込み/保存に失敗しました", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        database = new DatabaseManager(settings.database());
        try {
            database.connect();
            database.createTables();
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "データベースに接続できませんでした。config.yml の database 設定を確認してください。", e);
            database.close();
            database = null;
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        repository = new InventoryRepository(database, serverId, settings.lockTimeoutSeconds());
        try {
            // 前回クラッシュ等で残った自サーバーのロックを解放する
            int released = repository.releaseAllLocks();
            if (released > 0) {
                getLogger().info("前回残っていたロックを " + released + " 件解放しました。");
            }
        } catch (Exception e) {
            getLogger().log(Level.WARNING, "残存ロックの解放に失敗しました", e);
        }

        sessionManager = new SessionManager(this);
        sessionManager.startTasks();

        getServer().getPluginManager().registerEvents(new InventoryListener(this), this);
        getServer().getPluginManager().registerEvents(new PlayerListener(this), this);

        PluginCommand command = getCommand("otherinventory");
        if (command != null) {
            OICommand executor = new OICommand(this);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }

        getLogger().info("OtherInventory を有効化しました (サーバー ID: " + serverId
                + ", スロット数: " + settings.inventorySize() + ")");
    }

    @Override
    public void onDisable() {
        if (sessionManager != null) {
            sessionManager.shutdown();
            sessionManager = null;
        }
        if (database != null) {
            database.close();
            database = null;
        }
        instance = null;
    }

    private void loadConfiguration() {
        this.settings = PluginSettings.load(getConfig(), getLogger());
        this.messages = new Messages(getConfig().getConfigurationSection("messages"));
        this.guiItems = new GuiItems(this, getConfig().getConfigurationSection("gui"));
        ItemCodec.configure(
                getConfig().getBoolean("compatibility.allow-downgrade", true),
                getConfig().getBoolean("compatibility.legacy-material-mapping", true));
    }

    /**
     * 設定を再読み込みする。開いているインベントリはすべて保存して閉じる。
     *
     * @return データベース設定が変更されていたか (再起動が必要)
     */
    public boolean reload() {
        sessionManager.closeAllSessions();
        reloadConfig();
        loadConfiguration();
        repository.setLockTimeoutSeconds(settings.lockTimeoutSeconds());
        sessionManager.startTasks();
        return !settings.database().equals(database.settings());
    }

    /**
     * サーバー ID を取得する。設定が空の場合は server-id.txt から読み込み、無ければ生成する。
     */
    private String resolveServerId() throws IOException {
        String configured = getConfig().getString("server-id", "");
        if (configured != null && !configured.trim().isEmpty()) {
            return truncate(configured.trim());
        }
        Path file = getDataFolder().toPath().resolve("server-id.txt");
        if (Files.exists(file)) {
            String stored = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
            if (!stored.isEmpty()) {
                return truncate(stored);
            }
        }
        String generated = "server-" + UUID.randomUUID().toString().substring(0, 8);
        Files.createDirectories(file.getParent());
        Files.write(file, generated.getBytes(StandardCharsets.UTF_8));
        getLogger().info("サーバー ID を自動生成しました: " + generated);
        return generated;
    }

    private static String truncate(String id) {
        return id.length() > 64 ? id.substring(0, 64) : id;
    }

    public PluginSettings settings() {
        return settings;
    }

    public Messages messages() {
        return messages;
    }

    public GuiItems guiItems() {
        return guiItems;
    }

    public InventoryRepository repository() {
        return repository;
    }

    public SessionManager sessionManager() {
        return sessionManager;
    }

    public String serverId() {
        return serverId;
    }

    /**
     * アイテムに記録されている投入サーバー ID を取得する (未記録の場合は null)
     */
    public String getItemServerId(org.bukkit.inventory.ItemStack item) {
        return ItemCodec.getServerId(item);
    }

    /**
     * アイテムが最初に OtherInventory に投入されたサーバー ID を取得する (未記録の場合は null)
     */
    public String getItemOriginServerId(org.bukkit.inventory.ItemStack item) {
        return ItemCodec.getOriginServerId(item);
    }

    /**
     * アイテムに投入サーバー ID を書き込んだ ItemStack を返す
     */
    public org.bukkit.inventory.ItemStack setItemServerId(org.bukkit.inventory.ItemStack item, String targetServerId, boolean overwrite) {
        return ItemCodec.applyServerId(item, targetServerId, overwrite);
    }

    /**
     * このサーバーの設定で OtherInventory への投入が禁止されているアイテムか判定する
     */
    public boolean isDisabledItem(org.bukkit.inventory.ItemStack item) {
        return settings != null && settings.isDisabledItem(item);
    }
}
