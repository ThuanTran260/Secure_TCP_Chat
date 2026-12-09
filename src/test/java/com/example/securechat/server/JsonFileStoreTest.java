package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class JsonFileStoreTest extends FileStoreContract {
    @Override
    FileIndex index() {
        return new JsonFileIndex(dir);
    }

    @Test
    void sidecarKeepsItsFormat() throws IOException {
        FileStore.FileMeta meta = upload(open(), meta(DM, "a.png"));

        // The emoji is stored as an escaped surrogate pair, as Jackson writes it to a file.
        assertEquals("{\"fileId\":\"" + meta.fileId() + "\",\"conversationId\":\"dm:an:binh\",\"uploader\":\"an\","
                        + "\"fileName\":\"a.png\",\"mime\":\"image/png\",\"size\":3,\"kind\":\"image\","
                        + "\"caption\":\"Đà Lạt " + "\\" + "uD83D" + "\\" + "uDE00\"}",
                Files.readString(dir.resolve(meta.fileId() + ".json")));
        // Same bytes as the earlier direct-to-file serialisation, so existing directories stay compatible.
        Path direct = dir.resolve("direct.txt");
        new ObjectMapper().writeValue(direct.toFile(), meta);
        assertEquals(-1, Files.mismatch(direct, dir.resolve(meta.fileId() + ".json")));
    }

    @Test
    void failedSidecarWriteDeletesBin() throws IOException {
        FileStore store = open();
        FileStore.FileMeta meta = meta(DM, "a.png");
        // A directory where the sidecar belongs makes the real write fail.
        Path blocker = Files.createDirectory(dir.resolve(meta.fileId() + ".json"));

        assertThrows(IOException.class, () -> upload(store, meta));

        assertFalse(Files.exists(dir.resolve(meta.fileId() + ".bin")));
        assertFalse(Files.exists(dir.resolve(meta.fileId() + ".part")));
        assertTrue(Files.isDirectory(blocker));
        assertTrue(store.meta(meta.fileId()).isEmpty());
    }

    @Test
    void unreadableSidecarKeepsItsBytes() throws IOException {
        FileStore.FileMeta meta = upload(open(), meta(DM, "a.png"));
        Files.writeString(dir.resolve(meta.fileId() + ".json"), "{not json");

        FileStore reopened = open();

        assertTrue(Files.exists(dir.resolve(meta.fileId() + ".bin")));
        assertEquals(0, reopened.danglingRows());
        assertTrue(reopened.list(DM, 10).isEmpty());
    }
}
