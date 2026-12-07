package com.example.securechat.gui;

/**
 * How many tiles of a photo list to render: one page at first, one more for each "Xem thêm". Only rendered
 * tiles download, so a long list is fetched on request. No UI dependency.
 */
final class TilePages {
    private static final int PAGE = 24;
    private int asked = PAGE;

    int shown(int total) { return Math.min(asked, total); }

    boolean hasMore(int total) { return total > asked; }

    void more() { asked += PAGE; }
}
