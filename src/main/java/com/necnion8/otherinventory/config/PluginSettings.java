package com.necnion8.otherinventory.config;

import com.necnion8.otherinventory.inventory.ItemCodec;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * config.yml から読み込んだ設定値
 */
public final class PluginSettings {

    private static final Pattern TABLE_PREFIX_PATTERN = Pattern.compile("[A-Za-z0-9_]*");

    private final DatabaseSettings database;
    private final int inventorySize;
    private final int rowsPerPage;
    private final String title;
    private final String titlePaged;
    private final String titleReadonly;
    private final String titleReadonlyPaged;
    private final int lockTimeoutSeconds;
    private final int heartbeatSeconds;
    private final int lockRetryCount;
    private final int lockRetryIntervalTicks;
    private final int autosaveSeconds;
    private final List<String> disabledItemRules;
    private final Set<String> exactDisabledMaterials;
    private final List<Pattern> wildcardDisabledPatterns;

    private PluginSettings(DatabaseSettings database, int inventorySize, int rowsPerPage, String title,
                           String titlePaged, String titleReadonly, String titleReadonlyPaged,
                           int lockTimeoutSeconds, int heartbeatSeconds, int lockRetryCount,
                           int lockRetryIntervalTicks, int autosaveSeconds, List<String> disabledItemRules) {
        this.database = database;
        this.inventorySize = inventorySize;
        this.rowsPerPage = rowsPerPage;
        this.title = title;
        this.titlePaged = titlePaged;
        this.titleReadonly = titleReadonly;
        this.titleReadonlyPaged = titleReadonlyPaged;
        this.lockTimeoutSeconds = lockTimeoutSeconds;
        this.heartbeatSeconds = heartbeatSeconds;
        this.lockRetryCount = lockRetryCount;
        this.lockRetryIntervalTicks = lockRetryIntervalTicks;
        this.autosaveSeconds = autosaveSeconds;

        List<String> normalizedRules = new ArrayList<>();
        Set<String> exact = new HashSet<>();
        List<Pattern> patterns = new ArrayList<>();
        if (disabledItemRules != null) {
            for (String raw : disabledItemRules) {
                String norm = normalizeMaterialToken(raw);
                if (norm.isEmpty()) continue;
                normalizedRules.add(norm);
                if (norm.indexOf('*') >= 0) {
                    patterns.add(compileWildcardPattern(norm));
                } else {
                    exact.add(norm);
                }
            }
        }
        this.disabledItemRules = Collections.unmodifiableList(normalizedRules);
        this.exactDisabledMaterials = Collections.unmodifiableSet(exact);
        this.wildcardDisabledPatterns = Collections.unmodifiableList(patterns);
    }

    public static PluginSettings load(FileConfiguration config, Logger logger) {
        DatabaseSettings db = loadDatabase(config, logger);

        int size = config.getInt("inventory.size", 9);
        if (size < 1) {
            logger.warning("inventory.size は 1 以上である必要があります。9 を使用します。");
            size = 9;
        }
        int rows = config.getInt("inventory.rows-per-page", 5);
        if (rows < 1 || rows > 5) {
            logger.warning("inventory.rows-per-page は 1〜5 の範囲で指定してください。5 を使用します。");
            rows = 5;
        }

        int timeout = Math.max(10, config.getInt("lock.timeout-seconds", 60));
        int heartbeat = config.getInt("lock.heartbeat-seconds", 15);
        if (heartbeat < 1 || heartbeat >= timeout) {
            heartbeat = Math.max(1, timeout / 4);
            logger.warning("lock.heartbeat-seconds は timeout-seconds より短くしてください。" + heartbeat + " 秒を使用します。");
        }

        List<String> disabledItems = config.getStringList("inventory.disabled-items");
        if (disabledItems.isEmpty() && config.isList("disabled-items")) {
            disabledItems = config.getStringList("disabled-items");
        }

        String title = config.getString("inventory.title", "&8%player% のOIインベントリ");
        String titlePaged = config.getString("inventory.title-paged", "&8%player% のOIインベントリ (%page%/%pages%)");
        String titleReadonly = config.getString("inventory.title-readonly", "&8%player% のOIインベントリ (閲覧専用)");
        if (titleReadonly == null || titleReadonly.isEmpty()) {
            titleReadonly = title;
        }
        String titleReadonlyPaged = config.getString("inventory.title-readonly-paged", "&8%player% のOIインベントリ (%page%/%pages%・閲覧専用)");
        if (titleReadonlyPaged == null || titleReadonlyPaged.isEmpty()) {
            titleReadonlyPaged = titlePaged;
        }

        return new PluginSettings(
                db,
                size,
                rows,
                title,
                titlePaged,
                titleReadonly,
                titleReadonlyPaged,
                timeout,
                heartbeat,
                Math.max(0, config.getInt("lock.retry-count", 3)),
                Math.max(1, config.getInt("lock.retry-interval-ticks", 20)),
                Math.max(0, config.getInt("autosave-seconds", 60)),
                disabledItems
        );
    }

