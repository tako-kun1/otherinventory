package com.necnion8.otherinventory.inventory;

/**
 * インベントリのサイズからページ構成を計算する。
 * <p>
 * サイズが 54 以下の場合は 1 ページ (チェスト最大 6 段) に収め、
 * それを超える場合は「rowsPerPage 段の保管スロット + 1 段のページ操作ボタン」のページに分割する。
 */
public final class PageLayout {

    /** Minecraft のチェスト型インベントリの最大スロット数 */
    public static final int MAX_CHEST_SIZE = 54;

    private final int totalSlots;
    private final int slotsPerPage;
    private final int pages;
    private final boolean navigation;

    private PageLayout(int totalSlots, int slotsPerPage, int pages, boolean navigation) {
        this.totalSlots = totalSlots;
        this.slotsPerPage = slotsPerPage;
        this.pages = pages;
        this.navigation = navigation;
    }

    public static PageLayout of(int totalSlots, int rowsPerPage) {
        if (totalSlots <= MAX_CHEST_SIZE) {
            return new PageLayout(totalSlots, totalSlots, 1, false);
        }
        int perPage = rowsPerPage * 9;
        int pages = (totalSlots + perPage - 1) / perPage;
        return new PageLayout(totalSlots, perPage, pages, true);
    }

    public int totalSlots() {
        return totalSlots;
    }

    public int slotsPerPage() {
        return slotsPerPage;
    }

    public int pages() {
        return pages;
    }

    public boolean navigation() {
        return navigation;
    }

    /** 指定ページの保管スロット数 */
    public int storageCount(int page) {
        return Math.max(0, Math.min(slotsPerPage, totalSlots - page * slotsPerPage));
    }

    /** ページのインベントリサイズ (9 の倍数) */
    public int inventorySize() {
        if (navigation) {
            return slotsPerPage + 9;
        }
        return Math.max(9, ((totalSlots + 8) / 9) * 9);
    }

    /** ページ内のスロット番号から全体のスロット番号へ変換 */
    public int globalSlot(int page, int localSlot) {
        return page * slotsPerPage + localSlot;
    }

    /** 「前のページ」ボタンのスロット */
    public int previousButtonSlot() {
        return slotsPerPage;
    }

    /** ページ情報表示のスロット */
    public int pageInfoSlot() {
        return slotsPerPage + 4;
    }

    /** 「次のページ」ボタンのスロット */
    public int nextButtonSlot() {
        return slotsPerPage + 8;
    }
}
