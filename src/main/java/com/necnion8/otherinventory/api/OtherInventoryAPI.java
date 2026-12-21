package com.necnion8.otherinventory.api;

import com.necnion8.otherinventory.OtherInventoryPlugin;
import com.necnion8.otherinventory.config.PluginSettings;
import com.necnion8.otherinventory.inventory.ItemCodec;
import com.necnion8.otherinventory.inventory.NbtCodec;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * 外部プラグインから OtherInventory の機能 (アイテムの投入サーバー特定・投入制限判定等) にアクセスするための公開 API。
 * <p>
 * アイテム本体へのサーバー ID 記録には、1.12.2〜1.20.4 の {@code tag.PublicBukkitValues} および
 * 1.20.5+ の {@code components."minecraft:custom_data".PublicBukkitValues} 内の
 * {@link #NBT_KEY_SERVER_ID} ({@code "otherinventory:server"}) と
 * {@link #NBT_KEY_ORIGIN_SERVER_ID} ({@code "otherinventory:origin_server"}) を使用します。
 * そのため、OtherInventory から取り出された後のアイテムに対しても、本クラスのメソッド (または 1.14+ の
 * {@code PersistentDataContainer}) からサーバー ID を取得できます。
 */
public final class OtherInventoryAPI {

    /** 直近で OtherInventory に投入されたサーバー ID の NBT / PersistentDataContainer キー */
    public static final String NBT_KEY_SERVER_ID = NbtCodec.KEY_SERVER_ID;
    /** 最初に OtherInventory に投入されたサーバー ID の NBT / PersistentDataContainer キー */
    public static final String NBT_KEY_ORIGIN_SERVER_ID = NbtCodec.KEY_ORIGIN_SERVER_ID;

    private OtherInventoryAPI() {
    }

    /**
     * このサーバー自身の {@code server-id} を返す。プラグインが無効な場合は null を返す。
     */
    public static String getCurrentServerId() {
        OtherInventoryPlugin plugin = OtherInventoryPlugin.getInstance();
        return plugin != null ? plugin.serverId() : null;
    }

    /**
     * 指定されたアイテムに OtherInventory の投入サーバー ID が記録されているか判定する。
     */
    public static boolean hasServerId(ItemStack item) {
        return getServerId(item) != null;
    }

    /**
     * 指定されたアイテムが OtherInventory に投入されたサーバー ID を返す。
     * 記録されていない場合や空アイテムの場合は null を返す。
     */
    public static String getServerId(ItemStack item) {
        return ItemCodec.getServerId(item);
    }

    /**
     * 指定されたアイテムが最初に OtherInventory に投入されたサーバー ID を返す。
     * 複数サーバーで再投入されていない場合は {@link #getServerId(ItemStack)} と同じ値を返し、未記録の場合は null を返す。
     */
    public static String getOriginServerId(ItemStack item) {
        return ItemCodec.getOriginServerId(item);
    }

    /**
     * 指定されたアイテム (およびコンテナ内部のアイテム) にサーバー ID を書き込んだ新しい {@link ItemStack} を返す。
     * 既に別サーバーの ID が記録されている場合は、初回サーバー ID を保持したまま更新する。
     */
    public static ItemStack setServerId(ItemStack item, String serverId) {
        return ItemCodec.applyServerId(item, serverId, true);
    }

    /**
     * 指定されたアイテム (およびコンテナ内部のアイテム) にサーバー ID を書き込んだ新しい {@link ItemStack} を返す。
     *
     * @param item      対象アイテム
     * @param serverId  書き込むサーバー ID
     * @param overwrite 既に別サーバーの ID が記録されている場合に上書きするか
     */
    public static ItemStack setServerId(ItemStack item, String serverId, boolean overwrite) {
        return ItemCodec.applyServerId(item, serverId, overwrite);
    }

    /**
     * このサーバーの設定 ({@code inventory.disabled-items}) により、指定されたアイテム (またはコンテナ内部のアイテム) が
     * OtherInventory への投入を禁止されているか判定する。
     */
    public static boolean isDisabledItem(ItemStack item) {
        OtherInventoryPlugin plugin = OtherInventoryPlugin.getInstance();
        if (plugin == null) return false;
        PluginSettings settings = plugin.settings();
        return settings != null && settings.isDisabledItem(item);
    }

    /**
     * このサーバーの設定 ({@code inventory.disabled-items}) により、指定されたマテリアルが
     * OtherInventory への投入を禁止されているか判定する。
     */
    public static boolean isDisabledMaterial(Material material) {
        OtherInventoryPlugin plugin = OtherInventoryPlugin.getInstance();
        if (plugin == null) return false;
        PluginSettings settings = plugin.settings();
        return settings != null && settings.isDisabledMaterial(material);
    }
}