    private static DatabaseSettings loadDatabase(FileConfiguration config, Logger logger) {
        String prefix = config.getString("database.table-prefix", "oi_");
        if (prefix == null || !TABLE_PREFIX_PATTERN.matcher(prefix).matches()) {
            logger.warning("database.table-prefix に使用できない文字が含まれています。'oi_' を使用します。");
            prefix = "oi_";
        }

        Map<String, String> properties = new LinkedHashMap<>();
        ConfigurationSection propSection = config.getConfigurationSection("database.properties");
        if (propSection != null) {
            for (String key : propSection.getKeys(false)) {
                properties.put(key, String.valueOf(propSection.get(key)));
            }
        }

        return new DatabaseSettings(
                config.getString("database.host", "localhost"),
                config.getInt("database.port", 3306),
                config.getString("database.database", "minecraft"),
                config.getString("database.username", "root"),
                config.getString("database.password", ""),
                prefix,
                config.getString("database.jdbc-url", ""),
                properties,
                Math.max(1, config.getInt("database.pool.maximum-pool-size", 6)),
                Math.max(0, config.getInt("database.pool.minimum-idle", 2)),
                Math.max(1000L, config.getLong("database.pool.connection-timeout-ms", 10000L)),
                Math.max(30000L, config.getLong("database.pool.max-lifetime-ms", 1800000L))
        );
    }

    public DatabaseSettings database() {
        return database;
    }

    public int inventorySize() {
        return inventorySize;
    }

    public int rowsPerPage() {
        return rowsPerPage;
    }

    public String title() {
        return title;
    }

    public String titlePaged() {
        return titlePaged;
    }

    public String titleReadonly() {
        return titleReadonly;
    }

    public String titleReadonlyPaged() {
        return titleReadonlyPaged;
    }

    public int lockTimeoutSeconds() {
        return lockTimeoutSeconds;
    }

    public int heartbeatSeconds() {
        return heartbeatSeconds;
    }

    public int lockRetryCount() {
        return lockRetryCount;
    }

    public int lockRetryIntervalTicks() {
        return lockRetryIntervalTicks;
    }

    public int autosaveSeconds() {
        return autosaveSeconds;
    }

    public List<String> disabledItemRules() {
        return disabledItemRules;
    }

    /**
     * 指定されたマテリアルがこのサーバーの禁止リストに含まれるか判定する
     */
    public boolean isDisabledMaterial(Material material) {
        if (material == null || disabledItemRules.isEmpty()) return false;
        return isDisabledMaterialName(material.name());
    }

    /**
     * 指定されたマテリアル名 (例: "SHULKER_BOX", "minecraft:bedrock", "WOOD:1") が禁止リストに含まれるか判定する
     */
    public boolean isDisabledMaterialName(String rawMaterialName) {
        if (rawMaterialName == null || disabledItemRules.isEmpty()) return false;
        String norm = normalizeMaterialToken(rawMaterialName);
        if (norm.isEmpty()) return false;
        if (matchesDisabledRule(norm)) return true;

        // データ値付きの入力 ("WOOD:1" 等) の場合、ベース名 ("WOOD") でも判定する
        int colon = norm.indexOf(':');
        if (colon > 0) {
            String base = norm.substring(0, colon);
            if (matchesDisabledRule(base)) return true;
        }
        return false;
    }

