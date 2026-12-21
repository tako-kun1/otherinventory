package com.necnion8.otherinventory.listener;

import com.necnion8.otherinventory.OtherInventoryPlugin;
import com.necnion8.otherinventory.inventory.InventorySession;
import com.necnion8.otherinventory.inventory.ItemCodec;
import com.necnion8.otherinventory.inventory.OIHolder;
import org.bukkit.Bukkit;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * 共有インベントリ GUI の操作を制御する。
 * <p>
 * ※ InventoryView は 1.21 でクラスからインターフェースに変更されたため、
 * 複数バージョン対応のため InventoryView のメソッドは使用しない。
 */
public final class InventoryListener implements Listener {

    private final OtherInventoryPlugin plugin;

    public InventoryListener(OtherInventoryPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.LOW)
    @SuppressWarnings("deprecation")
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getInventory();
        if (!(top.getHolder() instanceof OIHolder)) return;
        OIHolder holder = (OIHolder) top.getHolder();

        InventorySession session = holder.session();
        if (session.isClosed() || plugin.sessionManager().isShuttingDown()) {
            event.setCancelled(true);
            return;
        }

        int rawSlot = event.getRawSlot();
        if (!holder.isEditable()) {
            handleReadonlyClick(event, top, holder, session, rawSlot);
            return;
        }

        // 直前の操作までに配置されたアイテムにサーバー ID が付与されていることを保証する
        session.tagPlacedItems(true);

        if (rawSlot >= 0 && rawSlot < top.getSize()) {
            // 上側 (共有インベントリ) のクリック
            if (holder.isControlSlot(rawSlot)) {
                event.setCancelled(true);
                int target = holder.navigationTarget(rawSlot);
                if (target >= 0 && event.getWhoClicked() instanceof Player) {
                    plugin.sessionManager().switchPage((Player) event.getWhoClicked(), session, target, true);
                }
                return;
            }

            // 上側でのダブルクリック (COLLECT_TO_CURSOR) 対策
            if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
                if (plugin.guiItems().isControlItem(event.getCursor())) {
                    event.setCancelled(true);
                    return;
                }
                collectMatchingFromTop(event, top, holder, session);
                schedulePostEditSync(session);
                return;
            }

            // 1. 禁止アイテムの投入チェック (カーソルからの配置 / 入れ替え)
            ItemStack cursor = event.getCursor();
            if (isCursorPlaceOrSwap(event.getAction()) && !ItemCodec.isEmpty(cursor)) {
                if (plugin.settings().isDisabledItem(cursor)) {
                    event.setCancelled(true);
                    sendDisabledMessage(event.getWhoClicked());
                    return;
                }
            }

            // 2. 禁止アイテムの投入チェック (数字キー 1〜9 またはオフハンドキー F による入れ替え)
            if (isHotbarOrOffhandSwap(event)) {
                ItemStack hotbarItem = getHotbarOrOffhandItem(event);
                if (!ItemCodec.isEmpty(hotbarItem) && plugin.settings().isDisabledItem(hotbarItem)) {
                    event.setCancelled(true);
                    sendDisabledMessage(event.getWhoClicked());
                    return;
                }
            }

            // 3. 既に共有インベントリ内にあるサーバー ID 付きアイテムへの、未タグ同種アイテムの重ね置き合流
            ItemStack slotItem = event.getCurrentItem();
            if (!ItemCodec.isEmpty(slotItem) && !ItemCodec.isEmpty(cursor)
                    && (event.getClick() == ClickType.LEFT || event.getClick() == ClickType.RIGHT)
                    && !slotItem.isSimilar(cursor)) {
                ItemStack taggedCursor = ItemCodec.applyServerId(cursor.clone(), session.serverId(), true);
                if (slotItem.isSimilar(taggedCursor)) {
                    event.setCancelled(true);
                    int maxStack = slotItem.getMaxStackSize();
                    int currentAmount = slotItem.getAmount();
                    if (currentAmount < maxStack) {
                        int add = event.getClick() == ClickType.RIGHT
                                ? 1
                                : Math.min(maxStack - currentAmount, cursor.getAmount());
                        if (add > 0) {
                            slotItem.setAmount(currentAmount + add);
                            top.setItem(rawSlot, slotItem);
                            int remaining = cursor.getAmount() - add;
                            event.setCursor(remaining > 0 ? withAmount(cursor, remaining) : null);
                            session.syncReadonlyPages();
                        }
                    }
                    return;
                }
            }

