package com.example.securechat.common;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AccountRulesTest {

    @Test
    void usernameBounds() {
        assertFalse(AccountRules.validUsername("a"));
        assertTrue(AccountRules.validUsername("an"));
        assertTrue(AccountRules.validUsername("a".repeat(20)));
        assertFalse(AccountRules.validUsername("a".repeat(21)));
    }

    @Test
    void usernameCharset() {
        assertTrue(AccountRules.validUsername("user_01"));
        for (String bad : List.of("a:b", "a|b", "a=b", "a b", "dũng", "An", "", "#ab")) {
            assertFalse(AccountRules.validUsername(bad), bad);
        }
        assertFalse(AccountRules.validUsername(null));
    }

    @Test
    void passwordBounds() {
        assertFalse(AccountRules.validPassword("x".repeat(5).toCharArray()));
        assertTrue(AccountRules.validPassword("x".repeat(6).toCharArray()));
        assertTrue(AccountRules.validPassword("x".repeat(128).toCharArray()));
        assertFalse(AccountRules.validPassword("x".repeat(129).toCharArray()));
        assertFalse(AccountRules.validPassword(null));
    }

    @Test
    void messagesMatchGlobalConstraints() {
        assertEquals("Tên đăng nhập 2–20 ký tự, chỉ gồm a-z, 0-9, _", AccountRules.INVALID_USERNAME_MESSAGE);
        assertEquals("Mật khẩu cần từ 6 đến 128 ký tự", AccountRules.WEAK_PASSWORD_MESSAGE);
    }
}
