package com.example.securechat.client;

import com.example.securechat.common.Protocol;
import java.nio.file.Path;
import java.util.List;

/**
 * Server settings for the GUI login screen, read from {@code --host}, {@code --port} and {@code --cert}.
 * A valid {@code --host} locks the settings so the user cannot edit them; any invalid argument falls back
 * to the unlocked defaults and carries a {@code warning} for the login screen to show.
 */
public record ClientConfig(String host, int port, Path cert, boolean locked, String warning) {

    private static final String DEFAULT_HOST = "localhost";
    private static final Path DEFAULT_CERT = Path.of("certificates/client/server.crt");
    private static final String INVALID_ARGS_WARNING =
            "Tham số dòng lệnh không hợp lệ, đang dùng cài đặt mặc định";

    public static ClientConfig fromArgs(List<String> args) {
        ClientConfig parsed = parse(args);
        return parsed != null ? parsed
                : new ClientConfig(DEFAULT_HOST, Protocol.DEFAULT_PORT, DEFAULT_CERT, false, INVALID_ARGS_WARNING);
    }

    /** Returns null when any argument is unknown, repeated, missing its value or invalid. */
    private static ClientConfig parse(List<String> args) {
        String host = null;
        String portText = null;
        String cert = null;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (i + 1 >= args.size()) {
                return null;
            }
            String value = args.get(++i);
            switch (arg) {
                case "--host":
                    if (host != null) return null;
                    host = value.trim();
                    break;
                case "--port":
                    if (portText != null) return null;
                    portText = value.trim();
                    break;
                case "--cert":
                    if (cert != null) return null;
                    cert = value.trim();
                    break;
                default:
                    return null;
            }
        }
        if (host != null && (host.isEmpty() || host.chars().anyMatch(Character::isWhitespace))) {
            return null;
        }
        int port = Protocol.DEFAULT_PORT;
        if (portText != null) {
            if (!portText.matches("[0-9]{1,5}")) {
                return null;
            }
            port = Integer.parseInt(portText);
            if (port < 1 || port > 65_535) {
                return null;
            }
        }
        if (cert != null && cert.isEmpty()) {
            return null;
        }
        try {
            return new ClientConfig(host != null ? host : DEFAULT_HOST, port,
                    cert != null ? Path.of(cert) : DEFAULT_CERT, host != null, null);
        } catch (RuntimeException e) {
            // InvalidPathException: characters the file system cannot represent.
            return null;
        }
    }
}
