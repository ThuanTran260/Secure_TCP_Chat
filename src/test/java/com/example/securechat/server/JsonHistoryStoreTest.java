package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.JsonCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JsonHistoryStoreTest extends HistoryStoreContract {
    @TempDir Path dir;

    @Override
    HistoryData data() throws IOException {
        return new JsonHistoryData(dir);
    }

    /** Existing history files must keep working: same names, same bytes. */
    @Test
    void fileNamesAndLinesKeepTheExistingFormat() throws IOException {
        JsonHistoryData data = new JsonHistoryData(dir);
        Path base = dir.toAbsolutePath().normalize();
        assertEquals(base.resolve("lobby.jsonl"), data.fileFor("lobby"));
        assertEquals(base.resolve("dm_an_binh.jsonl"), data.fileFor("dm:an:binh"));
        assertEquals(base.resolve("encoded_ZG06YV9iOmM.jsonl"), data.fileFor("dm:a_b:c"));

        ChatMessage first = ChatMessage.chatIn("dm:a_b:c", 1, "a_b", "Chào", 12);
        ChatMessage second = ChatMessage.chatIn("dm:a_b:c", 2, "c", "chào lại", 13);
        HistoryStore store = open();
        store.append("dm:a_b:c", first);
        store.append("dm:a_b:c", second);

        assertEquals(JsonCodec.encode(first) + "\n" + JsonCodec.encode(second) + "\n",
                Files.readString(data.fileFor("dm:a_b:c"), StandardCharsets.UTF_8));
    }
}
