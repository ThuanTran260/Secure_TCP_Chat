package com.example.securechat.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorPopupsTest {
    @Test void sameTextOpensOnceUntilClosed() {
        ErrorPopups popups = new ErrorPopups();
        assertTrue(popups.tryOpen("File vượt quá 25 MB"));
        assertFalse(popups.tryOpen("File vượt quá 25 MB"));
        popups.closed("File vượt quá 25 MB");
        assertTrue(popups.tryOpen("File vượt quá 25 MB"));
    }

    @Test void differentTextsBothOpen() {
        ErrorPopups popups = new ErrorPopups();
        assertTrue(popups.tryOpen("Không tìm thấy tệp"));
        assertTrue(popups.tryOpen("Tin nhắn quá dài"));
    }
}
