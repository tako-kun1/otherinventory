package com.necnion8.otherinventory.inventory;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/**
 * OtherInventory の GUI ページを識別するためのホルダー
 */
public final class OIHolder implements InventoryHolder {

    private final InventorySession session;
    private final int page;
    private final boolean editable;
    private Inventory inventory;

    OIHolder(InventorySession session, int page) {
        this(session, page, true);
    }

    OIHolder(InventorySession session, int page, boolean editable) {
        this.session = session;
        this.page = page;
        this.editable = editable;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    public InventorySession session() {
        return session;
    }

    public int page() {
        return page;
    }

    /**
     * この GUI が編集可能モードか (false の場合は閲覧専用)
     */
    public boolean isEditable() {
        return editable;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    /**
     * プレイヤーが操作できないスロット (枠・ボタン・読み込めないアイテム) か
     */
    public boolean isControlSlot(int slot) {
        return session.isControlSlot(page, slot);
    }

    /**
     * ページ切り替えボタンの場合、移動先のページ番号 (0 始まり) を返す。ボタンでなければ -1
     */
    public int navigationTarget(int slot) {
        PageLayout layout = session.layout();
        if (!layout.navigation()) {
            return -1;
        }
        if (slot == layout.previousButtonSlot() && page > 0) {
            return page - 1;
        }
        if (slot == layout.nextButtonSlot() && page < layout.pages() - 1) {
            return page + 1;
        }
        return -1;
    }
}
