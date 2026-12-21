package com.necnion8.otherinventory.database;

/**
 * ロック取得の結果
 */
public final class LockResult {

    private final boolean acquired;
    private final String holder;

    private LockResult(boolean acquired, String holder) {
        this.acquired = acquired;
        this.holder = holder;
    }

    public static LockResult success() {
        return new LockResult(true, null);
    }

    public static LockResult denied(String holder) {
        return new LockResult(false, holder);
    }

    /** ロックを取得できたか */
    public boolean acquired() {
        return acquired;
    }

    /** 取得できなかった場合、ロックを保持しているサーバー ID */
    public String holder() {
        return holder;
    }
}
