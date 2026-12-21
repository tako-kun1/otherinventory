package com.necnion8.otherinventory.inventory;

import com.necnion8.otherinventory.config.Messages;
import com.necnion8.otherinventory.database.StoredItem;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 1 プレイヤー分の共有インベントリを、このサーバー上で開いている間の状態。
 * 同じサーバー内で複数人 (本人と管理者など) が同時に開いた場合は同じ Inventory を共有する。
 * <p>
 * メインスレッドからのみ操作すること。
 */
public final class InventorySession {

    private final UUID owner;
    private final String ownerName;
    private final PageLayout layout;
    private final GuiItems guiItems;
    private final String readonlyTitle;
    private final String readonlyTitlePaged;
    private final List<Inventory> pages = new ArrayList<>();
    /** 閲覧専用モード用のミラーページ (遅延初期化) */
    private List<Inventory> readonlyPages;
    /** このサーバーで読み込めないアイテム (全体スロット番号 → 元データ) */
    private final Map<Integer, StoredItem> unreadable = new HashMap<>();
    /** 読み込めないアイテムが置かれているスロット (全体スロット番号) */
    private final Set<Integer> lockedSlots = new HashSet<>();
    /** 読み込んだアイテムの元データ (全体スロット番号 → 元データと読み込み時のアイテム) */
    private final Map<Integer, Original> originals = new HashMap<>();
    /** 元アイテムの種類別索引 (種類 → 全体スロット番号)。移動したアイテムを探す際の比較回数を減らす */
    private final Map<org.bukkit.Material, List<Integer>> originalsByType = new HashMap<>();
    /**
     * サーバー ID の付与が不要と確認済みのアイテム (全体スロット番号 → 確認時のアイテム)。
     * 同じアイテムのままであれば、クリックのたびに NBT を変換し直さないためのキャッシュ。
     */
    private final Map<Integer, ItemStack> tagVerified = new HashMap<>();
    /** シリアライズ結果のキャッシュ (全体スロット番号 → 変換時のアイテムと結果)。自動保存時の再変換を避ける */
    private final Map<Integer, Encoded> encodeCache = new HashMap<>();
    private final String serverId;
    private final Logger logger;

    /** 最後に保存を依頼した時点の内容 (変更検出用) */
    private Map<Integer, StoredItem> lastSaved;
    /** 保存に失敗したことがあるか (次回は変更が無くても保存する) */
    private volatile boolean saveFailed;
    /**
     * 現在データベースに保存されていることが確定している内容 (差分保存の基準)。
     * DB スレッドからのみ読み書きする。不明な場合は null (次回は全スロットを書き直す)。
     */
    private volatile Map<Integer, StoredItem> confirmedOnDatabase;
    private boolean closed;

    public InventorySession(UUID owner, String ownerName, PageLayout layout, Map<Integer, StoredItem> stored,
                            GuiItems guiItems, String title, String titlePaged, Logger logger) {
        this(owner, ownerName, layout, stored, guiItems, title, titlePaged, title, titlePaged, null, logger);
    }

    public InventorySession(UUID owner, String ownerName, PageLayout layout, Map<Integer, StoredItem> stored,
                            GuiItems guiItems, String title, String titlePaged, String serverId, Logger logger) {
        this(owner, ownerName, layout, stored, guiItems, title, titlePaged, title, titlePaged, serverId, logger);
    }

    public InventorySession(UUID owner, String ownerName, PageLayout layout, Map<Integer, StoredItem> stored,
                            GuiItems guiItems, String title, String titlePaged,
                            String readonlyTitle, String readonlyTitlePaged, String serverId, Logger logger) {
        this(owner, ownerName, layout, stored, null, guiItems, title, titlePaged,
                readonlyTitle, readonlyTitlePaged, serverId, logger);
    }

