package com.necnion8.otherinventory.inventory;

import com.necnion8.otherinventory.database.StoredItem;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.FireworkEffect;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.UnsafeValues;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.BlockState;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BannerMeta;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.FireworkEffectMeta;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.Repairable;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.material.MaterialData;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * バージョンに依存しない「予備データ」形式 (YAML テキスト)。
 * <p>
 * Minecraft 本体のデータ変換 (DataFixer) は「古い → 新しい」方向にしか変換できないため、
 * バージョンを跨ぐアイテム受け渡しのために以下の汎用データ構造を保存する。
 * <ul>
 *   <li>マテリアル (1.13+ 名 / 1.12 名 + データ値)、個数、耐久値、金床修理コスト</li>
 *   <li>表示名、説明文、エンチャント、エンチャントの本、不可壊、ItemFlag、カスタムモデルデータ</li>
 *   <li>各種 ItemMeta (ポーション、花火、花火の星、旗、本、革防具、頭)</li>
 *   <li><b>汎用コンテナ再帰保存</b>: {@link BlockStateMeta} + {@link InventoryHolder}
 *       (シュルカーボックス、チェスト、樽、ホッパー、ディスペンサー等)、バンドル、クロスボウの内部アイテムを、
 *       それぞれ完全な {@link StoredItem} (ネイティブ NBT + 予備データ) として再帰的に保存・復元する</li>
 *   <li><b>汎用カスタム NBT 保存</b> ({@link NbtCodec}): 1.12.2〜1.20.4 の {@code tag} 内の非標準タグ
 *       ({@code PublicBukkitValues} やプラグイン独自 NBT 等) と 1.20.5+ の {@code minecraft:custom_data} を
 *       バイナリ NBT として相互変換する</li>
 * </ul>
 */
public final class NeutralItemFormat {

    public static final int FORMAT_VERSION = 3;
    /** 1.13 (フラット化) のデータバージョン */
    private static final int FLATTENING_DATA_VERSION = 1519;
    /** コンテナの最大ネスト深さ */
    private static final int MAX_DEPTH = 4;

    private static final Map<Material, String[]> LEGACY_CACHE = new EnumMap<>(Material.class);

    private static volatile boolean legacyMapping = true;
    private static volatile boolean legacyMappingBroken;

    private NeutralItemFormat() {
    }

    public static boolean isCurrentFormat(String fallbackText) {
        return fallbackText != null && fallbackText.contains("format: " + FORMAT_VERSION);
    }

    public static void setLegacyMapping(boolean enabled) {
        legacyMapping = enabled;
    }

    private static boolean isLegacyServer() {
        return ItemCodec.currentDataVersion() < FLATTENING_DATA_VERSION;
    }

    // ------------------------------------------------------------------
    //  保存
    // ------------------------------------------------------------------

    public static String encode(ItemStack item, byte[] rawNbtBytes, Logger logger) {
        YamlConfiguration yaml = new YamlConfiguration();
        encodeInto(yaml, item, rawNbtBytes, logger, 0);
        return yaml.saveToString();
    }

    @SuppressWarnings("deprecation")
    private static void encodeInto(ConfigurationSection section, ItemStack item, byte[] rawNbtBytes, Logger logger, int depth) {
        section.set("format", FORMAT_VERSION);
        section.set("data-version", ItemCodec.currentDataVersion());

        Material type = item.getType();
        short durability = safeGetDurability(item);
        boolean damageable = type.getMaxDurability() > 0;

        if (isLegacyServer()) {
            section.set("legacy", type.name());
            section.set("legacy-data", damageable ? 0 : durability);
        } else {
            section.set("modern", type.name());
            String[] legacy = toLegacy(type);
            if (legacy != null) {
                section.set("legacy", legacy[0]);
                section.set("legacy-data", Integer.parseInt(legacy[1]));
            }
        }
        section.set("amount", item.getAmount());
        if (damageable && durability > 0) {
            section.set("damage", (int) durability);
        }

        // カスタム NBT (PublicBukkitValues・独自 NBT 等) を抽出して保持
        String customNbt = NbtCodec.extractCustomNbt(rawNbtBytes);
        if (customNbt != null) {
            section.set("custom-nbt", customNbt);
        }

        String serverId = NbtCodec.extractServerId(rawNbtBytes);
        if (serverId != null && !serverId.isEmpty()) {
            section.set("server-id", serverId);
        }
        String originServerId = NbtCodec.extractOriginServerId(rawNbtBytes);
        if (originServerId != null && !originServerId.isEmpty() && !originServerId.equals(serverId)) {
            section.set("origin-server-id", originServerId);
        }

        // AttributeModifiers (1.12〜1.21.2+ スキーマ共通) を正規化して保持
        List<NbtCodec.AttributeEntry> attributes = NbtCodec.extractAttributes(rawNbtBytes);
        if (!attributes.isEmpty()) {
            writeAttributes(section.createSection("attributes"), attributes);
        }

        ItemMeta meta = item.hasItemMeta() ? item.getItemMeta() : null;
        if (meta != null) {
            if (meta.hasDisplayName()) {
                section.set("name", meta.getDisplayName());
            }
            if (meta.hasLore()) {
                section.set("lore", meta.getLore());
            }
            writeEnchants(section, "enchants", meta.getEnchants());
            if (meta instanceof EnchantmentStorageMeta) {
                writeEnchants(section, "stored-enchants", ((EnchantmentStorageMeta) meta).getStoredEnchants());
            }
            try {
                if (meta.isUnbreakable()) section.set("unbreakable", true);
            } catch (Throwable ignored) {
            }
            List<String> flags = new ArrayList<>();
            for (ItemFlag flag : meta.getItemFlags()) {
                flags.add(flag.name());
            }
            if (!flags.isEmpty()) section.set("flags", flags);

            if (meta instanceof Repairable && ((Repairable) meta).hasRepairCost()) {
                section.set("repair-cost", ((Repairable) meta).getRepairCost());
            }
            if (meta instanceof LeatherArmorMeta) {
                section.set("color", ((LeatherArmorMeta) meta).getColor().asRGB());
            }
            if (meta instanceof BookMeta) {
                BookMeta book = (BookMeta) meta;
                if (book.hasTitle()) section.set("book.title", book.getTitle());
                if (book.hasAuthor()) section.set("book.author", book.getAuthor());
                if (book.hasPages()) section.set("book.pages", book.getPages());
                try {
                    if (book.hasGeneration() && book.getGeneration() != null) {
                        section.set("book.generation", book.getGeneration().name());
                    }
                } catch (Throwable ignored) {
                }
            }
            if (meta instanceof SkullMeta) {
                try {
                    String owner = ((SkullMeta) meta).getOwner();
                    if (owner != null) section.set("skull-owner", owner);
                } catch (Throwable ignored) {
                }
            }
            if (meta instanceof PotionMeta) {
                writePotionMeta(section.createSection("potion"), (PotionMeta) meta);
            }
            if (meta instanceof FireworkMeta) {
                writeFireworkMeta(section.createSection("firework"), (FireworkMeta) meta);
            }
            if (meta instanceof FireworkEffectMeta && ((FireworkEffectMeta) meta).hasEffect()) {
                writeFireworkEffect(section.createSection("firework-star"), ((FireworkEffectMeta) meta).getEffect());
            }
            if (meta instanceof BannerMeta) {
                writeBannerMeta(section.createSection("banner"), (BannerMeta) meta);
            }

            Integer customModelData = getCustomModelData(meta);
            if (customModelData != null) section.set("custom-model-data", customModelData);

            // コンテナ・バンドル・クロスボウ等の内部アイテムを再帰保存
            if (depth < MAX_DEPTH) {
                writeNestedItems(section, meta, logger, depth + 1);
            }
        }
    }

