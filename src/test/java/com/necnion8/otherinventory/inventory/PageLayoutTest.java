package com.necnion8.otherinventory.inventory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PageLayoutTest {

    @Test
    void defaultSizeIsSinglePageOneRow() {
        PageLayout layout = PageLayout.of(9, 5);
        assertFalse(layout.navigation());
        assertEquals(1, layout.pages());
        assertEquals(9, layout.inventorySize());
        assertEquals(9, layout.storageCount(0));
    }

    @Test
    void nonMultipleOfNineRoundsUpRows() {
        PageLayout layout = PageLayout.of(10, 5);
        assertFalse(layout.navigation());
        assertEquals(18, layout.inventorySize());
        assertEquals(10, layout.storageCount(0));
    }

    @Test
    void maxChestSizeFitsInOnePage() {
        PageLayout layout = PageLayout.of(54, 5);
        assertFalse(layout.navigation());
        assertEquals(1, layout.pages());
        assertEquals(54, layout.inventorySize());
    }

    @Test
    void overMaxUsesPaging() {
        PageLayout layout = PageLayout.of(100, 5);
        assertTrue(layout.navigation());
        assertEquals(45, layout.slotsPerPage());
        assertEquals(3, layout.pages());
        assertEquals(54, layout.inventorySize());
        assertEquals(45, layout.storageCount(0));
        assertEquals(45, layout.storageCount(1));
        assertEquals(10, layout.storageCount(2));
        assertEquals(90, layout.globalSlot(2, 0));
        assertEquals(45, layout.previousButtonSlot());
        assertEquals(49, layout.pageInfoSlot());
        assertEquals(53, layout.nextButtonSlot());
    }

    @Test
    void customRowsPerPage() {
        PageLayout layout = PageLayout.of(55, 3);
        assertTrue(layout.navigation());
        assertEquals(27, layout.slotsPerPage());
        assertEquals(3, layout.pages());
        assertEquals(36, layout.inventorySize());
        assertEquals(1, layout.storageCount(2));
    }
}
