package com.necnion8.otherinventory.inventory;

import org.bukkit.ChatColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InventorySessionTitleTest {

    @Test
    void leavesShortTitleUnchanged() {
        String title = ChatColor.DARK_GRAY + "Steve のOIインベントリ";
        assertEquals(title, InventorySession.truncateLegacyTitle(title, 32));
    }

    @Test
    void truncatesLongTitleToLimit() {
        String title = "12345678901234567890123456789012345";
        assertEquals("12345678901234567890123456789012", InventorySession.truncateLegacyTitle(title, 32));
    }

    @Test
    void avoidsTrailingColorSectionSign() {
        String title = "1234567890123456789012345678901" + ChatColor.COLOR_CHAR + "c追加";
        String truncated = InventorySession.truncateLegacyTitle(title, 32);
        assertEquals(31, truncated.length());
        assertFalse(truncated.endsWith(String.valueOf(ChatColor.COLOR_CHAR)));
    }
}