            schedulePostEditSync(session);
            return;
        }

        // 下側 (プレイヤーインベントリ) のクリック
        if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
            if (plugin.guiItems().isControlItem(event.getCursor())) {
                event.setCancelled(true);
                return;
            }
            // 未タグのアイテムをカーソルに持ってダブルクリックした際、共有インベントリ内の同種アイテムも回収できるようにする
            collectMatchingFromTop(event, top, holder, session);
            schedulePostEditSync(session);
            return;
        }

        if (event.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            ItemStack current = event.getCurrentItem();
            if (!ItemCodec.isEmpty(current)) {
                if (plugin.settings().isDisabledItem(current)) {
                    event.setCancelled(true);
                    sendDisabledMessage(event.getWhoClicked());
                    return;
                }
                // サーバー ID を付与した上で共有インベントリの保管スロットへ移動・スタック合流する
                event.setCancelled(true);
                ItemStack remainder = moveItemToStorage(top, holder, session, current);
                event.setCurrentItem(remainder);
                session.syncReadonlyPages();
            }
        }
    }

    private void handleReadonlyClick(InventoryClickEvent event, Inventory top, OIHolder holder,
                                     InventorySession session, int rawSlot) {
        if (rawSlot >= 0 && rawSlot < top.getSize()) {
            event.setCancelled(true);
            if (holder.isControlSlot(rawSlot)) {
                int target = holder.navigationTarget(rawSlot);
                if (target >= 0 && event.getWhoClicked() instanceof Player) {
                    plugin.sessionManager().switchPage((Player) event.getWhoClicked(), session, target, false);
                }
                return;
            }
            if (isMeaningfulStorageInteraction(event)) {
                sendReadonlyMessage(event.getWhoClicked(), session);
            }
            return;
        }

        InventoryAction action = event.getAction();
        if (action == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            event.setCancelled(true);
            if (!ItemCodec.isEmpty(event.getCurrentItem())) {
                sendReadonlyMessage(event.getWhoClicked(), session);
            }
            return;
        }
        if (action == InventoryAction.COLLECT_TO_CURSOR) {
            event.setCancelled(true);
            ItemStack cursor = event.getCursor();
            if (!plugin.guiItems().isControlItem(cursor) && hasSimilarInTopStorage(top, holder, session, cursor)) {
                sendReadonlyMessage(event.getWhoClicked(), session);
            }
            return;
        }
        if (action == InventoryAction.UNKNOWN) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getInventory();
        if (!(top.getHolder() instanceof OIHolder)) return;
        OIHolder holder = (OIHolder) top.getHolder();
        InventorySession session = holder.session();

        if (session.isClosed() || plugin.sessionManager().isShuttingDown()) {
            event.setCancelled(true);
            return;
        }
        boolean touchesTopStorage = false;
        boolean touchesTopControl = false;
        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot >= 0 && rawSlot < top.getSize()) {
                if (holder.isControlSlot(rawSlot)) {
                    touchesTopControl = true;
                } else {
                    touchesTopStorage = true;
                }
            }
        }
        if (!holder.isEditable()) {
            if (touchesTopStorage || touchesTopControl) {
                event.setCancelled(true);
                if (touchesTopStorage) {
                    sendReadonlyMessage(event.getWhoClicked(), session);
                }
            }
            return;
        }
        if (touchesTopControl) {
            event.setCancelled(true);
            return;
        }
        if (touchesTopStorage) {
            if (plugin.settings().isDisabledItem(event.getOldCursor())) {
                event.setCancelled(true);
                sendDisabledMessage(event.getWhoClicked());
                return;
            }
            schedulePostEditSync(session);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof OIHolder) {
            OIHolder holder = (OIHolder) event.getInventory().getHolder();
            InventorySession session = holder.session();
            if (holder.isEditable()) {
                session.tagPlacedItems();
                session.syncReadonlyPages();
            }
            plugin.sessionManager().onInventoryClosed(session);
        }
    }

    private void schedulePostEditSync(InventorySession session) {
        if (session.isClosed() || plugin.sessionManager().isShuttingDown() || !plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!session.isClosed()) {
                    session.tagPlacedItems(true);
                    session.syncReadonlyPages();
                }
            });
        } catch (IllegalStateException ignored) {
        }
    }

    private void sendDisabledMessage(HumanEntity entity) {
        if (entity instanceof Player) {
            plugin.messages().send((Player) entity, "disabled-item");
        }
    }

    private void sendReadonlyMessage(HumanEntity entity, InventorySession session) {
        if (entity instanceof Player) {
            plugin.messages().send((Player) entity, "readonly", "player", session.ownerName());
        }
    }

    private static boolean isMeaningfulStorageInteraction(InventoryClickEvent event) {
        if (event.getAction() != InventoryAction.NOTHING) {
            return true;
        }
        if (!ItemCodec.isEmpty(event.getCurrentItem()) || !ItemCodec.isEmpty(event.getCursor())) {
            return true;
        }
        if (isHotbarOrOffhandSwap(event)) {
            return !ItemCodec.isEmpty(getHotbarOrOffhandItem(event));
        }
        return false;
    }

    private static boolean hasSimilarInTopStorage(Inventory top, OIHolder holder,
                                                  InventorySession session, ItemStack cursor) {
        if (ItemCodec.isEmpty(cursor)) return false;
        int storageCount = session.layout().storageCount(holder.page());
        ItemStack taggedCursor = ItemCodec.applyServerId(cursor.clone(), session.serverId(), false);
        for (int slot = 0; slot < storageCount; slot++) {
            if (holder.isControlSlot(slot)) continue;
            ItemStack slotItem = top.getItem(slot);
            if (ItemCodec.isEmpty(slotItem)) continue;
            if (slotItem.isSimilar(cursor) || slotItem.isSimilar(taggedCursor)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCursorPlaceOrSwap(InventoryAction action) {
        if (action == null) return false;
        switch (action) {
            case PLACE_ALL:
            case PLACE_ONE:
            case PLACE_SOME:
            case SWAP_WITH_CURSOR:
                return true;
            default:
                return false;
        }
    }

    private static boolean isHotbarOrOffhandSwap(InventoryClickEvent event) {
        InventoryAction action = event.getAction();
        if (action == InventoryAction.HOTBAR_SWAP || action == InventoryAction.HOTBAR_MOVE_AND_READD) {
            return true;
        }
        ClickType click = event.getClick();
        return click != null && ("SWAP_OFFHAND".equals(click.name()) || click == ClickType.NUMBER_KEY);
    }

    private static ItemStack getHotbarOrOffhandItem(InventoryClickEvent event) {
        HumanEntity who = event.getWhoClicked();
        ClickType click = event.getClick();
        if (click != null && "SWAP_OFFHAND".equals(click.name())) {
            return who.getInventory().getItemInOffHand();
        }
        int button = event.getHotbarButton();
        if (button == -1) {
            return who.getInventory().getItemInOffHand();
        }
        if (button >= 0 && button < 9) {
            return who.getInventory().getItem(button);
        }
        return null;
    }

    /**
     * 下部インベントリからシフトクリックされたアイテムに serverId を付与し、
     * 上部共有インベントリの保管スロットへ合流・配置する。
     *
     * @return 入りきらなかった残りのアイテム (すべて入った場合は null)
     */
    private static ItemStack moveItemToStorage(Inventory top, OIHolder holder, InventorySession session, ItemStack source) {
        int remaining = source.getAmount();
        ItemStack tagged = ItemCodec.applyServerId(source.clone(), session.serverId(), true);
        int maxStack = tagged.getMaxStackSize();
        int storageCount = session.layout().storageCount(holder.page());

        // 1. 既存の同種スタックに合流
        if (maxStack > 1) {
            for (int slot = 0; slot < storageCount && remaining > 0; slot++) {
                if (holder.isControlSlot(slot)) continue;
                ItemStack existing = top.getItem(slot);
                if (ItemCodec.isEmpty(existing)) continue;
                if (existing.isSimilar(tagged) && existing.getAmount() < maxStack) {
                    int space = maxStack - existing.getAmount();
                    int transfer = Math.min(space, remaining);
                    existing.setAmount(existing.getAmount() + transfer);
                    top.setItem(slot, existing);
                    remaining -= transfer;
                }
            }
        }

        // 2. 空きスロットに配置
        for (int slot = 0; slot < storageCount && remaining > 0; slot++) {
            if (holder.isControlSlot(slot)) continue;
            ItemStack existing = top.getItem(slot);
            if (ItemCodec.isEmpty(existing)) {
                int transfer = Math.min(maxStack, remaining);
                ItemStack toPlace = tagged.clone();
                toPlace.setAmount(transfer);
                top.setItem(slot, toPlace);
                remaining -= transfer;
            }
        }

        if (remaining <= 0) {
            return null;
        }
        if (remaining == source.getAmount()) {
            return source;
        }
        return withAmount(source, remaining);
    }

    @SuppressWarnings("deprecation")
    private static void collectMatchingFromTop(InventoryClickEvent event, Inventory top,
                                               OIHolder holder, InventorySession session) {
        ItemStack cursor = event.getCursor();
        if (ItemCodec.isEmpty(cursor)) return;
        int maxStack = cursor.getMaxStackSize();
        if (cursor.getAmount() >= maxStack) return;

        // カーソルのアイテムにまだ serverId が付いていない場合、serverId 付きの上部アイテムとも合流できるよう補助する
        String cursorServer = ItemCodec.getServerId(cursor);
        if (cursorServer != null) return; // 既にタグ付きならバニラ標準の COLLECT_TO_CURSOR で回収される

        ItemStack taggedCursor = ItemCodec.applyServerId(cursor.clone(), session.serverId(), false);
        int storageCount = session.layout().storageCount(holder.page());
        int currentAmount = cursor.getAmount();
        boolean collected = false;

        for (int slot = 0; slot < storageCount && currentAmount < maxStack; slot++) {
            if (holder.isControlSlot(slot)) continue;
            ItemStack slotItem = top.getItem(slot);
            if (ItemCodec.isEmpty(slotItem)) continue;
            if (slotItem.isSimilar(taggedCursor)) {
                int take = Math.min(maxStack - currentAmount, slotItem.getAmount());
                currentAmount += take;
                int left = slotItem.getAmount() - take;
                top.setItem(slot, left > 0 ? withAmount(slotItem, left) : null);
                collected = true;
            }
        }

        if (collected) {
            taggedCursor.setAmount(currentAmount);
            event.setCursor(taggedCursor);
        }
    }

    private static ItemStack withAmount(ItemStack item, int amount) {
        ItemStack copy = item.clone();
        copy.setAmount(amount);
        return copy;
    }
}
