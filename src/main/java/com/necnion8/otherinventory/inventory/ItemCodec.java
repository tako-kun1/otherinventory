package com.necnion8.otherinventory.inventory;

import com.necnion8.otherinventory.database.StoredItem;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.UnsafeValues;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * アイテムとバイト列の相互変換 (1.12.2 〜 最新バージョン対応)。
 * <p>
 * 1 スロットにつき 2 種類のデータを保存する。
 * <ol>
 *   <li><b>元データ</b>: Paper の {@code ItemStack#serializeAsBytes()} と同じ GZIP 圧縮 NBT
 *       ({@code DataVersion} 付き)。NBT を完全に保持し、同じ/新しいバージョンのサーバーで読み込む際に使う。
 *       古いバージョンで保存したデータは Minecraft 本体の DataFixer で自動アップグレードされる。
 *     <ul>
 *       <li>Paper 1.15+ では {@code serializeAsBytes} / {@code deserializeBytes} を呼び出す。</li>
 *       <li>それより古いバージョン (1.12.2〜1.14) では NMS をリフレクションで呼び出して同じ形式で読み書きする。</li>
 *     </ul>
 *   </li>
 *   <li><b>予備データ</b> ({@link NeutralItemFormat}): バージョン非依存の基本情報。
 *       元データが保存元より古いサーバーで読めない場合 (ダウングレード) に使う。</li>
 * </ol>
 */
public final class ItemCodec {

    private static final int DATA_VERSION = resolveDataVersion();
    private static final Backend BACKEND = resolveBackend();

    private static volatile boolean allowDowngrade = true;

    private ItemCodec() {
    }

    /**
     * 設定を反映する
     *
     * @param downgrade      新しいバージョンで保存されたアイテムを予備データから復元するか
     * @param legacyMapping  1.12 向けの旧マテリアル名を予備データに含めるか
     */
    public static void configure(boolean downgrade, boolean legacyMapping) {
        allowDowngrade = downgrade;
        NeutralItemFormat.setLegacyMapping(legacyMapping);
    }

    public static int currentDataVersion() {
        return DATA_VERSION;
    }

    /**
     * {@link #decode(StoredItem, Logger)} をメインスレッド以外から呼び出せるか。
     * <p>
     * Paper 1.15+ の {@code ItemStack#deserializeBytes} はメインスレッド外でも使用できるため true。
     * 1.12.2〜1.14 の NMS リフレクション実装 (DataConverter 等) はスレッド安全性が保証されないため false。
     */
    public static boolean supportsAsyncDecode() {
        return BACKEND instanceof PaperBackend;
    }

    public static boolean isEmpty(ItemStack item) {
        if (item == null || item.getAmount() <= 0) {
            return true;
        }
        Material type = item.getType();
        if (type == null || type == Material.AIR) {
            return true;
        }
        String name = type.name();
        return "CAVE_AIR".equals(name) || "VOID_AIR".equals(name) || "LEGACY_AIR".equals(name);
    }

    public static StoredItem encode(ItemStack item, Logger logger) {
        return encode(item, null, logger);
    }

    public static StoredItem encode(ItemStack item, String serverId, Logger logger) {
        byte[] data;
        try {
            data = BACKEND.serialize(item);
            if (serverId != null && !serverId.trim().isEmpty()) {
                data = NbtCodec.injectServerId(data, serverId, false, DATA_VERSION);
            }
        } catch (Exception e) {
            throw new IllegalStateException("アイテムのシリアライズに失敗しました: " + item, e);
        }
        String fallback = null;
        try {
            fallback = NeutralItemFormat.encode(item, data, logger);
        } catch (Throwable t) {
            logger.log(Level.WARNING,
                    "バージョン間互換用の中間フォーマット (fallback YAML) へのシリアライズに失敗しました (material="
                            + item.getType() + ", localDataVersion=" + DATA_VERSION + ")", t);
        }
        return new StoredItem(DATA_VERSION, data, fallback);
    }

    /**
     * アイテムに記録されている投入サーバー ID を取得する (未記録の場合は null)
     */
    public static String getServerId(ItemStack item) {
        if (isEmpty(item)) return null;
        byte[] raw = serializeRaw(item);
        return NbtCodec.extractServerId(raw);
    }

    /**
     * アイテムが最初に OtherInventory に投入されたサーバー ID を取得する (未記録の場合は null)
     */
    public static String getOriginServerId(ItemStack item) {
        if (isEmpty(item)) return null;
        byte[] raw = serializeRaw(item);
        return NbtCodec.extractOriginServerId(raw);
    }

    /**
     * アイテム (およびコンテナ内部のすべてのアイテム) の NBT に投入サーバー ID を書き込んだ ItemStack を返す
     *
     * @param item      対象アイテム
     * @param serverId  書き込むサーバー ID
     * @param overwrite 既に別サーバーの ID が記録されている場合に更新するか (更新時も初回サーバー ID は origin として保持)
     */
    public static ItemStack applyServerId(ItemStack item, String serverId, boolean overwrite) {
        if (isEmpty(item) || serverId == null || serverId.trim().isEmpty()) {
            return item;
        }
        try {
            byte[] raw = serializeRaw(item);
            if (raw == null) return item;
            byte[] injected = NbtCodec.injectServerId(raw, serverId, overwrite, DATA_VERSION);
            if (injected == raw) return item;
            ItemStack updated = deserializeRaw(injected);
            return !isEmpty(updated) ? updated : item;
        } catch (Throwable ignored) {
            return item;
        }
    }

    /**
     * アイテムおよびコンテナ内部に含まれるすべての NBT アイテム ID を抽出する
     */
    public static java.util.List<String> extractAllItemIds(ItemStack item) {
        if (isEmpty(item)) return java.util.Collections.emptyList();
        byte[] raw = serializeRaw(item);
        return NbtCodec.extractAllItemIds(raw);
    }

    static byte[] serializeRaw(ItemStack item) {
        try {
            return BACKEND.serialize(item);
        } catch (Throwable t) {
            return null;
        }
    }

    static ItemStack deserializeRaw(byte[] data) throws Exception {
        return BACKEND.deserialize(data);
    }

    /**
     * @return 復元したアイテム。このサーバーで読み込めない場合は null
     */
    public static ItemStack decode(StoredItem stored, Logger logger) {
        if (stored.dataVersion() <= DATA_VERSION) {
            try {
                byte[] bytes = stored.data();
                java.util.List<NbtCodec.AttributeEntry> upgradeAttrs = java.util.Collections.emptyList();
                String srcServerId = NbtCodec.extractServerId(bytes);
                String srcOriginServerId = NbtCodec.extractOriginServerId(bytes);
                if (stored.dataVersion() < DATA_VERSION) {
                    // DataFixer での AttributeModifiers 変換エラーや属性消失を防ぐため、アップグレード前に抽出・分離する
                    upgradeAttrs = NbtCodec.extractAttributes(bytes);
                    bytes = NbtCodec.normalizeBeforeUpgrade(bytes, stored.dataVersion());
                }
                ItemStack item = BACKEND.deserialize(bytes);
                if (!isEmpty(item)) {
                    if (stored.dataVersion() < DATA_VERSION) {
                        if (stored.fallback() != null) {
                            // コンテナ内部のアイテムも個別にトップレベル ItemStack としてアップグレードして適用する
                            NeutralItemFormat.applyNestedItemsFromText(item, stored.fallback(), logger);
                        }
                        if (!upgradeAttrs.isEmpty()) {
                            item = NeutralItemFormat.applyAttributesToItem(item, upgradeAttrs, logger);
                        }
                        if (srcServerId != null && !srcServerId.isEmpty()) {
                            byte[] currentRaw = serializeRaw(item);
                            if (currentRaw != null) {
                                byte[] withServer = NbtCodec.injectServerId(
                                        currentRaw, srcServerId, srcOriginServerId, false, DATA_VERSION);
                                if (withServer != currentRaw) {
                                    ItemStack restored = deserializeRaw(withServer);
                                    if (!isEmpty(restored)) {
                                        item = restored;
                                    }
                                }
                            }
                        }
                    }
                    return item;
                }
            } catch (Throwable t) {
                logger.log(Level.WARNING,
                        "ネイティブ NBT デシリアライズ (DataFixer アップグレード: srcDataVersion=" + stored.dataVersion()
                                + " -> localDataVersion=" + DATA_VERSION
                                + ") に失敗したため、バージョン非依存の中間フォーマット (fallback YAML + 元 NBT 解析) からの再構築へフォールバックします", t);
            }
            return NeutralItemFormat.decode(stored.fallback(), stored.data(), logger);
        }
        // 新しいバージョンで保存されたアイテム → 中間フォーマット + 元 NBT 解析から再構築 (コンテナ・Attribute・カスタム NBT 含む)
        if (allowDowngrade) {
            return NeutralItemFormat.decode(stored.fallback(), stored.data(), logger);
        }
        return null;
    }

    // ------------------------------------------------------------------
    //  データバージョン判定
    // ------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private static int resolveDataVersion() {
        try {
            Method method = UnsafeValues.class.getMethod("getDataVersion");
            return (Integer) method.invoke(Bukkit.getUnsafe());
        } catch (Throwable ignored) {
            // 1.12.2 には UnsafeValues#getDataVersion が無い
        }
        String v = Bukkit.getBukkitVersion();
        if (v.startsWith("1.14.4")) return 1976;
        if (v.startsWith("1.14.3")) return 1968;
        if (v.startsWith("1.14.2")) return 1963;
        if (v.startsWith("1.14.1")) return 1957;
        if (v.startsWith("1.14")) return 1952;
        if (v.startsWith("1.13.2")) return 1631;
        if (v.startsWith("1.13.1")) return 1628;
        if (v.startsWith("1.13")) return 1519;
        if (v.startsWith("1.12.2")) return 1343;
        if (v.startsWith("1.12.1")) return 1241;
        if (v.startsWith("1.12")) return 1139;
        return 1343;
    }

    // ------------------------------------------------------------------
    //  バックエンド選択
    // ------------------------------------------------------------------

    private interface Backend {
        byte[] serialize(ItemStack item) throws Exception;

        ItemStack deserialize(byte[] data) throws Exception;
    }

    private static Backend resolveBackend() {
        try {
            Method serialize = ItemStack.class.getMethod("serializeAsBytes");
            Method deserialize = ItemStack.class.getMethod("deserializeBytes", byte[].class);
            return new PaperBackend(serialize, deserialize);
        } catch (NoSuchMethodException ignored) {
            return new LegacyNmsBackend();
        }
    }

    /**
     * Paper 1.15+ の ItemStack#serializeAsBytes / deserializeBytes
     */
    private static final class PaperBackend implements Backend {

        private final Method serialize;
        private final Method deserialize;

        PaperBackend(Method serialize, Method deserialize) {
            this.serialize = serialize;
            this.deserialize = deserialize;
        }

        @Override
        public byte[] serialize(ItemStack item) throws Exception {
            return (byte[]) serialize.invoke(item);
        }

        @Override
        public ItemStack deserialize(byte[] data) throws Exception {
            return (ItemStack) deserialize.invoke(null, (Object) data);
        }
    }

    /**
     * 1.12.2〜1.14 向け NMS リフレクション実装。
     * Paper の serializeAsBytes と同じ GZIP 圧縮 NBT 形式で入出力する。
     */
    private static final class LegacyNmsBackend implements Backend {

        private final Constructor<?> nbtTagCompoundConstructor;
        private final Method nbtSetInt;
        private final Method nbtGetInt;
        private final Method nbtHasKeyOfType;
        private final Method nbtReadCompressed;
        private final Method nbtWriteCompressed;
        private final Method asNMSCopy;
        private final Method asCraftMirror;
        private final Method nmsSave;
        private final Constructor<?> nmsItemConstructor;
        private final Method nmsLoadStatic;
        private final LegacyUpgrader upgrader;

        LegacyNmsBackend() {
            try {
                String craftPkg = Bukkit.getServer().getClass().getPackage().getName();
                String version = craftPkg.substring(craftPkg.lastIndexOf('.') + 1);
                String nmsPkg = "net.minecraft.server." + version + ".";

                Class<?> nbtCompoundClass = Class.forName(nmsPkg + "NBTTagCompound");
                Class<?> nbtIoClass = Class.forName(nmsPkg + "NBTCompressedStreamTools");
                Class<?> nmsItemClass = Class.forName(nmsPkg + "ItemStack");
                Class<?> craftItemClass = Class.forName(craftPkg + ".inventory.CraftItemStack");

                this.nbtTagCompoundConstructor = nbtCompoundClass.getConstructor();
                this.nbtSetInt = nbtCompoundClass.getMethod("setInt", String.class, int.class);
                this.nbtGetInt = nbtCompoundClass.getMethod("getInt", String.class);
                this.nbtHasKeyOfType = nbtCompoundClass.getMethod("hasKeyOfType", String.class, int.class);
                this.nbtReadCompressed = nbtIoClass.getMethod("a", InputStream.class);
                this.nbtWriteCompressed = nbtIoClass.getMethod("a", nbtCompoundClass, OutputStream.class);

                this.asNMSCopy = craftItemClass.getMethod("asNMSCopy", ItemStack.class);
                // asBukkitCopy は ItemMeta へ変換する過程で一部の NBT が失われるため、NMS アイテムをそのまま包む asCraftMirror を使う
                this.asCraftMirror = craftItemClass.getMethod("asCraftMirror", nmsItemClass);
                this.nmsSave = nmsItemClass.getMethod("save", nbtCompoundClass);

                // 1.12 は new ItemStack(NBTTagCompound)、1.13+ は ItemStack.a(NBTTagCompound)
                Constructor<?> ctor = null;
                Method factory = null;
                try {
                    ctor = nmsItemClass.getConstructor(nbtCompoundClass);
                } catch (NoSuchMethodException e) {
                    factory = nmsItemClass.getMethod("a", nbtCompoundClass);
                }
                this.nmsItemConstructor = ctor;
                this.nmsLoadStatic = factory;
                this.upgrader = createUpgrader(nmsPkg, nbtCompoundClass);
            } catch (Exception e) {
                throw new IllegalStateException("NMS ItemStack シリアライザの初期化に失敗しました", e);
            }
        }

        @Override
        public byte[] serialize(ItemStack item) throws Exception {
            Object nmsItem = asNMSCopy.invoke(null, item);
            Object tag = nbtTagCompoundConstructor.newInstance();
            nmsSave.invoke(nmsItem, tag);
            nbtSetInt.invoke(tag, "DataVersion", DATA_VERSION);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            nbtWriteCompressed.invoke(null, tag, out);
            return out.toByteArray();
        }

        @Override
        public ItemStack deserialize(byte[] data) throws Exception {
            Object tag = nbtReadCompressed.invoke(null, new ByteArrayInputStream(data));
            int version = ((Boolean) nbtHasKeyOfType.invoke(tag, "DataVersion", 99))
                    ? (Integer) nbtGetInt.invoke(tag, "DataVersion")
                    : 1343;
            if (version < DATA_VERSION && upgrader != null) {
                tag = upgrader.upgrade(tag, version);
            }
            Object nmsItem = nmsItemConstructor != null
                    ? nmsItemConstructor.newInstance(tag)
                    : nmsLoadStatic.invoke(null, tag);
            return (ItemStack) asCraftMirror.invoke(null, nmsItem);
        }

        private static LegacyUpgrader createUpgrader(String nmsPkg, Class<?> nbtCompoundClass) {
            // 1.12: DataConverterManager#a(DataConverterTypes, NBTTagCompound, int)
            try {
                Class<?> registryClass = Class.forName(nmsPkg + "DataConverterRegistry");
                Class<?> managerClass = Class.forName(nmsPkg + "DataConverterManager");
                Class<?> typeInterface = Class.forName(nmsPkg + "DataConverterType");
                Class<?> typesClass = Class.forName(nmsPkg + "DataConverterTypes");
                Object manager = registryClass.getMethod("a").invoke(null);
                Object itemType = typesClass.getField("ITEM_INSTANCE").get(null);
                Method convert = managerClass.getMethod("a", typeInterface, nbtCompoundClass, int.class);
                return (tag, version) -> convert.invoke(manager, itemType, tag, version);
            } catch (Throwable ignored) {
            }
            // 1.13〜1.14: GameProfileSerializer.a(DataFixer, DataFixTypes.ITEM_INSTANCE, NBTTagCompound, int)
            try {
                Class<?> mcServerClass = Class.forName(nmsPkg + "MinecraftServer");
                Object server = mcServerClass.getMethod("getServer").invoke(null);
                Method getFixer = null;
                for (Method m : mcServerClass.getMethods()) {
                    if (m.getParameterCount() == 0 && m.getReturnType().getSimpleName().equals("DataFixer")) {
                        getFixer = m;
                        break;
                    }
                }
                if (getFixer != null) {
                    Object fixer = getFixer.invoke(server);
                    Class<?> fixTypesClass = Class.forName(nmsPkg + "DataFixTypes");
                    Object itemType = fixTypesClass.getField("ITEM_INSTANCE").get(null);
                    Class<?> serializerClass = Class.forName(nmsPkg + "GameProfileSerializer");
                    Method update = serializerClass.getMethod("a",
                            getFixer.getReturnType(), fixTypesClass, nbtCompoundClass, int.class);
                    return (tag, version) -> update.invoke(null, fixer, itemType, tag, version);
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        private interface LegacyUpgrader {
            Object upgrade(Object tag, int version) throws Exception;
        }
    }
}
