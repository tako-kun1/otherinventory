package com.necnion8.otherinventory.database;

/**
 * 保存しようとした時点でロックが他サーバーに奪われていた場合の例外
 */
public final class LockLostException extends Exception {

    private final String holder;

    /**
     * @param holder 現在ロックを保持しているサーバー ID (ロックが存在しない場合は null)
     */
    public LockLostException(String holder) {
        super(holder != null
                ? "ロックが他のサーバー (" + holder + ") に取得されています"
                : "ロックが存在しません (期限切れ後に他サーバーで取得・解放された可能性があります)");
        this.holder = holder;
    }

    /** 現在ロックを保持しているサーバー ID (ロックが存在しない場合は null) */
    public String holder() {
        return holder;
    }
}