    /**
     * @param predecoded DB スレッドで事前に復元したアイテム (全体スロット番号 → アイテム。値が null は読み込めないアイテム)。
     *                   含まれないスロットはここで復元する。事前復元しない場合は null
     */
    public InventorySession(UUID owner, String ownerName, PageLayout layout, Map<Integer, StoredItem> stored,
                            Map<Integer, ItemStack> predecoded,
                            GuiItems guiItems, String title, String titlePaged,
                            String readonlyTitle, String readonlyTitlePaged, String serverId, Logger logger) {
        this.owner = owner;
        this.ownerName = ownerName;
        this.layout = layout;
        this.guiItems = guiItems;
        this.readonlyTitle = (readonlyTitle == null || readonlyTitle.isEmpty()) ? title : readonlyTitle;
        this.readonlyTitlePaged = (readonlyTitlePaged == null || readonlyTitlePaged.isEmpty()) ? titlePaged : readonlyTitlePaged;
        this.serverId = serverId;
        this.logger = logger;

        for (int page = 0; page < layout.pages(); page++) {
            OIHolder holder = new OIHolder(this, page, true);
            String pageTitle = formatTitle(title, titlePaged, page);
            Inventory inventory = createInventory(holder, layout.inventorySize(), pageTitle);
            holder.setInventory(inventory);
            pages.add(inventory);

            int storage = layout.storageCount(page);
            for (int local = 0; local < storage; local++) {
                int global = layout.globalSlot(page, local);
                StoredItem data = stored.get(global);
                if (data == null) continue;
                ItemStack item = predecoded != null && predecoded.containsKey(global)
                        ? predecoded.get(global)
                        : ItemCodec.decode(data, logger);
                if (item == null) {
                    unreadable.put(global, data);
                    lockedSlots.add(global);
                    inventory.setItem(local, guiItems.unreadable());
                } else {
                    inventory.setItem(local, item);
                    ItemStack placed = inventory.getItem(local);
                    ItemStack loaded = (placed != null ? placed : item).clone();
                    originals.put(global, new Original(data, loaded));
                    originalsByType.computeIfAbsent(loaded.getType(), k -> new ArrayList<>()).add(global);
                }
            }

            populateDecorations(inventory, page);
        }

        // 読み込んだ内容がそのままデータベースの内容 (差分保存の基準)
        Map<Integer, StoredItem> confirmed = new HashMap<>();
        for (Map.Entry<Integer, StoredItem> entry : stored.entrySet()) {
            if (entry.getKey() >= 0 && entry.getKey() < layout.totalSlots()) {
                confirmed.put(entry.getKey(), entry.getValue());
            }
        }
        this.confirmedOnDatabase = Collections.unmodifiableMap(confirmed);

        // 読み込み直後の内容を基準にする (変更が無ければ保存しない)
        this.lastSaved = snapshot().items();
    }

    private String formatTitle(String singleTitle, String pagedTitle, int page) {
        String rawTitle = layout.navigation() ? pagedTitle : singleTitle;
        return Messages.color(Messages.replace(rawTitle,
                "player", ownerName,
                "page", String.valueOf(page + 1),
                "pages", String.valueOf(layout.pages())));
    }

