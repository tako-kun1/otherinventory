package com.necnion8.otherinventory.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * バージョンに依存しない純粋な Java 実装の GZIP 圧縮 NBT リーダー/ライター。
 * <p>
 * Minecraft のバイナリ NBT 仕様 (TAG_Byte〜TAG_Long_Array) は 1.12.2 から最新バージョンまで共通のため、
 * NMS リフレクションを使わずに以下の汎用処理を行う。
 * <ul>
 *   <li>1.12.2〜1.20.4 の {@code tag} 内のカスタム NBT / {@code PublicBukkitValues} と、
 *       1.20.5+ の {@code components."minecraft:custom_data"} の相互抽出・注入</li>
 *   <li>{@code AttributeModifiers} (1.12〜1.15 / 1.16〜1.20.4 / 1.20.5〜1.20.6 / 1.21.0〜1.21.1 / 1.21.2+)
 *       のスキーマ・属性 ID・UUID/ResourceLocation・Operation・Slot の相互変換および正規化</li>
 *   <li>1.12.2 の {@code BlockEntityTag} に欠落している {@code id} の補完 (DataFixer がシュルカーボックス等の
 *       中身をアップグレードできるようにするため)</li>
 * </ul>
 */
public final class NbtCodec {

    public static final byte TAG_END = 0;
    public static final byte TAG_BYTE = 1;
    public static final byte TAG_SHORT = 2;
    public static final byte TAG_INT = 3;
    public static final byte TAG_LONG = 4;
    public static final byte TAG_FLOAT = 5;
    public static final byte TAG_DOUBLE = 6;
    public static final byte TAG_BYTE_ARRAY = 7;
    public static final byte TAG_STRING = 8;
    public static final byte TAG_LIST = 9;
    public static final byte TAG_COMPOUND = 10;
    public static final byte TAG_INT_ARRAY = 11;
    public static final byte TAG_LONG_ARRAY = 12;

    /** 1.16 (Attribute名 snake_case 化・UUID int[4] 化) のデータバージョン */
    public static final int ATTRIBUTE_RENAME_1_16_VERSION = 2529;
    /** 1.20.5 (Data Components 導入) のデータバージョン */
    public static final int DATA_COMPONENTS_VERSION = 3837;
    /** 1.21.0 (AttributeModifier の UUID+Name が ResourceLocation id に変更) のデータバージョン */
    public static final int ATTRIBUTE_ID_1_21_VERSION = 3953;
    /** 1.21.2 (Attribute 名から generic./player./zombie. プレフィックスが廃止) のデータバージョン */
    public static final int ATTRIBUTE_NOPREFIX_1_21_2_VERSION = 4080;

    /** Bukkit PersistentDataContainer 互換ルートキー */
    public static final String PUBLIC_BUKKIT_VALUES = "PublicBukkitValues";
    /** アイテムを OtherInventory に投入したサーバー ID の NBT キー */
    public static final String KEY_SERVER_ID = "otherinventory:server";
    /** アイテムが最初に OtherInventory に投入されたサーバー ID の NBT キー */
    public static final String KEY_ORIGIN_SERVER_ID = "otherinventory:origin_server";

