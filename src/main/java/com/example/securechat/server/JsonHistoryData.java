package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.InvalidMessageException;
import com.example.securechat.model.JsonCodec;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.List;

/** History as one append-only {@code .jsonl} file per conversation. Only the requested tail is retained in memory. */
final class JsonHistoryData implements HistoryData {
    private final Path dir;

    JsonHistoryData(Path dir) throws IOException {
        this.dir = dir.toAbsolutePath().normalize();
        Files.createDirectories(this.dir);
    }

    @Override
    public void append(String conversationId, ChatMessage stored) throws IOException {
        Files.writeString(fileFor(conversationId), JsonCodec.encode(stored) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    @Override
    public List<ChatMessage> recent(String conversationId, int limit) throws IOException {
        Path file = fileFor(conversationId);
        if (!Files.exists(file)) return List.of();
        ArrayDeque<ChatMessage> tail = new ArrayDeque<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                try {
                    ChatMessage m = JsonCodec.decode(line);
                    if (!isReplayed(m)) continue;
                    if (!conversationId.equals(m.getTo())) continue;
                    if (tail.size() == limit) tail.removeFirst();
                    tail.addLast(m);
                } catch (InvalidMessageException ignored) {
                    // A damaged or incomplete record must not hide the rest of the history.
                }
            }
        }
        return List.copyOf(tail);
    }

    /** Chat messages and group notices are history; other lines in a file are not replayed. */
    static boolean isReplayed(ChatMessage m) {
        return "message".equals(m.getType()) || "group_notice".equals(m.getType());
    }

    /** The file that holds {@code conversationId}, whether or not it exists yet. */
    Path fileFor(String conversationId) {
        // Preserve readable legacy names only when replacing colons is injective; usernames can
        // contain underscores and Windows-reserved characters, so encode every other identifier.
        String name = conversationId.matches("[a-z0-9:-]+") ? conversationId.replace(':', '_')
                : "encoded_" + Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(conversationId.getBytes(StandardCharsets.UTF_8));
        Path result = dir.resolve(name + ".jsonl").normalize();
        if (!result.getParent().equals(dir)) throw new IllegalArgumentException("Invalid conversation path");
        return result;
    }
}