    private void populateDecorations(Inventory inventory, int page) {
        int storage = layout.storageCount(page);
        // 保管スロット以外を枠で埋める
        for (int slot = storage; slot < layout.inventorySize(); slot++) {
            inventory.setItem(slot, guiItems.filler());
        }
        if (layout.navigation()) {
            if (page > 0) {
                inventory.setItem(layout.previousButtonSlot(), guiItems.previousPage(page));
            }
            inventory.setItem(layout.pageInfoSlot(), guiItems.pageInfo(page + 1, layout.pages()));
            if (page < layout.pages() - 1) {
                inventory.setItem(layout.nextButtonSlot(), guiItems.nextPage(page + 2));
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static Inventory createInventory(OIHolder holder, int size, String title) {
        try {
            return Bukkit.createInventory(holder, size, title);
        } catch (IllegalArgumentException e) {
            // 1.12.2 等ではタイトルが 32 文字を超えると例外となるため切り詰めて再試行する
            if (title != null && title.length() > 32) {
                return Bukkit.createInventory(holder, size, truncateLegacyTitle(title, 32));
            }
            throw e;
        }
    }

    static String truncateLegacyTitle(String title, int maxLength) {
        if (title == null || title.length() <= maxLength) {
            return title;
        }
        String truncated = title.substring(0, maxLength);
        if (truncated.endsWith(String.valueOf(ChatColor.COLOR_CHAR))) {
            truncated = truncated.substring(0, maxLength - 1);
        }
        return truncated;
    }

    private List<Inventory> ensureReadonlyPages() {
        if (readonlyPages != null) {
            return readonlyPages;
        }
        List<Inventory> created = new ArrayList<>(layout.pages());
        for (int page = 0; page < layout.pages(); page++) {
            OIHolder holder = new OIHolder(this, page, false);
            String pageTitle = formatTitle(readonlyTitle, readonlyTitlePaged, page);
            Inventory inventory = createInventory(holder, layout.inventorySize(), pageTitle);
            holder.setInventory(inventory);
            populateDecorations(inventory, page);
            created.add(inventory);
        }
        this.readonlyPages = created;
        syncReadonlyPages();
        return created;
    }

    /**
     * 編集用ページの内容を閲覧専用ページへ反映する (同一サーバー内で同時閲覧中の場合用)。
     * 閲覧専用で開かれているページのみを対象にする (開かれていないページは開く時に反映する)。
     */
    public void syncReadonlyPages() {
        if (readonlyPages == null) return;
        for (int page = 0; page < pages.size(); page++) {
            if (!readonlyPages.get(page).getViewers().isEmpty()) {
                syncReadonlyPage(page);
            }
        }
    }

    private void syncReadonlyPage(int page) {
        Inventory source = pages.get(page);
        Inventory target = readonlyPages.get(page);
        int storage = layout.storageCount(page);
        for (int local = 0; local < storage; local++) {
            ItemStack item = source.getItem(local);
            ItemStack current = target.getItem(local);
            if (ItemCodec.isEmpty(item)) {
                if (!ItemCodec.isEmpty(current)) target.setItem(local, null);
            } else if (current == null || current.getAmount() != item.getAmount() || !current.isSimilar(item)) {
                target.setItem(local, item.clone());
            }
        }
    }

    public UUID owner() {
        return owner;
    }

    public String ownerName() {
        return ownerName;
    }

    public PageLayout layout() {
        return layout;
    }

    public int size() {
        return layout.totalSlots();
    }

    public boolean isClosed() {
        return closed;
    }

    public void markClosed() {
        this.closed = true;
    }

    public void markSaveFailed() {
        this.saveFailed = true;
    }

    /**
     * 現在データベースに保存されていることが確定している内容 (DB スレッド専用。不明な場合は null)
     */
    public Map<Integer, StoredItem> confirmedOnDatabase() {
        return confirmedOnDatabase;
    }

    /**
     * データベースの内容が確定した (保存成功) または不明になった (保存失敗: null) ことを記録する (DB スレッド専用)
     */
    public void setConfirmedOnDatabase(Map<Integer, StoredItem> items) {
        this.confirmedOnDatabase = items;
    }

    public Inventory page(int page) {
        return page(page, true);
    }

    public Inventory page(int page, boolean editable) {
        List<Inventory> list = editable ? pages : ensureReadonlyPages();
        return list.get(Math.max(0, Math.min(page, list.size() - 1)));
    }

    public void openFor(Player player, int page) {
        openFor(player, page, true);
    }

    public void openFor(Player player, int page, boolean editable) {
        Inventory inventory = page(page, editable);
        if (!editable) {
            // 閲覧専用ページは開かれている間のみ同期しているため、開く前に最新の内容を反映する
            syncReadonlyPage(((OIHolder) inventory.getHolder()).page());
        }
        player.openInventory(inventory);
    }

    public boolean isControlSlot(int page, int slot) {
        if (slot < 0) return false;
        if (slot >= layout.storageCount(page)) return true;
        return lockedSlots.contains(layout.globalSlot(page, slot));
    }

    /**
     * 現在このセッションのいずれかのページを開いているプレイヤー
     */
    public List<HumanEntity> viewers() {
        List<HumanEntity> viewers = new ArrayList<>();
        for (Inventory inventory : pages) {
            viewers.addAll(inventory.getViewers());
        }
        if (readonlyPages != null) {
            for (Inventory inventory : readonlyPages) {
                viewers.addAll(inventory.getViewers());
            }
        }
        return viewers;
    }

    public boolean hasViewers() {
        for (Inventory inventory : pages) {
            if (!inventory.getViewers().isEmpty()) return true;
        }
        if (readonlyPages != null) {
            for (Inventory inventory : readonlyPages) {
                if (!inventory.getViewers().isEmpty()) return true;
            }
        }
        return false;
    }

    public String serverId() {
        return serverId;
    }

    /**
     * 保管スロットに新たに配置されたアイテムへ、このサーバーの server-id を書き込む。
     * 読み込み時から既に存在していたアイテム (他サーバーで投入されたアイテム等) のサーバー ID は変更しない。
     */
    public void tagPlacedItems() {
        tagPlacedItems(false);
    }

    /**
     * @param viewedOnly true の場合、誰かが開いている (編集用) ページのみを対象にする。
     *                   クリック操作で内容が変わるのは開かれているページだけのため、操作時の負荷を抑えられる。
     *                   保存時は取りこぼしが無いよう false で全ページを対象にすること。
     */
    public void tagPlacedItems(boolean viewedOnly) {
        if (serverId == null || serverId.isEmpty()) return;
        for (int page = 0; page < pages.size(); page++) {
            Inventory inventory = pages.get(page);
            if (viewedOnly && inventory.getViewers().isEmpty()) continue;
            int storage = layout.storageCount(page);
            for (int local = 0; local < storage; local++) {
                int global = layout.globalSlot(page, local);
                if (lockedSlots.contains(global)) continue;
                ItemStack item = inventory.getItem(local);
                if (ItemCodec.isEmpty(item)) {
                    tagVerified.remove(global);
                    continue;
                }
                ItemStack verified = tagVerified.get(global);
                if (verified != null && verified.isSimilar(item)) continue;
                if (!isOriginalItem(global, item)) {
                    ItemStack tagged = ItemCodec.applyServerId(item, serverId, true);
                    if (tagged != item) {
                        inventory.setItem(local, tagged);
                        ItemStack placed = inventory.getItem(local);
                        item = placed != null ? placed : tagged;
                    }
                }
                tagVerified.put(global, item.clone());
            }
        }
    }

    /**
     * 読み込み時から存在していたアイテム (タグを付け直さないアイテム) か判定する。
     * <p>
     * 別スロットへ移動しただけの元アイテムも対象にするが、その判定は {@link Original#preserve} の元アイテムに限る。
     * サーバー ID が無い通常の元アイテム (タグ機能の導入前に保存されたもの等) まで対象にすると、
     * 同種の手持ちアイテムを新たに入れた際にもタグ付けが行われなくなるため。
     */
    private boolean isOriginalItem(int global, ItemStack item) {
        Original same = originals.get(global);
        if (same != null && same.loaded.isSimilar(item)) {
            return true;
        }
        List<Integer> candidates = originalsByType.get(item.getType());
        if (candidates == null) return false;
        for (Integer slot : candidates) {
            Original orig = originals.get(slot);
            if (orig.preserve && orig.loaded.isSimilar(item)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 現在の内容をシリアライズして取得する。
     * <p>
     * 読み込み時から変更されていないアイテムは、読み込んだ元データをそのまま使う。
     * これにより「開いただけ」で保存元バージョンの NBT が失われたり、
     * 古いバージョンのデータが新しい形式に置き換わってしまうことを防ぐ。
     */
    public Snapshot snapshot() {
        tagPlacedItems();
        Map<Integer, StoredItem> items = new HashMap<>(unreadable);
        Map<Integer, ItemStack> unserializable = new HashMap<>();
        Set<Integer> usedOriginals = new HashSet<>();
        for (int page = 0; page < pages.size(); page++) {
            Inventory inventory = pages.get(page);
            int storage = layout.storageCount(page);
            for (int local = 0; local < storage; local++) {
                int global = layout.globalSlot(page, local);
                if (lockedSlots.contains(global)) continue;
                ItemStack item = inventory.getItem(local);
                if (ItemCodec.isEmpty(item)) {
                    encodeCache.remove(global);
                    continue;
                }
                StoredItem original = findOriginal(global, item, usedOriginals);
                if (original != null) {
                    items.put(global, original);
                    continue;
                }
                StoredItem encoded = encodeCached(global, item, unserializable);
                if (encoded != null) {
                    items.put(global, encoded);
                }
            }
        }
        boolean dirty = saveFailed || lastSaved == null || !StoredItem.contentEquals(items, lastSaved);
        return new Snapshot(Collections.unmodifiableMap(items), dirty, Collections.unmodifiableMap(unserializable));
    }

    /**
     * アイテムをシリアライズする。前回と同じアイテムであればキャッシュした結果を返す。
     * <p>
     * シリアライズできないアイテムがあっても他のスロットの保存を妨げないよう、例外は捕捉して null を返す。
     * 初めて失敗したアイテムは {@code newlyFailed} に追加する (呼び出し側でファイルへ退避する)。
     */
    private StoredItem encodeCached(int global, ItemStack item, Map<Integer, ItemStack> newlyFailed) {
        Encoded cached = encodeCache.get(global);
        if (cached != null && cached.item.getAmount() == item.getAmount() && cached.item.isSimilar(item)) {
            return cached.stored;
        }
        StoredItem stored;
        try {
            stored = ItemCodec.encode(item, serverId, logger);
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "アイテムをシリアライズできないため、データベースへ保存できません (owner=" + owner
                    + ", slot=" + global + ", item=" + item + ")。failed-saves へ退避します。", e);
            stored = null;
            newlyFailed.put(global, item.clone());
        }
        encodeCache.put(global, new Encoded(item.clone(), stored));
        return stored;
    }

    /**
     * 読み込み時から変化していないアイテムであれば、その元データを返す
     */
    private StoredItem findOriginal(int global, ItemStack item, Set<Integer> used) {
        Original same = originals.get(global);
        if (same != null && !used.contains(global) && same.matches(item)) {
            used.add(global);
            return same.stored;
        }
        // 別スロットへ移動しただけのアイテム (同じ種類の元アイテムのみ比較する)
        List<Integer> candidates = originalsByType.get(item.getType());
        if (candidates == null) return null;
        for (Integer slot : candidates) {
            Original orig = originals.get(slot);
            if (!used.contains(slot) && orig.matches(item)) {
                used.add(slot);
                return orig.stored;
            }
        }
        return null;
    }

    /**
     * 保存を依頼したことを記録する
     */
    public void markSaveRequested(Snapshot snapshot) {
        this.lastSaved = snapshot.items();
        this.saveFailed = false;
    }

    /**
     * 読み込み時のアイテムと元データ
     */
    private static final class Original {
        private final StoredItem stored;
        private final ItemStack loaded;
        /**
         * 別スロットへ移動された場合もタグを付け直さない (元データを保持する) か。
         * <ul>
         *   <li>既にサーバー ID が記録されている: 投入元サーバーの記録を維持する</li>
         *   <li>このサーバーより新しいバージョンで保存されている: 予備データからの簡易復元のため、
         *       タグ付けで再シリアライズすると失われる情報があり、元データを保持する必要がある</li>
         * </ul>
         */
        private final boolean preserve;
        /** 予備データが現行フォーマットか (読み込み時に一度だけ判定する) */
        private final boolean currentFormat;

        Original(StoredItem stored, ItemStack loaded) {
            this.stored = stored;
            this.loaded = loaded;
            // サーバー ID は DB から読んだバイト列から直接取得する (アイテムを再シリアライズしない)
            this.preserve = stored.dataVersion() > ItemCodec.currentDataVersion()
                    || NbtCodec.extractServerId(stored.data()) != null;
            this.currentFormat = NeutralItemFormat.isCurrentFormat(stored.fallback());
        }

        boolean matches(ItemStack item) {
            return currentFormat
                    && loaded.getAmount() == item.getAmount()
                    && loaded.isSimilar(item);
        }
    }

    /**
     * シリアライズ結果のキャッシュエントリ (stored が null の場合はシリアライズ失敗)
     */
    private static final class Encoded {
        private final ItemStack item;
        private final StoredItem stored;

        Encoded(ItemStack item, StoredItem stored) {
            this.item = item;
            this.stored = stored;
        }
    }

    public static final class Snapshot {
        private final Map<Integer, StoredItem> items;
        private final boolean dirty;
        private final Map<Integer, ItemStack> unserializable;

        public Snapshot(Map<Integer, StoredItem> items, boolean dirty) {
            this(items, dirty, Collections.<Integer, ItemStack>emptyMap());
        }

        public Snapshot(Map<Integer, StoredItem> items, boolean dirty, Map<Integer, ItemStack> unserializable) {
            this.items = items;
            this.dirty = dirty;
            this.unserializable = unserializable;
        }

        /**
         * 今回新たにシリアライズに失敗したアイテム (全体スロット番号 → アイテム)。
         * これらは {@link #items()} に含まれないため、呼び出し側でファイルへ退避すること。
         */
        public Map<Integer, ItemStack> unserializable() {
            return unserializable;
        }

        /** 保存するスロット (全体スロット番号 → データ) */
        public Map<Integer, StoredItem> items() {
            return items;
        }

        /** 前回の保存から変更があるか */
        public boolean dirty() {
            return dirty;
        }
    }
}