    /**
     * 1.12.2〜1.20.4 の {@code root.tag} 内で Bukkit の ItemMeta または専用コンバータが個別管理する標準キー。
     * これら以外のキー (PublicBukkitValues やプラグイン独自 NBT 等) を「カスタム NBT」として抽出する。
     */
    private static final Set<String> VANILLA_TAG_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "display",
            "ench",
            "Enchantments",
            "StoredEnchantments",
            "AttributeModifiers",
            "Damage",
            "Unbreakable",
            "HideFlags",
            "RepairCost",
            "CustomModelData",
            "BlockEntityTag",
            "Items",
            "ChargedProjectiles",
            "Charged",
            "Potion",
            "CustomPotionEffects",
            "CustomPotionColor",
            "custom_potion_effects",
            "pages",
            "filtered_pages",
            "title",
            "filtered_title",
            "author",
            "generation",
            "resolved"
    )));

    private static final Set<String> LEGACY_VALID_SLOTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "mainhand", "offhand", "feet", "legs", "chest", "head"
    )));

    private static final Set<String> MODERN_VALID_SLOTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "any", "mainhand", "offhand", "hand", "feet", "legs", "chest", "head", "armor", "body"
    )));

    /**
     * バージョン間の Attribute 名定義テーブル:
     * {canonicalKey, 1.12〜1.15名, 1.16〜1.20.4名, 1.20.5〜1.21.1名, 1.21.2+名, 導入最小DataVersion}
     */
    private static final Object[][] ATTRIBUTE_TABLE = {
            {"max_health", "generic.maxHealth", "minecraft:generic.max_health", "minecraft:generic.max_health", "minecraft:max_health", 0},
            {"follow_range", "generic.followRange", "minecraft:generic.follow_range", "minecraft:generic.follow_range", "minecraft:follow_range", 0},
            {"knockback_resistance", "generic.knockbackResistance", "minecraft:generic.knockback_resistance", "minecraft:generic.knockback_resistance", "minecraft:knockback_resistance", 0},
            {"movement_speed", "generic.movementSpeed", "minecraft:generic.movement_speed", "minecraft:generic.movement_speed", "minecraft:movement_speed", 0},
            {"flying_speed", "generic.flyingSpeed", "minecraft:generic.flying_speed", "minecraft:generic.flying_speed", "minecraft:flying_speed", 0},
            {"attack_damage", "generic.attackDamage", "minecraft:generic.attack_damage", "minecraft:generic.attack_damage", "minecraft:attack_damage", 0},
            {"attack_knockback", "generic.attackKnockback", "minecraft:generic.attack_knockback", "minecraft:generic.attack_knockback", "minecraft:attack_knockback", 1952},
            {"attack_speed", "generic.attackSpeed", "minecraft:generic.attack_speed", "minecraft:generic.attack_speed", "minecraft:attack_speed", 0},
            {"armor", "generic.armor", "minecraft:generic.armor", "minecraft:generic.armor", "minecraft:armor", 0},
            {"armor_toughness", "generic.armorToughness", "minecraft:generic.armor_toughness", "minecraft:generic.armor_toughness", "minecraft:armor_toughness", 0},
            {"luck", "generic.luck", "minecraft:generic.luck", "minecraft:generic.luck", "minecraft:luck", 0},
            {"jump_strength", "horse.jumpStrength", "minecraft:horse.jump_strength", "minecraft:generic.jump_strength", "minecraft:jump_strength", 0},
            {"spawn_reinforcements", "zombie.spawnReinforcements", "minecraft:zombie.spawn_reinforcements", "minecraft:zombie.spawn_reinforcements", "minecraft:spawn_reinforcements", 0},
            {"fall_damage_multiplier", null, null, "minecraft:generic.fall_damage_multiplier", "minecraft:fall_damage_multiplier", 3837},
            {"gravity", null, null, "minecraft:generic.gravity", "minecraft:gravity", 3837},
            {"safe_fall_distance", null, null, "minecraft:generic.safe_fall_distance", "minecraft:safe_fall_distance", 3837},
            {"scale", null, null, "minecraft:generic.scale", "minecraft:scale", 3837},
            {"step_height", null, null, "minecraft:generic.step_height", "minecraft:step_height", 3837},
            {"block_break_speed", null, null, "minecraft:player.block_break_speed", "minecraft:block_break_speed", 3837},
            {"block_interaction_range", null, null, "minecraft:player.block_interaction_range", "minecraft:block_interaction_range", 3837},
            {"entity_interaction_range", null, null, "minecraft:player.entity_interaction_range", "minecraft:entity_interaction_range", 3837},
            {"burning_time", null, null, "minecraft:generic.burning_time", "minecraft:burning_time", 3953},
            {"explosion_knockback_resistance", null, null, "minecraft:generic.explosion_knockback_resistance", "minecraft:explosion_knockback_resistance", 3953},
            {"movement_efficiency", null, null, "minecraft:generic.movement_efficiency", "minecraft:movement_efficiency", 3953},
            {"oxygen_bonus", null, null, "minecraft:generic.oxygen_bonus", "minecraft:oxygen_bonus", 3953},
            {"water_movement_efficiency", null, null, "minecraft:generic.water_movement_efficiency", "minecraft:water_movement_efficiency", 3953},
            {"mining_efficiency", null, null, "minecraft:player.mining_efficiency", "minecraft:mining_efficiency", 3953},
            {"sneaking_speed", null, null, "minecraft:player.sneaking_speed", "minecraft:sneaking_speed", 3953},
            {"submerged_mining_speed", null, null, "minecraft:player.submerged_mining_speed", "minecraft:submerged_mining_speed", 3953},
            {"sweeping_damage_ratio", null, null, "minecraft:player.sweeping_damage_ratio", "minecraft:sweeping_damage_ratio", 3953},
            {"tempt_range", null, null, null, "minecraft:tempt_range", 4080}
    };

    private NbtCodec() {
    }

    // ------------------------------------------------------------------
    //  GZIP NBT 読み書き
    // ------------------------------------------------------------------

    public static NbtCompound readCompressed(byte[] bytes) throws IOException {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(bytes)))) {
            byte type = in.readByte();
            if (type != TAG_COMPOUND) {
                throw new IOException("ルートタグが TAG_Compound ではありません (type=" + type + ")");
            }
            in.readUTF(); // ルート名 (通常は "")
            return readCompoundPayload(in);
        }
    }

    /**
     * 直前に解析したバイト列と解析結果 (スレッドごとに 1 件)。
     * アイテム 1 個の保存・読み込みでは同じバイト列からサーバー ID・カスタム NBT・属性などを続けて抽出するため、
     * 毎回 GZIP 展開と解析を行わずに済むようにする。
     */
    private static final ThreadLocal<Object[]> LAST_PARSED = new ThreadLocal<>();

    /**
     * 読み取り専用で使う解析結果を返す。同じバイト列 (同一インスタンス) を直前に解析していれば、その結果を再利用する。
     * <p>
     * 返された {@link NbtCompound} は他の呼び出しと共有されるため、<b>変更してはならない</b>。
     * 変更する場合は {@link #readCompressed(byte[])} で新しく解析すること。
     * また、渡したバイト列を後から書き換えてはならない (シリアライズ結果・DB から読んだデータは書き換えない前提)。
     */
    static NbtCompound readShared(byte[] bytes) throws IOException {
        Object[] last = LAST_PARSED.get();
        if (last != null && last[0] == bytes) {
            return (NbtCompound) last[1];
        }
        NbtCompound root = readCompressed(bytes);
        LAST_PARSED.set(new Object[]{bytes, root});
        return root;
    }

    public static byte[] writeCompressed(NbtCompound root) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(raw))) {
            out.writeByte(TAG_COMPOUND);
            out.writeUTF("");
            writeCompoundPayload(out, root);
        }
        return raw.toByteArray();
    }

    // ------------------------------------------------------------------
    //  カスタム NBT の抽出・注入 (1.12.2〜1.20.4 tag ⇄ 1.20.5+ custom_data)
    // ------------------------------------------------------------------

    /**
     * アイテムのシリアライズ済み GZIP NBT から、バージョン非依存のカスタム NBT を抽出して Base64 文字列で返す。
     * カスタム NBT が存在しない場合は null を返す。
     */
    public static String extractCustomNbt(byte[] itemBytes) {
        if (itemBytes == null || itemBytes.length == 0) return null;
        try {
            NbtCompound root = readShared(itemBytes);
            NbtCompound extracted = new NbtCompound();

            // 1.20.5+: components."minecraft:custom_data"
            NbtCompound components = root.getCompound("components");
            if (components != null) {
                NbtCompound customData = components.getCompound("minecraft:custom_data");
                if (customData != null) {
                    for (Map.Entry<String, NbtTag> entry : customData.entries().entrySet()) {
                        if (!"AttributeModifiers".equals(entry.getKey())) {
                            extracted.put(entry.getKey(), entry.getValue());
                        }
                    }
                }
            }

            // 1.12.2〜1.20.4: tag 内の非バニラ標準キー (PublicBukkitValues・独自 NBT 等)
            NbtCompound tag = root.getCompound("tag");
            if (tag != null) {
                for (Map.Entry<String, NbtTag> entry : tag.entries().entrySet()) {
                    if (!VANILLA_TAG_KEYS.contains(entry.getKey())) {
                        extracted.put(entry.getKey(), entry.getValue());
                    }
                }
            }

            if (extracted.isEmpty()) {
                return null;
            }
            return Base64.getEncoder().encodeToString(writeCompressed(extracted));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 抽出したカスタム NBT (Base64) を、対象サーバーのデータバージョンに合わせた位置へ注入する。
     * <ul>
     *   <li>{@code targetDataVersion >= 3837} (1.20.5+): {@code root.components."minecraft:custom_data"} にマージ</li>
     *   <li>{@code targetDataVersion < 3837} (1.12.2〜1.20.4): {@code root.tag} にマージ</li>
     * </ul>
     */
    public static byte[] injectCustomNbt(byte[] itemBytes, String customNbtBase64, int targetDataVersion) {
        if (itemBytes == null || customNbtBase64 == null || customNbtBase64.isEmpty()) {
            return itemBytes;
        }
        try {
            NbtCompound custom = readCompressed(Base64.getDecoder().decode(customNbtBase64));
            if (custom.isEmpty()) return itemBytes;

            NbtCompound root = readCompressed(itemBytes);
            if (targetDataVersion >= DATA_COMPONENTS_VERSION || root.getCompound("components") != null) {
                NbtCompound components = root.getOrCreateCompound("components");
                NbtCompound customData = components.getOrCreateCompound("minecraft:custom_data");
                mergeCompound(customData, custom);
            } else {
                NbtCompound tag = root.getOrCreateCompound("tag");
                mergeCompound(tag, custom);
            }
            return writeCompressed(root);
        } catch (Throwable ignored) {
            return itemBytes;
        }
    }

    private static void mergeCompound(NbtCompound target, NbtCompound source) {
        for (Map.Entry<String, NbtTag> entry : source.entries().entrySet()) {
            String key = entry.getKey();
            if ("AttributeModifiers".equals(key)) continue;
            NbtTag value = entry.getValue();
            NbtTag existing = target.get(key);
            if (existing instanceof NbtCompound && value instanceof NbtCompound) {
                mergeCompound((NbtCompound) existing, (NbtCompound) value);
            } else if (existing == null) {
                target.put(key, value);
            }
        }
    }

    // ------------------------------------------------------------------
    //  投入サーバー ID の抽出・注入 (1.12.2〜1.20.4 tag ⇄ 1.20.5+ custom_data)
    // ------------------------------------------------------------------

    /**
     * アイテムの GZIP NBT から、記録されている投入サーバー ID を取得する。
     * 未記録の場合は null を返す。
     */
    public static String extractServerId(byte[] itemBytes) {
        if (itemBytes == null || itemBytes.length == 0) return null;
        try {
            NbtCompound root = readShared(itemBytes);
            return extractStringTagFromItem(root, KEY_SERVER_ID);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * アイテムの GZIP NBT から、最初に OtherInventory に投入されたサーバー ID を取得する。
     * 複数サーバーを経由していない場合は {@link #extractServerId(byte[])} と同じ値を返し、未記録なら null を返す。
     */
    public static String extractOriginServerId(byte[] itemBytes) {
        if (itemBytes == null || itemBytes.length == 0) return null;
        try {
            NbtCompound root = readShared(itemBytes);
            String origin = extractStringTagFromItem(root, KEY_ORIGIN_SERVER_ID);
            if (origin != null && !origin.isEmpty()) {
                return origin;
            }
            return extractStringTagFromItem(root, KEY_SERVER_ID);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractStringTagFromItem(NbtCompound itemRoot, String key) {
        if (itemRoot == null) return null;
        NbtCompound components = itemRoot.getCompound("components");
        if (components != null) {
            NbtCompound customData = components.getCompound("minecraft:custom_data");
            if (customData != null) {
                NbtCompound pbv = customData.getCompound(PUBLIC_BUKKIT_VALUES);
                if (pbv != null) {
                    String val = pbv.getString(key);
                    if (val != null && !val.isEmpty()) return val;
                }
                String direct = customData.getString(key);
                if (direct != null && !direct.isEmpty()) return direct;
            }
        }
        NbtCompound tag = itemRoot.getCompound("tag");
        if (tag != null) {
            NbtCompound pbv = tag.getCompound(PUBLIC_BUKKIT_VALUES);
            if (pbv != null) {
                String val = pbv.getString(key);
                if (val != null && !val.isEmpty()) return val;
            }
            String direct = tag.getString(key);
            if (direct != null && !direct.isEmpty()) return direct;
        }
        return null;
    }

    /**
     * アイテムおよび内部のコンテナアイテムの GZIP NBT に投入サーバー ID を書き込む。
     * <ul>
     *   <li>{@code overwrite == false}: まだサーバー ID が記録されていないアイテムにのみ書き込む。</li>
     *   <li>{@code overwrite == true}: 既に別サーバーの ID が記録されている場合、元の値を
     *       {@link #KEY_ORIGIN_SERVER_ID} に保持した上で {@link #KEY_SERVER_ID} を更新する。</li>
     * </ul>
     */
    public static byte[] injectServerId(byte[] itemBytes, String serverId, boolean overwrite, int targetDataVersion) {
        return injectServerId(itemBytes, serverId, null, overwrite, targetDataVersion);
    }

    /**
     * アイテムおよび内部のコンテナアイテムの GZIP NBT に投入サーバー ID と初回投入サーバー ID を書き込む。
     */
    public static byte[] injectServerId(byte[] itemBytes, String serverId, String originServerId,
                                        boolean overwrite, int targetDataVersion) {
        if (itemBytes == null || itemBytes.length == 0 || serverId == null || serverId.trim().isEmpty()) {
            return itemBytes;
        }
        String trimmedServer = serverId.trim();
        String trimmedOrigin = (originServerId != null && !originServerId.trim().isEmpty())
                ? originServerId.trim()
                : null;
        try {
            NbtCompound root = readCompressed(itemBytes);
            if (!applyServerIdRecursive(root, trimmedServer, trimmedOrigin, overwrite, targetDataVersion, 0)) {
                return itemBytes;
            }
            byte[] written = writeCompressed(root);
            // 書き込んだ内容と解析結果は一致するため、続く抽出処理 (予備データ作成等) で再解析しないよう共有する
            LAST_PARSED.set(new Object[]{written, root});
            return written;
        } catch (Throwable ignored) {
            return itemBytes;
        }
    }

    private static boolean applyServerIdRecursive(NbtCompound itemRoot, String serverId, String forcedOrigin,
                                                  boolean overwrite, int targetDataVersion, int depth) {
        if (itemRoot == null || depth > 8) return false;
        boolean modified = false;

        String existingServer = extractStringTagFromItem(itemRoot, KEY_SERVER_ID);
        String existingOrigin = extractStringTagFromItem(itemRoot, KEY_ORIGIN_SERVER_ID);
        if (existingOrigin == null && forcedOrigin != null) {
            existingOrigin = forcedOrigin;
        }

        boolean useComponents = targetDataVersion >= DATA_COMPONENTS_VERSION || itemRoot.getCompound("components") != null;
        NbtCompound pbv = useComponents
                ? itemRoot.getOrCreateCompound("components")
                        .getOrCreateCompound("minecraft:custom_data")
                        .getOrCreateCompound(PUBLIC_BUKKIT_VALUES)
                : itemRoot.getOrCreateCompound("tag")
                        .getOrCreateCompound(PUBLIC_BUKKIT_VALUES);

        if (existingServer == null || existingServer.isEmpty()) {
            pbv.put(KEY_SERVER_ID, new NbtString(serverId));
            if (existingOrigin != null && !existingOrigin.isEmpty() && !existingOrigin.equals(serverId)) {
                pbv.put(KEY_ORIGIN_SERVER_ID, new NbtString(existingOrigin));
            }
            modified = true;
        } else if (overwrite && !existingServer.equals(serverId)) {
            String originToKeep = (existingOrigin != null && !existingOrigin.isEmpty()) ? existingOrigin : existingServer;
            if (!originToKeep.equals(pbv.getString(KEY_ORIGIN_SERVER_ID))) {
                pbv.put(KEY_ORIGIN_SERVER_ID, new NbtString(originToKeep));
            }
            pbv.put(KEY_SERVER_ID, new NbtString(serverId));
            modified = true;
        } else {
            if (!existingServer.equals(pbv.getString(KEY_SERVER_ID))) {
                pbv.put(KEY_SERVER_ID, new NbtString(existingServer));
                modified = true;
            }
            if (existingOrigin != null && !existingOrigin.isEmpty()
                    && !existingOrigin.equals(existingServer)
                    && !existingOrigin.equals(pbv.getString(KEY_ORIGIN_SERVER_ID))) {
                pbv.put(KEY_ORIGIN_SERVER_ID, new NbtString(existingOrigin));
                modified = true;
            }
        }

        // 1. 1.20.5+ コンテナコンポーネント内のアイテムへ再帰適用
        NbtCompound components = itemRoot.getCompound("components");
        if (components != null) {
            for (String compKey : Arrays.asList("minecraft:container", "minecraft:bundle_contents", "minecraft:charged_projectiles")) {
                NbtTag compTag = components.get(compKey);
                NbtList list = null;
                if (compTag instanceof NbtList) {
                    list = (NbtList) compTag;
                } else if (compTag instanceof NbtCompound) {
                    NbtCompound compCompound = (NbtCompound) compTag;
                    list = compCompound.getList("items");
                    if (list == null) list = compCompound.getList("projectiles");
                }
                if (list != null) {
                    for (NbtTag elem : list.elements()) {
                        if (!(elem instanceof NbtCompound)) continue;
                        NbtCompound elemCompound = (NbtCompound) elem;
                        NbtCompound childItem = elemCompound.getCompound("item");
                        if (childItem == null && elemCompound.getString("id") != null) {
                            childItem = elemCompound;
                        }
                        if (childItem != null && applyServerIdRecursive(
                                childItem, serverId, null, overwrite, targetDataVersion, depth + 1)) {
                            modified = true;
                        }
                    }
                }
            }
        }

        // 2. 1.12.2〜1.20.4 BlockEntityTag.Items / Items / ChargedProjectiles 内のアイテムへ再帰適用
        NbtCompound tag = itemRoot.getCompound("tag");
        if (tag != null) {
            NbtCompound blockEntityTag = tag.getCompound("BlockEntityTag");
            if (blockEntityTag != null) {
                NbtList items = blockEntityTag.getList("Items");
                if (items != null) {
                    for (NbtTag elem : items.elements()) {
                        if (elem instanceof NbtCompound && applyServerIdRecursive(
                                (NbtCompound) elem, serverId, null, overwrite, targetDataVersion, depth + 1)) {
                            modified = true;
                        }
                    }
                }
            }
            for (String listKey : Arrays.asList("Items", "ChargedProjectiles")) {
                NbtList list = tag.getList(listKey);
                if (list != null) {
                    for (NbtTag elem : list.elements()) {
                        if (elem instanceof NbtCompound && applyServerIdRecursive(
                                (NbtCompound) elem, serverId, null, overwrite, targetDataVersion, depth + 1)) {
                            modified = true;
                        }
                    }
                }
            }
        }

        return modified;
    }

    /**
     * アイテムの GZIP NBT から、ルートおよびコンテナ内部に含まれるすべてのアイテム ID (例: "minecraft:shulker_box") を抽出する。
     */
    public static List<String> extractAllItemIds(byte[] itemBytes) {
        if (itemBytes == null || itemBytes.length == 0) return Collections.emptyList();
        try {
            NbtCompound root = readShared(itemBytes);
            List<String> ids = new ArrayList<>();
            collectItemIdsRecursive(root, ids, 0);
            return ids;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static void collectItemIdsRecursive(NbtCompound itemRoot, List<String> out, int depth) {
        if (itemRoot == null || depth > 8) return;
        String id = itemRoot.getString("id");
        if (id != null && !id.isEmpty()) {
            int damage = itemRoot.getInt("Damage", 0);
            out.add(damage > 0 ? id + ":" + damage : id);
        }

        NbtCompound components = itemRoot.getCompound("components");
        if (components != null) {
            for (String compKey : Arrays.asList("minecraft:container", "minecraft:bundle_contents", "minecraft:charged_projectiles")) {
                NbtTag compTag = components.get(compKey);
                NbtList list = null;
                if (compTag instanceof NbtList) {
                    list = (NbtList) compTag;
                } else if (compTag instanceof NbtCompound) {
                    NbtCompound compCompound = (NbtCompound) compTag;
                    list = compCompound.getList("items");
                    if (list == null) list = compCompound.getList("projectiles");
                }
                if (list != null) {
                    for (NbtTag elem : list.elements()) {
                        if (!(elem instanceof NbtCompound)) continue;
                        NbtCompound elemCompound = (NbtCompound) elem;
                        NbtCompound childItem = elemCompound.getCompound("item");
                        if (childItem == null && elemCompound.getString("id") != null) {
                            childItem = elemCompound;
                        }
                        if (childItem != null) {
                            collectItemIdsRecursive(childItem, out, depth + 1);
                        }
                    }
                }
            }
        }

        NbtCompound tag = itemRoot.getCompound("tag");
        if (tag != null) {
            NbtCompound blockEntityTag = tag.getCompound("BlockEntityTag");
            if (blockEntityTag != null) {
                NbtList items = blockEntityTag.getList("Items");
                if (items != null) {
                    for (NbtTag elem : items.elements()) {
                        if (elem instanceof NbtCompound) {
                            collectItemIdsRecursive((NbtCompound) elem, out, depth + 1);
                        }
                    }
                }
            }
            for (String listKey : Arrays.asList("Items", "ChargedProjectiles")) {
                NbtList list = tag.getList(listKey);
                if (list != null) {
                    for (NbtTag elem : list.elements()) {
                        if (elem instanceof NbtCompound) {
                            collectItemIdsRecursive((NbtCompound) elem, out, depth + 1);
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    //  AttributeModifiers のバージョン間相互変換 (1.12.2 ⇄ 1.16 ⇄ 1.20.5 ⇄ 1.21 ⇄ 1.21.2+)
    // ------------------------------------------------------------------

    /**
     * アイテムの GZIP NBT から AttributeModifiers を正規化構造として抽出する。
     * 1.12〜1.20.4 の {@code tag.AttributeModifiers} と
     * 1.20.5+ の {@code components."minecraft:attribute_modifiers"} の両方に対応する。
     */
    public static List<AttributeEntry> extractAttributes(byte[] itemBytes) {
        if (itemBytes == null || itemBytes.length == 0) return Collections.emptyList();
        try {
            NbtCompound root = readShared(itemBytes);
            return extractAttributesFromItemCompound(root);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static List<AttributeEntry> extractAttributesFromItemCompound(NbtCompound root) {
        List<AttributeEntry> result = new ArrayList<>();

        // 1. 1.20.5+: components."minecraft:attribute_modifiers"
        NbtCompound components = root.getCompound("components");
        if (components != null) {
            NbtTag attrComp = components.get("minecraft:attribute_modifiers");
            NbtList modifiers = null;
            if (attrComp instanceof NbtCompound) {
                modifiers = ((NbtCompound) attrComp).getList("modifiers");
            } else if (attrComp instanceof NbtList) {
                modifiers = (NbtList) attrComp;
            }
            if (modifiers != null) {
                int idx = 0;
                for (NbtTag elem : modifiers.elements()) {
                    if (elem instanceof NbtCompound) {
                        AttributeEntry parsed = parseModifierCompound((NbtCompound) elem, idx++);
                        if (parsed != null) result.add(parsed);
                    }
                }
            }
        }

        // 2. 1.12.2〜1.20.4: tag.AttributeModifiers
        NbtCompound tag = root.getCompound("tag");
        if (tag != null && result.isEmpty()) {
            NbtList list = tag.getList("AttributeModifiers");
            if (list != null) {
                int idx = 0;
                for (NbtTag elem : list.elements()) {
                    if (elem instanceof NbtCompound) {
                        AttributeEntry parsed = parseModifierCompound((NbtCompound) elem, idx++);
                        if (parsed != null) result.add(parsed);
                    }
                }
            }
        }
        return result;
    }

    private static AttributeEntry parseModifierCompound(NbtCompound c, int index) {
        String rawAttr = c.getString("AttributeName");
        if (rawAttr == null) rawAttr = c.getString("type");
        String canonicalAttr = toCanonicalAttribute(rawAttr);
        if (canonicalAttr == null) return null;

        double amount = c.getDouble("Amount", c.getDouble("amount", 0.0));
        int operation = parseOperation(c.get("Operation") != null ? c.get("Operation") : c.get("operation"));
        String slot = c.getString("Slot");
        if (slot == null) slot = c.getString("slot");
        if (slot != null) {
            slot = slot.trim().toLowerCase(Locale.ROOT);
            if (slot.isEmpty() || "any".equals(slot)) {
                slot = null;
            }
        }

        String id = c.getString("id");
        String name = c.getString("Name");
        if (name == null) name = c.getString("name");

        UUID uuid = extractUuid(c);
        if (uuid == null || (uuid.getMostSignificantBits() == 0L && uuid.getLeastSignificantBits() == 0L)) {
            String seed = (id != null ? id : (name != null ? name : canonicalAttr)) + "#" + index;
            uuid = UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
        }
        if (name == null || name.isEmpty()) {
            name = id != null ? id : canonicalAttr;
        }
        if (id == null || id.isEmpty()) {
            id = sanitizeNamespacedId(name, uuid);
        } else {
            id = sanitizeNamespacedId(id, uuid);
        }

        return new AttributeEntry(canonicalAttr, name, id, amount, operation, uuid, slot);
    }

    /**
     * 正規化された AttributeEntry リストを、ターゲットサーバーのデータバージョンに対応したスキーマで注入する。
     */
    public static byte[] injectAttributes(byte[] itemBytes, List<AttributeEntry> entries, int targetDataVersion) {
        if (itemBytes == null || entries == null || entries.isEmpty()) {
            return itemBytes;
        }
        try {
            NbtCompound root = readCompressed(itemBytes);
            writeAttributesToItemCompound(root, entries, targetDataVersion);
            return writeCompressed(root);
        } catch (Throwable ignored) {
            return itemBytes;
        }
    }

    private static void writeAttributesToItemCompound(NbtCompound root, List<AttributeEntry> entries, int targetDataVersion) {
        List<NbtTag> built = new ArrayList<>();
        Set<UUID> usedUuids = new HashSet<>();
        Set<String> usedIds = new HashSet<>();

        int idx = 0;
        for (AttributeEntry entry : entries) {
            idx++;
            String attrName = formatAttributeForVersion(entry.attribute(), targetDataVersion);
            if (attrName == null) {
                // このターゲットバージョンに存在しない Attribute はスキップ
                continue;
            }

            UUID uuid = entry.uuid();
            if (!usedUuids.add(uuid)) {
                uuid = UUID.nameUUIDFromBytes((uuid.toString() + "#" + idx).getBytes(StandardCharsets.UTF_8));
                usedUuids.add(uuid);
            }

            String id = sanitizeNamespacedId(entry.id(), uuid);
            if (!usedIds.add(id)) {
                id = "minecraft:" + uuid.toString();
                usedIds.add(id);
            }

            NbtCompound mod = new NbtCompound();
            if (targetDataVersion >= DATA_COMPONENTS_VERSION) {
                // 1.20.5+ Data Components スキーマ
                mod.put("type", new NbtString(attrName));
                if (targetDataVersion >= ATTRIBUTE_ID_1_21_VERSION) {
                    // 1.21+: id (ResourceLocation)
                    mod.put("id", new NbtString(id));
                } else {
                    // 1.20.5〜1.20.6: uuid (int[4]) + name
                    mod.put("uuid", new NbtScalar(TAG_INT_ARRAY, uuidToIntArray(uuid)));
                    mod.put("name", new NbtString(entry.name() != null ? entry.name() : entry.attribute()));
                }
                mod.put("amount", new NbtScalar(TAG_DOUBLE, entry.amount()));
                mod.put("operation", new NbtString(formatOperationString(entry.operation())));
                String modernSlot = mapSlotForModern(entry.slot());
                if (modernSlot != null) {
                    mod.put("slot", new NbtString(modernSlot));
                }
            } else {
                // 1.12.2〜1.20.4 root.tag.AttributeModifiers スキーマ
                mod.put("AttributeName", new NbtString(attrName));
                mod.put("Name", new NbtString(entry.name() != null ? entry.name() : attrName));
                mod.put("Amount", new NbtScalar(TAG_DOUBLE, entry.amount()));
                mod.put("Operation", new NbtScalar(TAG_INT, entry.operation()));
                if (targetDataVersion >= ATTRIBUTE_RENAME_1_16_VERSION) {
                    // 1.16〜1.20.4: UUID int[4]
                    mod.put("UUID", new NbtScalar(TAG_INT_ARRAY, uuidToIntArray(uuid)));
                } else {
                    // 1.12.2〜1.15.2: UUIDMost / UUIDLeast
                    mod.put("UUIDMost", new NbtScalar(TAG_LONG, uuid.getMostSignificantBits()));
                    mod.put("UUIDLeast", new NbtScalar(TAG_LONG, uuid.getLeastSignificantBits()));
                }
                String legacySlot = mapSlotForLegacy(entry.slot());
                if (legacySlot != null) {
                    mod.put("Slot", new NbtString(legacySlot));
                }
            }
            built.add(mod);
        }

        if (targetDataVersion >= DATA_COMPONENTS_VERSION) {
            NbtCompound components = root.getOrCreateCompound("components");
            if (built.isEmpty()) {
                components.entries().remove("minecraft:attribute_modifiers");
            } else {
                // 1.20.5〜1.21.4 の Codec.withAlternative および 1.21.5+ の単一リスト形式の双方で有効な直接リスト形式を使用
                components.put("minecraft:attribute_modifiers", new NbtList(TAG_COMPOUND, built));
            }
        } else {
            NbtCompound tag = root.getOrCreateCompound("tag");
            if (built.isEmpty()) {
                tag.entries().remove("AttributeModifiers");
            } else {
                tag.put("AttributeModifiers", new NbtList(TAG_COMPOUND, built));
            }
        }
    }

    // ------------------------------------------------------------------
    //  古い NBT のアップグレード前補正 (BlockEntityTag.id + AttributeModifiers 正規化)
    // ------------------------------------------------------------------

    /**
     * アップグレード対象の生 NBT に対して、DataFixer / ItemStack.CODEC が失敗しないよう以下の正規化を再帰的に行う。
     * <ul>
     *   <li>1.12.2 等の {@code tag.BlockEntityTag} に欠落している {@code id} の補完</li>
     *   <li>{@code AttributeModifiers} の属性名・UUID 形式・数値型・重複 ID の正規化</li>
     * </ul>
     */
    public static byte[] normalizeBeforeUpgrade(byte[] itemBytes) {
        return normalizeBeforeUpgrade(itemBytes, -1);
    }

    public static byte[] normalizeBeforeUpgrade(byte[] itemBytes, int sourceDataVersion) {
        if (itemBytes == null || itemBytes.length == 0) return itemBytes;
        try {
            NbtCompound root = readCompressed(itemBytes);
            int effectiveVersion = sourceDataVersion > 0 ? sourceDataVersion : root.getInt("DataVersion", 1343);
            if (fixItemCompound(root, effectiveVersion)) {
                return writeCompressed(root);
            }
        } catch (Throwable ignored) {
        }
        return itemBytes;
    }

    private static boolean fixItemCompound(NbtCompound itemCompound, int sourceDataVersion) {
        boolean modified = false;
        String itemId = itemCompound.getString("id");

        // AttributeModifiers は DataFixer での変換失敗・消失を避けるため一旦除去し、デシリアライズ後にターゲットバージョン形式で再適用する
        NbtCompound tag = itemCompound.getCompound("tag");
        NbtCompound components = itemCompound.getCompound("components");
        if (tag != null && tag.entries().remove("AttributeModifiers") != null) {
            modified = true;
        }
        if (components != null && components.entries().remove("minecraft:attribute_modifiers") != null) {
            modified = true;
        }

        if (tag == null) return modified;

        NbtCompound blockEntityTag = tag.getCompound("BlockEntityTag");
        if (blockEntityTag != null) {
            String beId = blockEntityTag.getString("id");
            if (beId == null || beId.isEmpty()) {
                String inferred = inferBlockEntityId(itemId, blockEntityTag);
                if (inferred != null) {
                    blockEntityTag.put("id", new NbtString(inferred));
                    modified = true;
                }
            }
            NbtList items = blockEntityTag.getList("Items");
            if (items != null) {
                for (NbtTag elem : items.elements()) {
                    if (elem instanceof NbtCompound && fixItemCompound((NbtCompound) elem, sourceDataVersion)) {
                        modified = true;
                    }
                }
            }
        }

        for (String listKey : Arrays.asList("Items", "ChargedProjectiles")) {
            NbtList list = tag.getList(listKey);
            if (list != null) {
                for (NbtTag elem : list.elements()) {
                    if (elem instanceof NbtCompound && fixItemCompound((NbtCompound) elem, sourceDataVersion)) {
                        modified = true;
                    }
                }
            }
        }
        return modified;
    }

    private static String inferBlockEntityId(String itemId, NbtCompound blockEntityTag) {
        if (itemId != null) {
            String clean = itemId.toLowerCase(Locale.ROOT);
            if (clean.startsWith("minecraft:")) {
                clean = clean.substring("minecraft:".length());
            }
            if (clean.endsWith("shulker_box")) return "minecraft:shulker_box";
            if (clean.endsWith("banner")) return "minecraft:banner";
            if (clean.endsWith("bed")) return "minecraft:bed";
            if (clean.endsWith("sign")) return "minecraft:sign";
            if ("mob_spawner".equals(clean) || "spawner".equals(clean)) return "minecraft:mob_spawner";
            if (clean.contains("command_block")) return "minecraft:command_block";
            return "minecraft:" + clean;
        }
        if (blockEntityTag.getList("Items") != null) {
            return "minecraft:shulker_box";
        }
        return null;
    }

    // ------------------------------------------------------------------
    //  Attribute 変換ヘルパー
    // ------------------------------------------------------------------

    public static String toCanonicalAttribute(String rawName) {
        if (rawName == null || rawName.isEmpty()) return null;
        String trimmed = rawName.trim();
        for (Object[] row : ATTRIBUTE_TABLE) {
            for (int i = 0; i <= 4; i++) {
                String candidate = (String) row[i];
                if (candidate != null && candidate.equalsIgnoreCase(trimmed)) {
                    return (String) row[0];
                }
            }
        }
        // プレフィックスを除去して再照合 (例: "generic.attack_damage", "GENERIC_ATTACK_DAMAGE", "minecraft:generic.maxHealth")
        String norm = trimmed.toLowerCase(Locale.ROOT);
        if (norm.startsWith("minecraft:")) norm = norm.substring("minecraft:".length());
        for (String prefix : Arrays.asList("generic.", "player.", "horse.", "zombie.", "generic_", "player_", "horse_", "zombie_")) {
            if (norm.startsWith(prefix)) {
                norm = norm.substring(prefix.length());
                break;
            }
        }
        for (Object[] row : ATTRIBUTE_TABLE) {
            String canonical = (String) row[0];
            String legacy = (String) row[1];
            if (canonical.equalsIgnoreCase(norm)) return canonical;
            if (legacy != null && legacy.substring(legacy.indexOf('.') + 1).equalsIgnoreCase(norm)) {
                return canonical;
            }
        }
        return null;
    }

    public static String formatAttributeForVersion(String canonicalKey, int targetDataVersion) {
        if (canonicalKey == null) return null;
        for (Object[] row : ATTRIBUTE_TABLE) {
            if (canonicalKey.equals(row[0])) {
                int minVersion = (Integer) row[5];
                if (targetDataVersion < minVersion) {
                    return null;
                }
                if (targetDataVersion < ATTRIBUTE_RENAME_1_16_VERSION) {
                    return (String) row[1];
                }
                if (targetDataVersion < DATA_COMPONENTS_VERSION) {
                    return (String) row[2];
                }
                if (targetDataVersion < ATTRIBUTE_NOPREFIX_1_21_2_VERSION) {
                    return (String) row[3];
                }
                return (String) row[4];
            }
        }
        return null;
    }

    private static int parseOperation(NbtTag opTag) {
        if (opTag instanceof NbtScalar) {
            Object v = ((NbtScalar) opTag).value();
            if (v instanceof Number) {
                int op = ((Number) v).intValue();
                return (op >= 0 && op <= 2) ? op : 0;
            }
        }
        if (opTag instanceof NbtString) {
            String s = ((NbtString) opTag).value().toLowerCase(Locale.ROOT);
            switch (s) {
                case "add_multiplied_base":
                case "multiply_base":
                case "add_scalar":
                case "1":
                    return 1;
                case "add_multiplied_total":
                case "multiply_total":
                case "multiply_scalar_1":
                case "2":
                    return 2;
                default:
                    return 0;
            }
        }
        return 0;
    }

    private static String formatOperationString(int operation) {
        switch (operation) {
            case 1:
                return "add_multiplied_base";
            case 2:
                return "add_multiplied_total";
            default:
                return "add_value";
        }
    }

    private static String mapSlotForLegacy(String slot) {
        if (slot == null || slot.isEmpty() || "any".equals(slot)) return null;
        if ("hand".equals(slot)) return "mainhand";
        return LEGACY_VALID_SLOTS.contains(slot) ? slot : null;
    }

    private static String mapSlotForModern(String slot) {
        if (slot == null || slot.isEmpty() || "any".equals(slot)) return null;
        return MODERN_VALID_SLOTS.contains(slot) ? slot : null;
    }

    private static UUID extractUuid(NbtCompound c) {
        NbtTag intArrTag = c.get("UUID");
        if (intArrTag == null) intArrTag = c.get("uuid");
        if (intArrTag instanceof NbtScalar && ((NbtScalar) intArrTag).value() instanceof int[]) {
            int[] arr = (int[]) ((NbtScalar) intArrTag).value();
            if (arr.length == 4) {
                long most = ((long) arr[0] << 32) | (arr[1] & 0xFFFFFFFFL);
                long least = ((long) arr[2] << 32) | (arr[3] & 0xFFFFFFFFL);
                return new UUID(most, least);
            }
        }
        if (c.get("UUIDMost") instanceof NbtScalar && c.get("UUIDLeast") instanceof NbtScalar) {
            Object m = ((NbtScalar) c.get("UUIDMost")).value();
            Object l = ((NbtScalar) c.get("UUIDLeast")).value();
            if (m instanceof Number && l instanceof Number) {
                return new UUID(((Number) m).longValue(), ((Number) l).longValue());
            }
        }
        return null;
    }

    private static int[] uuidToIntArray(UUID uuid) {
        long most = uuid.getMostSignificantBits();
        long least = uuid.getLeastSignificantBits();
        return new int[]{
                (int) (most >> 32),
                (int) most,
                (int) (least >> 32),
                (int) least
        };
    }

    private static String sanitizeNamespacedId(String raw, UUID fallbackUuid) {
        if (raw == null || raw.isEmpty()) {
            return "minecraft:" + fallbackUuid.toString();
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        String namespace = "minecraft";
        String path = lower;
        int colon = lower.indexOf(':');
        if (colon >= 0) {
            String nsCandidate = lower.substring(0, colon).replaceAll("[^a-z0-9_.-]", "_");
            if (!nsCandidate.isEmpty()) namespace = nsCandidate;
            path = lower.substring(colon + 1);
        }
        path = path.replaceAll("[^a-z0-9_./-]", "_");
        if (path.isEmpty()) {
            path = fallbackUuid.toString();
        }
        return namespace + ":" + path;
    }

    /**
     * バージョン非依存の正規化された AttributeModifier 情報
     */
    public static final class AttributeEntry {
        private final String attribute;
        private final String name;
        private final String id;
        private final double amount;
        private final int operation;
        private final UUID uuid;
        private final String slot;

        public AttributeEntry(String attribute, String name, String id, double amount, int operation, UUID uuid, String slot) {
            this.attribute = attribute;
            this.name = name;
            this.id = id;
            this.amount = amount;
            this.operation = operation;
            this.uuid = uuid;
            this.slot = slot;
        }

        public String attribute() {
            return attribute;
        }

        public String name() {
            return name;
        }

        public String id() {
            return id;
        }

        public double amount() {
            return amount;
        }

        public int operation() {
            return operation;
        }

        public UUID uuid() {
            return uuid;
        }

        public String slot() {
            return slot;
        }
    }

    // ------------------------------------------------------------------
    //  バイナリ入出力実装
    // ------------------------------------------------------------------

    private static NbtCompound readCompoundPayload(DataInput in) throws IOException {
        NbtCompound compound = new NbtCompound();
        while (true) {
            byte type = in.readByte();
            if (type == TAG_END) break;
            String name = in.readUTF();
            compound.put(name, readPayload(in, type));
        }
        return compound;
    }

    private static NbtTag readPayload(DataInput in, byte type) throws IOException {
        switch (type) {
            case TAG_BYTE:
                return new NbtScalar(type, in.readByte());
            case TAG_SHORT:
                return new NbtScalar(type, in.readShort());
            case TAG_INT:
                return new NbtScalar(type, in.readInt());
            case TAG_LONG:
                return new NbtScalar(type, in.readLong());
            case TAG_FLOAT:
                return new NbtScalar(type, in.readFloat());
            case TAG_DOUBLE:
                return new NbtScalar(type, in.readDouble());
            case TAG_BYTE_ARRAY: {
                int len = in.readInt();
                byte[] arr = new byte[len];
                in.readFully(arr);
                return new NbtScalar(type, arr);
            }
            case TAG_STRING:
                return new NbtString(in.readUTF());
            case TAG_LIST: {
                byte elemType = in.readByte();
                int len = in.readInt();
                List<NbtTag> list = new ArrayList<>(Math.max(0, len));
                for (int i = 0; i < len; i++) {
                    list.add(readPayload(in, elemType));
                }
                return new NbtList(elemType, list);
            }
            case TAG_COMPOUND:
                return readCompoundPayload(in);
            case TAG_INT_ARRAY: {
                int len = in.readInt();
                int[] arr = new int[len];
                for (int i = 0; i < len; i++) arr[i] = in.readInt();
                return new NbtScalar(type, arr);
            }
            case TAG_LONG_ARRAY: {
                int len = in.readInt();
                long[] arr = new long[len];
                for (int i = 0; i < len; i++) arr[i] = in.readLong();
                return new NbtScalar(type, arr);
            }
            default:
                throw new IOException("未定義の NBT タグ種別IDです: " + type);
        }
    }

    private static void writeCompoundPayload(DataOutput out, NbtCompound compound) throws IOException {
        for (Map.Entry<String, NbtTag> entry : compound.entries().entrySet()) {
            NbtTag tag = entry.getValue();
            out.writeByte(tag.type());
            out.writeUTF(entry.getKey());
            writePayload(out, tag);
        }
        out.writeByte(TAG_END);
    }

    private static void writePayload(DataOutput out, NbtTag tag) throws IOException {
        switch (tag.type()) {
            case TAG_BYTE:
                out.writeByte((Byte) ((NbtScalar) tag).value);
                break;
            case TAG_SHORT:
                out.writeShort((Short) ((NbtScalar) tag).value);
                break;
            case TAG_INT:
                out.writeInt((Integer) ((NbtScalar) tag).value);
                break;
            case TAG_LONG:
                out.writeLong((Long) ((NbtScalar) tag).value);
                break;
            case TAG_FLOAT:
                out.writeFloat((Float) ((NbtScalar) tag).value);
                break;
            case TAG_DOUBLE:
                out.writeDouble((Double) ((NbtScalar) tag).value);
                break;
            case TAG_BYTE_ARRAY: {
                byte[] arr = (byte[]) ((NbtScalar) tag).value;
                out.writeInt(arr.length);
                out.write(arr);
                break;
            }
            case TAG_STRING:
                out.writeUTF(((NbtString) tag).value);
                break;
            case TAG_LIST: {
                NbtList list = (NbtList) tag;
                byte elemType = list.elements().isEmpty() ? list.elemType : list.elements().get(0).type();
                out.writeByte(elemType);
                out.writeInt(list.elements().size());
                for (NbtTag elem : list.elements()) {
                    writePayload(out, elem);
                }
                break;
            }
            case TAG_COMPOUND:
                writeCompoundPayload(out, (NbtCompound) tag);
                break;
            case TAG_INT_ARRAY: {
                int[] arr = (int[]) ((NbtScalar) tag).value;
                out.writeInt(arr.length);
                for (int v : arr) out.writeInt(v);
                break;
            }
            case TAG_LONG_ARRAY: {
                long[] arr = (long[]) ((NbtScalar) tag).value;
                out.writeInt(arr.length);
                for (long v : arr) out.writeLong(v);
                break;
            }
            default:
                throw new IOException("未定義の NBT タグ種別IDです: " + tag.type());
        }
    }

    // ------------------------------------------------------------------
    //  NBT データ構造
    // ------------------------------------------------------------------

    public interface NbtTag {
        byte type();
    }

    public static final class NbtScalar implements NbtTag {
        private final byte type;
        private final Object value;

        public NbtScalar(byte type, Object value) {
            this.type = type;
            this.value = value;
        }

        @Override
        public byte type() {
            return type;
        }

        public Object value() {
            return value;
        }
    }

    public static final class NbtString implements NbtTag {
        private final String value;

        public NbtString(String value) {
            this.value = value;
        }

        @Override
        public byte type() {
            return TAG_STRING;
        }

        public String value() {
            return value;
        }
    }

    public static final class NbtList implements NbtTag {
        private final byte elemType;
        private final List<NbtTag> elements;

        public NbtList(byte elemType, List<NbtTag> elements) {
            this.elemType = elemType;
            this.elements = elements;
        }

        @Override
        public byte type() {
            return TAG_LIST;
        }

        public List<NbtTag> elements() {
            return elements;
        }
    }

    public static final class NbtCompound implements NbtTag {
        private final Map<String, NbtTag> map = new LinkedHashMap<>();

        @Override
        public byte type() {
            return TAG_COMPOUND;
        }

        public Map<String, NbtTag> entries() {
            return map;
        }

        public boolean isEmpty() {
            return map.isEmpty();
        }

        public NbtTag get(String key) {
            return map.get(key);
        }

        public void put(String key, NbtTag value) {
            map.put(key, value);
        }

        public String getString(String key) {
            NbtTag tag = map.get(key);
            return tag instanceof NbtString ? ((NbtString) tag).value() : null;
        }

        public int getInt(String key, int defaultValue) {
            NbtTag tag = map.get(key);
            if (tag instanceof NbtScalar && ((NbtScalar) tag).value() instanceof Number) {
                return ((Number) ((NbtScalar) tag).value()).intValue();
            }
            return defaultValue;
        }

        public double getDouble(String key, double defaultValue) {
            NbtTag tag = map.get(key);
            if (tag instanceof NbtScalar && ((NbtScalar) tag).value() instanceof Number) {
                return ((Number) ((NbtScalar) tag).value()).doubleValue();
            }
            return defaultValue;
        }

        public NbtCompound getCompound(String key) {
            NbtTag tag = map.get(key);
            return tag instanceof NbtCompound ? (NbtCompound) tag : null;
        }

        public NbtCompound getOrCreateCompound(String key) {
            NbtCompound existing = getCompound(key);
            if (existing == null) {
                existing = new NbtCompound();
                map.put(key, existing);
            }
            return existing;
        }

        public NbtList getList(String key) {
            NbtTag tag = map.get(key);
            return tag instanceof NbtList ? (NbtList) tag : null;
        }
    }
}
