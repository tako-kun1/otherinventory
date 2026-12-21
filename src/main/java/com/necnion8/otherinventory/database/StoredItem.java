package com.necnion8.otherinventory.database;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/**
 * データベースに保存されるアイテム 1 スロット分のデータ
 */
public final class StoredItem {

    private final int dataVersion;
    private final byte[] data;
    private final String fallback;

    /**
     * @param dataVersion 保存したサーバーの Minecraft データバージョン
     * @param data        シリアライズ済みのアイテム (NBT 完全保持)
     * @param fallback    古いバージョンで取り出すための予備データ (null 可)
     */
    public StoredItem(int dataVersion, byte[] data, String fallback) {
        this.dataVersion = dataVersion;
        this.data = data;
        this.fallback = fallback;
    }

    public int dataVersion() {
        return dataVersion;
    }

    public byte[] data() {
        return data;
    }

    public String fallback() {
        return fallback;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof StoredItem)) return false;
        StoredItem other = (StoredItem) o;
        return dataVersion == other.dataVersion
                && Arrays.equals(data, other.data)
                && Objects.equals(fallback, other.fallback);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * dataVersion + Arrays.hashCode(data)) + Objects.hashCode(fallback);
    }

    @Override
    public String toString() {
        return "StoredItem{dataVersion=" + dataVersion + ", bytes=" + data.length + ", fallback=" + (fallback != null) + "}";
    }

    /**
     * 2 つのスロットマップの内容が等しいか比較する
     */
    public static boolean contentEquals(Map<Integer, StoredItem> a, Map<Integer, StoredItem> b) {
        if (a.size() != b.size()) return false;
        for (Map.Entry<Integer, StoredItem> entry : a.entrySet()) {
            if (!Objects.equals(entry.getValue(), b.get(entry.getKey()))) return false;
        }
        return true;
    }
}