    private static void writeEnchants(ConfigurationSection parent, String key, Map<Enchantment, Integer> enchants) {
        if (enchants == null || enchants.isEmpty()) return;
        ConfigurationSection section = parent.createSection(key);
        for (Map.Entry<Enchantment, Integer> entry : enchants.entrySet()) {
            String id = enchantmentId(entry.getKey());
            if (id != null) {
                section.set(id, entry.getValue());
            }
        }
    }

    // ------------------------------------------------------------------
    //  コンテナ / ネストされたアイテムの再帰保存・復元
    // ------------------------------------------------------------------

    private static void writeNestedItems(ConfigurationSection section, ItemMeta meta, Logger logger, int nextDepth) {
        // 1. BlockStateMeta + InventoryHolder (シュルカーボックス、チェスト、樽、ホッパー、ディスペンサー等すべて)
        if (meta instanceof BlockStateMeta) {
            try {
                BlockStateMeta bsm = (BlockStateMeta) meta;
                if (bsm.hasBlockState()) {
                    BlockState state = bsm.getBlockState();
                    if (state instanceof InventoryHolder) {
                        Inventory inv = ((InventoryHolder) state).getInventory();
                        ConfigurationSection containerSec = null;
                        for (int slot = 0; slot < inv.getSize(); slot++) {
                            ItemStack child = inv.getItem(slot);
                            if (ItemCodec.isEmpty(child)) continue;
                            if (containerSec == null) {
                                containerSec = section.createSection("container");
                            }
                            writeStoredChild(containerSec.createSection(String.valueOf(slot)), child, logger, nextDepth);
                        }
                    }
                }
            } catch (Throwable t) {
                logger.log(Level.WARNING,
                        "BlockStateMeta (InventoryHolder) 内部アイテムの中間フォーマット (fallback YAML) への再帰シリアライズに失敗しました", t);
            }
        }

        // 2. BundleMeta (1.17+): getItems()
        writeItemListReflective(section, meta, "getItems", "bundle", logger, nextDepth);

        // 3. CrossbowMeta (1.14+): getChargedProjectiles()
        writeItemListReflective(section, meta, "getChargedProjectiles", "projectiles", logger, nextDepth);
    }

    @SuppressWarnings("unchecked")
    private static void writeItemListReflective(ConfigurationSection section, ItemMeta meta,
                                                String getterName, String sectionKey, Logger logger, int nextDepth) {
        try {
            Method getter = meta.getClass().getMethod(getterName);
            Object raw = getter.invoke(meta);
            if (!(raw instanceof List)) return;
            List<ItemStack> items = (List<ItemStack>) raw;
            if (items.isEmpty()) return;
            ConfigurationSection listSec = null;
            int idx = 0;
            for (ItemStack child : items) {
                if (ItemCodec.isEmpty(child)) continue;
                if (listSec == null) {
                    listSec = section.createSection(sectionKey);
                }
                writeStoredChild(listSec.createSection(String.valueOf(idx++)), child, logger, nextDepth);
            }
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            logger.log(Level.WARNING,
                    sectionKey + " (" + getterName + ") 内部アイテムの中間フォーマット (fallback YAML) への再帰シリアライズに失敗しました", t);
        }
    }

    private static void writeStoredChild(ConfigurationSection target, ItemStack child, Logger logger, int depth) {
        byte[] raw = ItemCodec.serializeRaw(child);
        target.set("data-version", ItemCodec.currentDataVersion());
        if (raw != null) {
            target.set("data", Base64.getEncoder().encodeToString(raw));
        }
        ConfigurationSection fb = target.createSection("fallback");
        encodeInto(fb, child, raw, logger, depth);
    }

