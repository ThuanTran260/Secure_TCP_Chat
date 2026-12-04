package com.example.securechat.common;

import java.util.regex.Pattern;

/**
 * Account naming and password rules shared by the server (registration) and clients (input checks).
 * Usernames are validated after normalization, so uppercase letters are rejected here.
 */
public final class AccountRules {

    public static final int USERNAME_MIN = 2;
    public static final int USERNAME_MAX = 20;
    public static final int PASSWORD_MIN = 6;
    public static final int PASSWORD_MAX = 128;

    public static final String INVALID_USERNAME_MESSAGE = "Tên đăng nhập 2–20 ký tự, chỉ gồm a-z, 0-9, _";
    public static final String WEAK_PASSWORD_MESSAGE = "Mật khẩu cần từ 6 đến 128 ký tự";

    private static final Pattern USERNAME_PATTERN =
            Pattern.compile("[a-z0-9_]{" + USERNAME_MIN + "," + USERNAME_MAX + "}");

    private AccountRules() {
    }

    /** True when the already-normalized username matches {@code ^[a-z0-9_]{2,20}$}. */
    public static boolean validUsername(String normalized) {
        return normalized != null && USERNAME_PATTERN.matcher(normalized).matches();
    }

    /** True when the password has {@link #PASSWORD_MIN} to {@link #PASSWORD_MAX} chars. Not trimmed. */
    public static boolean validPassword(char[] password) {
        return password != null && password.length >= PASSWORD_MIN && password.length <= PASSWORD_MAX;
    }
}
