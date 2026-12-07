package com.example.securechat.gui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TilePagesTest {
    @Test void startsWithOnePageAndAddsOnePerRequest() {
        TilePages pages = new TilePages();
        assertEquals(24, pages.shown(60));
        assertTrue(pages.hasMore(60));
        pages.more();
        assertEquals(48, pages.shown(60));
        pages.more();
        assertEquals(60, pages.shown(60));
        assertFalse(pages.hasMore(60));
    }

    @Test void shortListShowsEverything() {
        TilePages pages = new TilePages();
        assertEquals(0, pages.shown(0));
        assertEquals(10, pages.shown(10));
        assertFalse(pages.hasMore(10));
        assertFalse(pages.hasMore(24));
        assertTrue(pages.hasMore(25));
    }

    @Test void requestedPagesOutliveAShorterList() {
        TilePages pages = new TilePages();
        pages.more();
        assertEquals(30, pages.shown(30));
        assertEquals(5, pages.shown(5));
        assertEquals(48, pages.shown(60));
    }
}