    /**
     * 予備データ内にコンテナ内部アイテム情報が含まれている場合、それらを {@link ItemCodec#decode} で復元して適用する。
     * アップグレード時 (1.12.2 → 1.21 等) とダウングレード時の双方で使用する。
     */
    public static void applyNestedItemsFromText(ItemStack item, String fallbackText, Logger logger) {
        if (item == null || fallbackText == null || fallbackText.isEmpty()) return;
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(fallbackText);
            if (!yaml.isConfigurationSection("container")
                    && !yaml.isConfigurationSection("bundle")
                    && !yaml.isConfigurationSection("projectiles")) {
                return;
            }
            ItemMeta meta = item.getItemMeta();
            if (meta != null && applyNestedItems(meta, yaml, logger)) {
                item.setItemMeta(meta);
            }
        } catch (Throwable t) {
            logger.log(Level.WARNING,
                    "中間フォーマット (fallback YAML) からのコンテナ内部アイテム再帰デシリアライズに失敗しました (targetType=" + item.getType() + ")", t);
        }
    }

    private static boolean applyNestedItems(ItemMeta meta, ConfigurationSection section, Logger logger) {
        boolean modified = false;

        ConfigurationSection containerSec = section.getConfigurationSection("container");
        if (containerSec != null && meta instanceof BlockStateMeta) {
            try {
                BlockStateMeta bsm = (BlockStateMeta) meta;
                BlockState state = bsm.getBlockState();
                if (state instanceof InventoryHolder) {
                    Inventory inv = ((InventoryHolder) state).getInventory();
                    // 復元に失敗したスロットは既存の内容 (アップグレード時は DataFixer で変換済みのアイテム) を残す。
                    // 先に全消去すると、1 つでも復元に失敗した内部アイテムが消失するため、
                    // 予備データに含まれないスロットのみを空にする。
                    Set<Integer> listedSlots = new HashSet<>();
                    for (String key : containerSec.getKeys(false)) {
                        try {
                            listedSlots.add(Integer.parseInt(key));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    for (int slot = 0; slot < inv.getSize(); slot++) {
                        if (!listedSlots.contains(slot)) {
                            inv.setItem(slot, null);
                        }
                    }
                    for (String key : containerSec.getKeys(false)) {
                        int slot;
                        try {
                            slot = Integer.parseInt(key);
                        } catch (NumberFormatException e) {
                            continue;
                        }
                        if (slot < 0 || slot >= inv.getSize()) continue;
                        ConfigurationSection childSec = containerSec.getConfigurationSection(key);
                        ItemStack child = decodeStoredChild(childSec, logger);
                        if (child != null) {
                            inv.setItem(slot, child);
                        }
                    }
                    bsm.setBlockState(state);
                    modified = true;
                }
            } catch (Throwable t) {
                logger.log(Level.WARNING, "BlockStateMeta (InventoryHolder) への内部アイテム再帰デシリアライズ適用に失敗しました", t);
            }
        }

        if (applyItemListReflective(meta, section.getConfigurationSection("bundle"), "setItems", logger)) {
            modified = true;
        }
        if (applyItemListReflective(meta, section.getConfigurationSection("projectiles"), "setChargedProjectiles", logger)) {
            modified = true;
        }
        return modified;
    }

    private static boolean applyItemListReflective(ItemMeta meta, ConfigurationSection listSec,
                                                   String setterName, Logger logger) {
        if (listSec == null) return false;
        try {
            Method setter = meta.getClass().getMethod(setterName, List.class);
            // 復元に失敗した要素は、同じ位置の既存要素 (アップグレード時は DataFixer で変換済み) を残す
            List<ItemStack> existing = getItemListReflective(meta, setterName.replaceFirst("^set", "get"));
            List<ItemStack> items = new ArrayList<>();
            int index = 0;
            for (String key : listSec.getKeys(false)) {
                ItemStack child = decodeStoredChild(listSec.getConfigurationSection(key), logger);
                if (child == null && index < existing.size() && !ItemCodec.isEmpty(existing.get(index))) {
                    child = existing.get(index);
                }
                if (child != null) {
                    items.add(child);
                }
                index++;
            }
            setter.invoke(meta, items);
            return true;
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            logger.log(Level.WARNING, "ItemMeta#" + setterName + " への内部アイテム再帰デシリアライズ適用に失敗しました", t);
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static List<ItemStack> getItemListReflective(ItemMeta meta, String getterName) {
        try {
            Object raw = meta.getClass().getMethod(getterName).invoke(meta);
            if (raw instanceof List) {
                return (List<ItemStack>) raw;
            }
        } catch (Throwable ignored) {
        }
        return java.util.Collections.emptyList();
    }

    private static ItemStack decodeStoredChild(ConfigurationSection childSec, Logger logger) {
        if (childSec == null) return null;
        int dv = childSec.getInt("data-version", ItemCodec.currentDataVersion());
        String base64 = childSec.getString("data");
        ConfigurationSection fbSec = childSec.getConfigurationSection("fallback");
        byte[] rawSource = null;
        if (base64 != null) {
            try {
                rawSource = Base64.getDecoder().decode(base64);
            } catch (IllegalArgumentException ignored) {
            }
        }

        // 1. 子アイテムのネイティブ NBT がこのサーバーで読めるバージョンなら DataFixer 経由で復元
        if (rawSource != null && dv <= ItemCodec.currentDataVersion()) {
            try {
                List<NbtCodec.AttributeEntry> sourceAttrs = dv < ItemCodec.currentDataVersion()
                        ? extractAttributesWithFallback(fbSec, rawSource)
                        : java.util.Collections.<NbtCodec.AttributeEntry>emptyList();
                byte[] normalized = dv < ItemCodec.currentDataVersion()
                        ? NbtCodec.normalizeBeforeUpgrade(rawSource, dv)
                        : rawSource;
                ItemStack decoded = ItemCodec.deserializeRaw(normalized);
                if (!ItemCodec.isEmpty(decoded)) {
                    if (dv < ItemCodec.currentDataVersion()) {
                        if (fbSec != null) {
                            ItemMeta meta = decoded.getItemMeta();
                            if (meta != null && applyNestedItems(meta, fbSec, logger)) {
                                decoded.setItemMeta(meta);
                            }
                        }
                        if (!sourceAttrs.isEmpty()) {
                            decoded = applyAttributesToItem(decoded, sourceAttrs, logger);
                        }
                    }
                    return decoded;
                }
            } catch (Throwable t) {
                logger.log(Level.WARNING,
                        "コンテナ内スロットのネイティブ NBT デシリアライズ (DataFixer アップグレード: srcDataVersion=" + dv
                                + " -> localDataVersion=" + ItemCodec.currentDataVersion()
                                + ") に失敗したため、中間フォーマット (fallback YAML) による再構築へフォールバックします", t);
            }
        }

        // 2. ダウングレード時、またはネイティブ復元に失敗した場合は中間フォーマットから復元
        if (fbSec != null) {
            return decodeFromSection(fbSec, rawSource, logger);
        }
        return null;
    }

    // ------------------------------------------------------------------
    //  読み込み
    // ------------------------------------------------------------------

    /**
     * @return 復元したアイテム。このサーバーに存在しないマテリアル等で復元できない場合は null
     */
    public static ItemStack decode(String text, Logger logger) {
        return decode(text, null, logger);
    }

    public static ItemStack decode(String text, byte[] rawSourceBytes, Logger logger) {
        if (text == null || text.isEmpty()) return null;
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(text);
            return decodeFromSection(yaml, rawSourceBytes, logger);
        } catch (Throwable t) {
            logger.log(Level.WARNING,
                    "中間フォーマット (fallback YAML) からの ItemStack デシリアライズに失敗しました (localDataVersion="
                            + ItemCodec.currentDataVersion() + ")", t);
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static ItemStack decodeFromSection(ConfigurationSection yaml, byte[] rawSourceBytes, Logger logger) {
        int amount = Math.max(1, yaml.getInt("amount", 1));
        int damage = yaml.getInt("damage", 0);
        String modern = yaml.getString("modern");
        String legacy = yaml.getString("legacy");
        int legacyData = yaml.getInt("legacy-data", 0);

        ItemStack item;
        if (isLegacyServer()) {
            Material m = legacy != null ? Material.getMaterial(legacy) : null;
            if (m == null && modern != null) {
                // 1.12 と 1.13+ で同名のマテリアル (TORCH, DIAMOND_SWORD, PURPLE_SHULKER_BOX 等)
                m = Material.getMaterial(modern);
                legacyData = 0;
            }
            if (m == null || m == Material.AIR) return null;
            short data = (short) (m.getMaxDurability() > 0 ? damage : legacyData);
            item = new ItemStack(m, amount, data);
        } else {
            Material m = modern != null ? Material.matchMaterial(modern) : null;
            if (m == null && legacy != null) {
                m = fromLegacy(legacy, legacyData);
                if (m == null) {
                    m = Material.matchMaterial(legacy);
                }
            }
            if (m == null || ItemCodec.isEmpty(new ItemStack(m))) return null;
            item = new ItemStack(m, amount);
            if (damage > 0 && m.getMaxDurability() > 0) {
                safeSetDurability(item, (short) damage);
            }
        }

        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            if (yaml.isString("name")) meta.setDisplayName(yaml.getString("name"));
            if (yaml.isList("lore")) meta.setLore(yaml.getStringList("lore"));

            ConfigurationSection enchants = yaml.getConfigurationSection("enchants");
            if (enchants != null) {
                for (String id : enchants.getKeys(false)) {
                    Enchantment enchantment = findEnchantment(id);
                    if (enchantment != null) meta.addEnchant(enchantment, enchants.getInt(id), true);
                }
            }
            ConfigurationSection stored = yaml.getConfigurationSection("stored-enchants");
            if (stored != null && meta instanceof EnchantmentStorageMeta) {
                for (String id : stored.getKeys(false)) {
                    Enchantment enchantment = findEnchantment(id);
                    if (enchantment != null) {
                        ((EnchantmentStorageMeta) meta).addStoredEnchant(enchantment, stored.getInt(id), true);
                    }
                }
            }
            if (yaml.getBoolean("unbreakable", false)) {
                try {
                    meta.setUnbreakable(true);
                } catch (Throwable ignored) {
                }
            }
            for (String flagName : yaml.getStringList("flags")) {
                try {
                    meta.addItemFlags(ItemFlag.valueOf(flagName));
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (yaml.isInt("repair-cost") && meta instanceof Repairable) {
                ((Repairable) meta).setRepairCost(yaml.getInt("repair-cost"));
            }
            if (yaml.isInt("color") && meta instanceof LeatherArmorMeta) {
                ((LeatherArmorMeta) meta).setColor(Color.fromRGB(yaml.getInt("color") & 0xFFFFFF));
            }
            if (meta instanceof BookMeta) {
                BookMeta book = (BookMeta) meta;
                if (yaml.isString("book.title")) book.setTitle(yaml.getString("book.title"));
                if (yaml.isString("book.author")) book.setAuthor(yaml.getString("book.author"));
                if (yaml.isList("book.pages")) book.setPages(yaml.getStringList("book.pages"));
                if (yaml.isString("book.generation")) {
                    try {
                        book.setGeneration(BookMeta.Generation.valueOf(yaml.getString("book.generation")));
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (yaml.isString("skull-owner") && meta instanceof SkullMeta) {
                try {
                    ((SkullMeta) meta).setOwner(yaml.getString("skull-owner"));
                } catch (Throwable ignored) {
                }
            }
            if (yaml.isConfigurationSection("potion") && meta instanceof PotionMeta) {
                readPotionMeta(yaml.getConfigurationSection("potion"), (PotionMeta) meta);
            }
            if (yaml.isConfigurationSection("firework") && meta instanceof FireworkMeta) {
                readFireworkMeta(yaml.getConfigurationSection("firework"), (FireworkMeta) meta);
            }
            if (yaml.isConfigurationSection("firework-star") && meta instanceof FireworkEffectMeta) {
                FireworkEffect effect = readFireworkEffect(yaml.getConfigurationSection("firework-star"));
                if (effect != null) ((FireworkEffectMeta) meta).setEffect(effect);
            }
            if (yaml.isConfigurationSection("banner") && meta instanceof BannerMeta) {
                readBannerMeta(yaml.getConfigurationSection("banner"), (BannerMeta) meta);
            }
            if (yaml.isInt("custom-model-data")) {
                setCustomModelData(meta, yaml.getInt("custom-model-data"));
            }

            // コンテナ・バンドル・クロスボウ等の内部アイテムを復元
            applyNestedItems(meta, yaml, logger);

            item.setItemMeta(meta);
        }

        // AttributeModifiers (YAML の attributes セクション、または旧バージョンデータの場合は元 NBT バイト列から抽出)
        List<NbtCodec.AttributeEntry> attributes = extractAttributesWithFallback(yaml, rawSourceBytes);
        if (!attributes.isEmpty()) {
            item = applyAttributesToItem(item, attributes, logger);
        }

        // カスタム NBT (PublicBukkitValues・独自 NBT 等) および投入サーバー ID をバイナリ NBT へ注入
        String customNbt = yaml.getString("custom-nbt");
        if ((customNbt == null || customNbt.isEmpty()) && rawSourceBytes != null) {
            customNbt = NbtCodec.extractCustomNbt(rawSourceBytes);
        }
        String serverId = yaml.getString("server-id");
        if ((serverId == null || serverId.isEmpty()) && rawSourceBytes != null) {
            serverId = NbtCodec.extractServerId(rawSourceBytes);
        }
        String originServerId = yaml.getString("origin-server-id");
        if ((originServerId == null || originServerId.isEmpty()) && rawSourceBytes != null) {
            originServerId = NbtCodec.extractOriginServerId(rawSourceBytes);
        }
        if ((customNbt != null && !customNbt.isEmpty()) || (serverId != null && !serverId.isEmpty())) {
            try {
                byte[] raw = ItemCodec.serializeRaw(item);
                if (raw != null) {
                    if (customNbt != null && !customNbt.isEmpty()) {
                        raw = NbtCodec.injectCustomNbt(raw, customNbt, ItemCodec.currentDataVersion());
                    }
                    if (serverId != null && !serverId.isEmpty()) {
                        raw = NbtCodec.injectServerId(raw, serverId, originServerId, false, ItemCodec.currentDataVersion());
                    }
                    ItemStack withNbt = ItemCodec.deserializeRaw(raw);
                    if (!ItemCodec.isEmpty(withNbt)) {
                        item = withNbt;
                    }
                }
            } catch (Throwable t) {
                logger.log(Level.WARNING,
                        "カスタム NBT ペイロード (tag / minecraft:custom_data) のターゲットスキーマ (localDataVersion="
                                + ItemCodec.currentDataVersion() + ") へのバイナリマージおよび再デシリアライズに失敗しました", t);
            }
        }
        return item;
    }

    public static List<NbtCodec.AttributeEntry> extractAttributesWithFallback(ConfigurationSection yaml, byte[] rawSourceBytes) {
        List<NbtCodec.AttributeEntry> list = yaml != null
                ? readAttributes(yaml.getConfigurationSection("attributes"))
                : java.util.Collections.<NbtCodec.AttributeEntry>emptyList();
        if (list.isEmpty() && rawSourceBytes != null) {
            list = NbtCodec.extractAttributes(rawSourceBytes);
        }
        return list;
    }

    /**
     * 抽出した AttributeEntry リストを対象サーバーのアイテムへ適用する。
     * <ul>
     *   <li>1.13.2+ (ItemMeta#addAttributeModifier 実装環境): Bukkit/Paper ネイティブ API で適用し、
     *       サーバー自身の CraftMetaItem に NMS コンポーネント/NBT を生成させる。</li>
     *   <li>1.12.2 (または Bukkit API で未適用の属性): {@link NbtCodec#injectAttributes} でバイナリ NBT に直接注入する。</li>
     * </ul>
     */
    public static ItemStack applyAttributesToItem(ItemStack item, List<NbtCodec.AttributeEntry> attributes, Logger logger) {
        if (item == null || attributes == null || attributes.isEmpty()) return item;

        List<NbtCodec.AttributeEntry> remaining = applyAttributesViaBukkitApi(item, attributes);
        if (remaining.isEmpty()) {
            return item;
        }

        try {
            byte[] raw = ItemCodec.serializeRaw(item);
            if (raw != null) {
                raw = NbtCodec.injectAttributes(raw, remaining, ItemCodec.currentDataVersion());
                ItemStack withAttrs = ItemCodec.deserializeRaw(raw);
                if (!ItemCodec.isEmpty(withAttrs)) {
                    return withAttrs;
                }
            }
        } catch (Throwable t) {
            logger.log(Level.WARNING,
                    "AttributeModifiers NBT ペイロードのターゲットスキーマ (localDataVersion="
                            + ItemCodec.currentDataVersion() + ") へのバイナリ注入および再デシリアライズに失敗しました", t);
        }
        return item;
    }

    private static List<NbtCodec.AttributeEntry> applyAttributesViaBukkitApi(
            ItemStack item, List<NbtCodec.AttributeEntry> attributes) {
        if (isLegacyServer()) {
            return attributes;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return attributes;

        try {
            Class<?> attrClass = Class.forName("org.bukkit.attribute.Attribute");
            Method addMethod = ItemMeta.class.getMethod("addAttributeModifier", attrClass, AttributeModifier.class);

            List<NbtCodec.AttributeEntry> unapplied = new ArrayList<>();
            boolean anyApplied = false;
            int idx = 0;
            for (NbtCodec.AttributeEntry entry : attributes) {
                idx++;
                Object bukkitAttr = resolveBukkitAttribute(attrClass, entry.attribute());
                if (bukkitAttr == null) {
                    continue; // このサーバーバージョンに存在しない属性
                }
                AttributeModifier mod = createBukkitModifier(entry, idx);
                if (mod == null) {
                    unapplied.add(entry);
                    continue;
                }
                try {
                    addMethod.invoke(meta, bukkitAttr, mod);
                    anyApplied = true;
                } catch (Throwable t) {
                    unapplied.add(entry);
                }
            }
            if (anyApplied) {
                item.setItemMeta(meta);
            }
            return unapplied;
        } catch (NoSuchMethodException e) {
            return attributes;
        } catch (Throwable t) {
            return attributes;
        }
    }

    private static Object resolveBukkitAttribute(Class<?> attrClass, String canonicalKey) {
        if (canonicalKey == null) return null;
        // 1. org.bukkit.Registry.ATTRIBUTE (1.14〜1.21.5+)
        try {
            Class<?> regClass = Class.forName("org.bukkit.Registry");
            Object attrReg = regClass.getField("ATTRIBUTE").get(null);
            Method getMethod = regClass.getMethod("get", NamespacedKey.class);
            for (String candidate : new String[]{
                    canonicalKey,
                    "generic." + canonicalKey,
                    "player." + canonicalKey,
                    "horse." + canonicalKey,
                    "zombie." + canonicalKey
            }) {
                @SuppressWarnings("deprecation")
                NamespacedKey key = NamespacedKey.minecraft(candidate.toLowerCase(Locale.ROOT));
                Object found = getMethod.invoke(attrReg, key);
                if (found != null) return found;
            }
        } catch (Throwable ignored) {
        }

        // 2. Attribute フィールド / valueOf (1.13.2〜1.21.5+)
        String upper = canonicalKey.toUpperCase(Locale.ROOT);
        for (String fieldName : new String[]{
                upper,
                "GENERIC_" + upper,
                "PLAYER_" + upper,
                "HORSE_" + upper,
                "ZOMBIE_" + upper
        }) {
            try {
                return attrClass.getField(fieldName).get(null);
            } catch (Throwable ignored) {
            }
            try {
                return attrClass.getMethod("valueOf", String.class).invoke(null, fieldName);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static AttributeModifier createBukkitModifier(NbtCodec.AttributeEntry entry, int idx) {
        AttributeModifier.Operation op;
        switch (entry.operation()) {
            case 1:
                op = AttributeModifier.Operation.ADD_SCALAR;
                break;
            case 2:
                op = AttributeModifier.Operation.MULTIPLY_SCALAR_1;
                break;
            default:
                op = AttributeModifier.Operation.ADD_NUMBER;
                break;
        }

        // 1. 1.21+ NamespacedKey + EquipmentSlotGroup コンストラクタ
        try {
            Class<?> slotGroupClass = Class.forName("org.bukkit.inventory.EquipmentSlotGroup");
            Constructor<AttributeModifier> ctor = AttributeModifier.class.getConstructor(
                    NamespacedKey.class, double.class, AttributeModifier.Operation.class, slotGroupClass);
            Object group = resolveSlotGroup(slotGroupClass, entry.slot());
            NamespacedKey key = parseNamespacedKey(entry.id(), entry.uuid(), idx);
            return ctor.newInstance(key, entry.amount(), op, group);
        } catch (Throwable ignored) {
        }

        // 2. 1.20.5〜1.20.6 UUID + String + double + Operation + EquipmentSlotGroup コンストラクタ
        try {
            Class<?> slotGroupClass = Class.forName("org.bukkit.inventory.EquipmentSlotGroup");
            Constructor<AttributeModifier> ctor = AttributeModifier.class.getConstructor(
                    UUID.class, String.class, double.class, AttributeModifier.Operation.class, slotGroupClass);
            Object group = resolveSlotGroup(slotGroupClass, entry.slot());
            UUID uuid = entry.uuid() != null
                    ? entry.uuid()
                    : UUID.nameUUIDFromBytes((entry.attribute() + "#" + idx).getBytes(StandardCharsets.UTF_8));
            String name = entry.name() != null ? entry.name() : entry.attribute();
            return ctor.newInstance(uuid, name, entry.amount(), op, group);
        } catch (Throwable ignored) {
        }

        // 3. 1.13.2〜1.20.4 UUID + String + double + Operation + EquipmentSlot コンストラクタ
        try {
            Constructor<AttributeModifier> ctor = AttributeModifier.class.getConstructor(
                    UUID.class, String.class, double.class, AttributeModifier.Operation.class, EquipmentSlot.class);
            EquipmentSlot slot = resolveEquipmentSlot(entry.slot());
            UUID uuid = entry.uuid() != null
                    ? entry.uuid()
                    : UUID.nameUUIDFromBytes((entry.attribute() + "#" + idx).getBytes(StandardCharsets.UTF_8));
            String name = entry.name() != null ? entry.name() : entry.attribute();
            return ctor.newInstance(uuid, name, entry.amount(), op, slot);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object resolveSlotGroup(Class<?> slotGroupClass, String slot) throws Exception {
        if (slot != null && !slot.isEmpty() && !"any".equalsIgnoreCase(slot)) {
            try {
                Method byName = slotGroupClass.getMethod("getByName", String.class);
                Object found = byName.invoke(null, slot.toLowerCase(Locale.ROOT));
                if (found != null) return found;
            } catch (Throwable ignored) {
            }
        }
        return slotGroupClass.getField("ANY").get(null);
    }

    private static EquipmentSlot resolveEquipmentSlot(String slot) {
        if (slot == null || slot.isEmpty() || "any".equalsIgnoreCase(slot)) return null;
        switch (slot.toLowerCase(Locale.ROOT)) {
            case "mainhand":
            case "hand":
                return EquipmentSlot.HAND;
            case "offhand":
            case "off_hand":
                return EquipmentSlot.OFF_HAND;
            case "feet":
                return EquipmentSlot.FEET;
            case "legs":
                return EquipmentSlot.LEGS;
            case "chest":
                return EquipmentSlot.CHEST;
            case "head":
                return EquipmentSlot.HEAD;
            default:
                return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static NamespacedKey parseNamespacedKey(String id, UUID uuid, int idx) {
        if (id != null && !id.isEmpty()) {
            String lower = id.trim().toLowerCase(Locale.ROOT);
            int colon = lower.indexOf(':');
            String ns = colon >= 0 ? lower.substring(0, colon).replaceAll("[^a-z0-9_.-]", "_") : "minecraft";
            String key = (colon >= 0 ? lower.substring(colon + 1) : lower).replaceAll("[^a-z0-9_./-]", "_");
            if (!ns.isEmpty() && !key.isEmpty()) {
                try {
                    return new NamespacedKey(ns, key);
                } catch (Throwable ignored) {
                }
            }
        }
        String fallback = uuid != null ? uuid.toString() : ("modifier_" + idx);
        return NamespacedKey.minecraft(fallback);
    }

    // ------------------------------------------------------------------
    //  AttributeModifiers の YAML シリアライズ補助
    // ------------------------------------------------------------------

    private static void writeAttributes(ConfigurationSection sec, List<NbtCodec.AttributeEntry> entries) {
        int idx = 0;
        for (NbtCodec.AttributeEntry entry : entries) {
            ConfigurationSection s = sec.createSection(String.valueOf(idx++));
            s.set("attribute", entry.attribute());
            s.set("name", entry.name());
            s.set("id", entry.id());
            s.set("amount", entry.amount());
            s.set("operation", entry.operation());
            s.set("uuid", entry.uuid().toString());
            if (entry.slot() != null) {
                s.set("slot", entry.slot());
            }
        }
    }

    private static List<NbtCodec.AttributeEntry> readAttributes(ConfigurationSection sec) {
        if (sec == null) return java.util.Collections.emptyList();
        List<NbtCodec.AttributeEntry> list = new ArrayList<>();
        int idx = 0;
        for (String key : sec.getKeys(false)) {
            ConfigurationSection s = sec.getConfigurationSection(key);
            if (s == null) continue;
            String attr = NbtCodec.toCanonicalAttribute(s.getString("attribute"));
            if (attr == null) continue;
            String name = s.getString("name", attr);
            String id = s.getString("id", "minecraft:" + attr);
            double amount = s.getDouble("amount", 0.0);
            int operation = s.getInt("operation", 0);
            UUID uuid;
            try {
                uuid = UUID.fromString(s.getString("uuid", ""));
            } catch (IllegalArgumentException e) {
                uuid = UUID.nameUUIDFromBytes((id + "#" + idx).getBytes(StandardCharsets.UTF_8));
            }
            String slot = s.getString("slot");
            list.add(new NbtCodec.AttributeEntry(attr, name, id, amount, operation, uuid, slot));
            idx++;
        }
        return list;
    }

    // ------------------------------------------------------------------
    //  Potion / Firework / Banner のシリアライズ補助
    // ------------------------------------------------------------------

    private static void writePotionMeta(ConfigurationSection sec, PotionMeta meta) {
        try {
            PotionData base = meta.getBasePotionData();
            if (base != null && base.getType() != null) {
                sec.set("type", base.getType().name());
                sec.set("extended", base.isExtended());
                sec.set("upgraded", base.isUpgraded());
            }
        } catch (Throwable ignored) {
        }
        try {
            if (meta.hasColor() && meta.getColor() != null) {
                sec.set("color", meta.getColor().asRGB());
            }
        } catch (Throwable ignored) {
        }
        if (meta.hasCustomEffects()) {
            ConfigurationSection effectsSec = sec.createSection("effects");
            int idx = 0;
            for (PotionEffect effect : meta.getCustomEffects()) {
                ConfigurationSection e = effectsSec.createSection(String.valueOf(idx++));
                e.set("type", effect.getType().getName());
                e.set("duration", effect.getDuration());
                e.set("amplifier", effect.getAmplifier());
                e.set("ambient", effect.isAmbient());
                e.set("particles", effect.hasParticles());
            }
        }
    }

    private static void readPotionMeta(ConfigurationSection sec, PotionMeta meta) {
        if (sec == null) return;
        String typeName = sec.getString("type");
        if (typeName != null) {
            try {
                PotionType pt = PotionType.valueOf(typeName);
                meta.setBasePotionData(new PotionData(
                        pt,
                        pt.isExtendable() && sec.getBoolean("extended", false),
                        pt.isUpgradeable() && sec.getBoolean("upgraded", false)));
            } catch (Throwable ignored) {
            }
        }
        if (sec.isInt("color")) {
            try {
                meta.setColor(Color.fromRGB(sec.getInt("color") & 0xFFFFFF));
            } catch (Throwable ignored) {
            }
        }
        ConfigurationSection effectsSec = sec.getConfigurationSection("effects");
        if (effectsSec != null) {
            for (String key : effectsSec.getKeys(false)) {
                ConfigurationSection e = effectsSec.getConfigurationSection(key);
                if (e == null) continue;
                PotionEffectType pet = PotionEffectType.getByName(e.getString("type", ""));
                if (pet != null) {
                    meta.addCustomEffect(new PotionEffect(
                            pet,
                            e.getInt("duration", 1),
                            e.getInt("amplifier", 0),
                            e.getBoolean("ambient", false),
                            e.getBoolean("particles", true)), true);
                }
            }
        }
    }

    private static void writeFireworkMeta(ConfigurationSection sec, FireworkMeta meta) {
        sec.set("power", meta.getPower());
        if (meta.hasEffects()) {
            ConfigurationSection effectsSec = sec.createSection("effects");
            int idx = 0;
            for (FireworkEffect effect : meta.getEffects()) {
                writeFireworkEffect(effectsSec.createSection(String.valueOf(idx++)), effect);
            }
        }
    }

    private static void readFireworkMeta(ConfigurationSection sec, FireworkMeta meta) {
        if (sec == null) return;
        try {
            meta.setPower(Math.max(0, Math.min(127, sec.getInt("power", 1))));
        } catch (Throwable ignored) {
        }
        ConfigurationSection effectsSec = sec.getConfigurationSection("effects");
        if (effectsSec != null) {
            for (String key : effectsSec.getKeys(false)) {
                FireworkEffect effect = readFireworkEffect(effectsSec.getConfigurationSection(key));
                if (effect != null) meta.addEffect(effect);
            }
        }
    }

    private static void writeFireworkEffect(ConfigurationSection sec, FireworkEffect effect) {
        if (effect == null) return;
        sec.set("type", effect.getType().name());
        sec.set("flicker", effect.hasFlicker());
        sec.set("trail", effect.hasTrail());
        List<Integer> colors = new ArrayList<>();
        for (Color c : effect.getColors()) colors.add(c.asRGB());
        sec.set("colors", colors);
        List<Integer> fades = new ArrayList<>();
        for (Color c : effect.getFadeColors()) fades.add(c.asRGB());
        sec.set("fade-colors", fades);
    }

    private static FireworkEffect readFireworkEffect(ConfigurationSection sec) {
        if (sec == null) return null;
        try {
            FireworkEffect.Builder b = FireworkEffect.builder();
            b.with(FireworkEffect.Type.valueOf(sec.getString("type", "BALL")));
            if (sec.getBoolean("flicker", false)) b.flicker(true);
            if (sec.getBoolean("trail", false)) b.trail(true);
            List<Integer> colors = sec.getIntegerList("colors");
            if (colors.isEmpty()) {
                b.withColor(Color.WHITE);
            } else {
                for (int rgb : colors) b.withColor(Color.fromRGB(rgb & 0xFFFFFF));
            }
            for (int rgb : sec.getIntegerList("fade-colors")) {
                b.withFade(Color.fromRGB(rgb & 0xFFFFFF));
            }
            return b.build();
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static void writeBannerMeta(ConfigurationSection sec, BannerMeta meta) {
        try {
            DyeColor base = meta.getBaseColor();
            if (base != null) sec.set("base-color", base.name());
        } catch (Throwable ignored) {
        }
        if (meta.numberOfPatterns() > 0) {
            ConfigurationSection patSec = sec.createSection("patterns");
            int idx = 0;
            for (Pattern p : meta.getPatterns()) {
                ConfigurationSection ps = patSec.createSection(String.valueOf(idx++));
                ps.set("color", p.getColor().name());
                ps.set("pattern", p.getPattern().getIdentifier());
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static void readBannerMeta(ConfigurationSection sec, BannerMeta meta) {
        if (sec == null) return;
        String base = sec.getString("base-color");
        if (base != null) {
            try {
                meta.setBaseColor(DyeColor.valueOf(base));
            } catch (Throwable ignored) {
            }
        }
        ConfigurationSection patSec = sec.getConfigurationSection("patterns");
        if (patSec != null) {
            for (String key : patSec.getKeys(false)) {
                ConfigurationSection ps = patSec.getConfigurationSection(key);
                if (ps == null) continue;
                try {
                    DyeColor color = DyeColor.valueOf(ps.getString("color", "WHITE"));
                    PatternType type = PatternType.getByIdentifier(ps.getString("pattern", "b"));
                    if (type != null) {
                        meta.addPattern(new Pattern(color, type));
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------
    //  マテリアル: 1.13+ ⇄ 1.12 の名前変換
    // ------------------------------------------------------------------

    /**
     * 1.13+ のマテリアルから 1.12 のマテリアル名とデータ値を求める (Bukkit のレガシー変換テーブルを使用)
     *
     * @return {名前, データ値} または null
     */
    private static String[] toLegacy(Material type) {
        if (!legacyMapping || legacyMappingBroken) return null;
        synchronized (LEGACY_CACHE) {
            if (LEGACY_CACHE.containsKey(type)) return LEGACY_CACHE.get(type);
            String[] result = null;
            try {
                Object unsafe = Bukkit.getUnsafe();
                Method toLegacy = UnsafeValues.class.getMethod("toLegacy", Material.class);
                Method fromLegacy = UnsafeValues.class.getMethod("fromLegacy", MaterialData.class, boolean.class);
                Material legacy = (Material) toLegacy.invoke(unsafe, type);
                if (legacy != null && legacy != type && legacy.name().startsWith("LEGACY_")) {
                    String legacyName = legacy.name().substring("LEGACY_".length());
                    int data = 0;
                    if (type.getMaxDurability() <= 0) {
                        for (int d = 0; d < 16; d++) {
                            @SuppressWarnings("deprecation")
                            MaterialData md = new MaterialData(legacy, (byte) d);
                            if (fromLegacy.invoke(unsafe, md, true) == type) {
                                data = d;
                                break;
                            }
                        }
                    }
                    if (!"AIR".equals(legacyName)) {
                        result = new String[]{legacyName, String.valueOf(data)};
                    }
                }
            } catch (NoSuchMethodException e) {
                legacyMappingBroken = true;
            } catch (Throwable ignored) {
            }
            LEGACY_CACHE.put(type, result);
            return result;
        }
    }

    @SuppressWarnings("deprecation")
    private static Material fromLegacy(String legacyName, int data) {
        if (!legacyMapping || legacyMappingBroken) return null;
        try {
            Material legacyMat = Material.getMaterial("LEGACY_" + legacyName);
            if (legacyMat == null) return null;
            Object unsafe = Bukkit.getUnsafe();
            Method fromLegacy = UnsafeValues.class.getMethod("fromLegacy", MaterialData.class, boolean.class);
            return (Material) fromLegacy.invoke(unsafe, new MaterialData(legacyMat, (byte) data), true);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    //  エンチャント (1.21 での API 変更に備えてリフレクション経由で扱う)
    // ------------------------------------------------------------------

    /**
     * エンチャントの ID を返す。1.13+ は名前空間キー (例: sharpness)、1.12 は旧名 (例: DAMAGE_ALL)。
     * 読み込み側では両方の形式に対応する。
     */
    private static String enchantmentId(Enchantment enchantment) {
        try {
            Object key = Enchantment.class.getMethod("getKey").invoke(enchantment);
            if (key instanceof NamespacedKey && "minecraft".equals(((NamespacedKey) key).getNamespace())) {
                return ((NamespacedKey) key).getKey();
            }
        } catch (Throwable ignored) {
        }
        try {
            return (String) Enchantment.class.getMethod("getName").invoke(enchantment);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final String[][] ENCHANT_NAME_MAP = {
            {"protection", "PROTECTION_ENVIRONMENTAL"}, {"fire_protection", "PROTECTION_FIRE"},
            {"feather_falling", "PROTECTION_FALL"}, {"blast_protection", "PROTECTION_EXPLOSIONS"},
            {"projectile_protection", "PROTECTION_PROJECTILE"}, {"respiration", "OXYGEN"},
            {"aqua_affinity", "WATER_WORKER"}, {"thorns", "THORNS"}, {"depth_strider", "DEPTH_STRIDER"},
            {"frost_walker", "FROST_WALKER"}, {"binding_curse", "BINDING_CURSE"}, {"sharpness", "DAMAGE_ALL"},
            {"smite", "DAMAGE_UNDEAD"}, {"bane_of_arthropods", "DAMAGE_ARTHROPODS"}, {"knockback", "KNOCKBACK"},
            {"fire_aspect", "FIRE_ASPECT"}, {"looting", "LOOT_BONUS_MOBS"}, {"sweeping", "SWEEPING_EDGE"},
            {"sweeping_edge", "SWEEPING_EDGE"}, {"efficiency", "DIG_SPEED"}, {"silk_touch", "SILK_TOUCH"},
            {"unbreaking", "DURABILITY"}, {"fortune", "LOOT_BONUS_BLOCKS"}, {"power", "ARROW_DAMAGE"},
            {"punch", "ARROW_KNOCKBACK"}, {"flame", "ARROW_FIRE"}, {"infinity", "ARROW_INFINITE"},
            {"luck_of_the_sea", "LUCK"}, {"lure", "LURE"}, {"mending", "MENDING"},
            {"vanishing_curse", "VANISHING_CURSE"},
    };

    private static Enchantment findEnchantment(String id) {
        // 1.13+: 名前空間キーで検索
        try {
            Method byKey = Enchantment.class.getMethod("getByKey", NamespacedKey.class);
            String keyName = id;
            for (String[] pair : ENCHANT_NAME_MAP) {
                if (pair[1].equalsIgnoreCase(id)) {
                    keyName = pair[0];
                    break;
                }
            }
            @SuppressWarnings("deprecation")
            NamespacedKey key = NamespacedKey.minecraft(keyName.toLowerCase(Locale.ROOT));
            Object result = byKey.invoke(null, key);
            if (result != null) return (Enchantment) result;
        } catch (Throwable ignored) {
        }
        // 1.12: 旧名で検索
        try {
            Method byName = Enchantment.class.getMethod("getByName", String.class);
            String legacyName = id;
            for (String[] pair : ENCHANT_NAME_MAP) {
                if (pair[0].equalsIgnoreCase(id)) {
                    legacyName = pair[1];
                    break;
                }
            }
            Object result = byName.invoke(null, legacyName);
            if (result != null) return (Enchantment) result;
            return (Enchantment) byName.invoke(null, id.toUpperCase(Locale.ROOT));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    //  バージョン差のある API
    // ------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private static short safeGetDurability(ItemStack item) {
        try {
            return item.getDurability();
        } catch (Throwable t) {
            return 0;
        }
    }

    @SuppressWarnings("deprecation")
    private static void safeSetDurability(ItemStack item, short damage) {
        try {
            item.setDurability(damage);
        } catch (Throwable ignored) {
        }
    }

    private static Integer getCustomModelData(ItemMeta meta) {
        try {
            Method has = ItemMeta.class.getMethod("hasCustomModelData");
            if ((Boolean) has.invoke(meta)) {
                return (Integer) ItemMeta.class.getMethod("getCustomModelData").invoke(meta);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void setCustomModelData(ItemMeta meta, int value) {
        try {
            ItemMeta.class.getMethod("setCustomModelData", Integer.class).invoke(meta, value);
        } catch (Throwable ignored) {
        }
    }
}