    /**
     * 指定されたアイテム (およびコンテナ内部のアイテム) がこのサーバーで投入禁止されているか判定する
     */
    public boolean isDisabledItem(ItemStack item) {
        if (disabledItemRules.isEmpty() || ItemCodec.isEmpty(item)) {
            return false;
        }
        if (isDisabledItemRecursive(item, 0)) {
            return true;
        }
        // 生 NBT レベルでもコンテナ内部アイテム ID を検査 (1.20.5+ container / bundle_contents 等)
        for (String id : ItemCodec.extractAllItemIds(item)) {
            if (isDisabledMaterialName(id)) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private boolean isDisabledItemRecursive(ItemStack item, int depth) {
        if (depth > 8 || ItemCodec.isEmpty(item)) return false;
        Material type = item.getType();
        if (isDisabledMaterial(type)) {
            return true;
        }
        try {
            short durability = item.getDurability();
            if (durability > 0 && type.getMaxDurability() == 0) {
                if (isDisabledMaterialName(type.name() + ":" + durability)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }

        if (!item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return false;

        // 1. BlockStateMeta + InventoryHolder (シュルカーボックス、チェスト、樽、ホッパー等)
        if (meta instanceof BlockStateMeta) {
            try {
                BlockStateMeta bsm = (BlockStateMeta) meta;
                if (bsm.hasBlockState()) {
                    BlockState state = bsm.getBlockState();
                    if (state instanceof InventoryHolder) {
                        Inventory inv = ((InventoryHolder) state).getInventory();
                        for (ItemStack child : inv.getContents()) {
                            if (isDisabledItemRecursive(child, depth + 1)) {
                                return true;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. BundleMeta (getItems) / CrossbowMeta (getChargedProjectiles)
        if (containsDisabledInListReflective(meta, "getItems", depth + 1)
                || containsDisabledInListReflective(meta, "getChargedProjectiles", depth + 1)) {
            return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private boolean containsDisabledInListReflective(ItemMeta meta, String getterName, int nextDepth) {
        try {
            Method getter = meta.getClass().getMethod(getterName);
            Object raw = getter.invoke(meta);
            if (raw instanceof List) {
                for (ItemStack child : (List<ItemStack>) raw) {
                    if (isDisabledItemRecursive(child, nextDepth)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean matchesDisabledRule(String normalizedName) {
        if (exactDisabledMaterials.contains(normalizedName)) {
            return true;
        }
        for (Pattern pattern : wildcardDisabledPatterns) {
            if (pattern.matcher(normalizedName).matches()) {
                return true;
            }
        }
        return false;
    }

    public static String normalizeMaterialToken(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toUpperCase(Locale.ROOT);
        if (s.startsWith("MINECRAFT:")) {
            s = s.substring("MINECRAFT:".length());
        }
        s = s.replace(' ', '_').replace('-', '_');
        if (s.endsWith(":0")) {
            s = s.substring(0, s.length() - 2);
        }
        return s;
    }

    private static Pattern compileWildcardPattern(String wildcardRule) {
        StringBuilder regex = new StringBuilder("^");
        int start = 0;
        for (int i = 0; i < wildcardRule.length(); i++) {
            if (wildcardRule.charAt(i) == '*') {
                if (i > start) {
                    regex.append(Pattern.quote(wildcardRule.substring(start, i)));
                }
                regex.append(".*");
                start = i + 1;
            }
        }
        if (start < wildcardRule.length()) {
            regex.append(Pattern.quote(wildcardRule.substring(start)));
        }
        regex.append("$");
        return Pattern.compile(regex.toString());
    }
}
