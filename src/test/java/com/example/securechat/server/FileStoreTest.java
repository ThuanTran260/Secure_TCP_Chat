package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FileStoreTest {
    @TempDir Path dir;
    private FileStore.FileMeta meta(long size, String name) {
        return new FileStore.FileMeta(UUID.randomUUID().toString(), "dm:an:binh", "an", name, "application/octet-stream", size, "file");
    }
    @Test void uploadCompletesOnlyWithExactSizeAndSurvivesReload() throws Exception {
        FileStore store = new FileStore(dir);
        var meta = meta(3, "x.bin");
        var upload = store.begin(meta);
        upload.write(0, new byte[]{1, 2});
        assertThrows(IllegalStateException.class, upload::complete);
        upload.abort();
        upload = store.begin(meta);
        upload.write(0, new byte[]{1, 2, 3});
        assertEquals(meta, upload.complete());
        FileStore reload = new FileStore(dir);
        assertEquals(meta, reload.meta(meta.fileId()).orElseThrow());
        try (var in = reload.open(meta.fileId())) { assertArrayEquals(new byte[]{1, 2, 3}, in.readAllBytes()); }
        assertThrows(IllegalArgumentException.class, () -> store.begin(meta));
    }
    @Test void outOfOrderChunkRejected() throws Exception {
        var upload = new FileStore(dir).begin(meta(3, "x"));
        assertThrows(IllegalStateException.class, () -> upload.write(1, new byte[]{1}));
        upload.abort();
    }
    @Test void overSizeRejected() throws Exception {
        var upload = new FileStore(dir).begin(meta(1, "x"));
        assertThrows(IllegalStateException.class, () -> upload.write(0, new byte[]{1, 2}));
        upload.abort();
    }
    @Test void abortDeletesPart() throws Exception {
        var upload = new FileStore(dir).begin(meta(2, "x"));
        upload.write(0, new byte[]{1});
        upload.abort();
        try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
    }
    @Test void invalidFileIdRejected() throws Exception {
        FileStore store = new FileStore(dir);
        assertThrows(IllegalArgumentException.class, () -> store.begin(new FileStore.FileMeta("../../oops", "lobby", "an", "x", "x", 1, "file")));
        assertThrows(IllegalArgumentException.class, () -> store.begin(meta(Protocol.MAX_FILE_BYTES + 1L, "x")));
        assertThrows(IllegalArgumentException.class, () -> store.open("../../oops"));
    }
    private FileStore.FileMeta store(FileStore store, String conversation, String name, long modified) throws Exception {
        var meta = new FileStore.FileMeta(UUID.randomUUID().toString(), conversation, "an", name,
                "application/octet-stream", 1, "file");
        var upload = store.begin(meta);
        upload.write(0, new byte[]{1});
        upload.complete();
        Files.setLastModifiedTime(dir.resolve(meta.fileId() + ".bin"), FileTime.fromMillis(modified));
        return meta;
    }
    @Test void listReturnsOnlyThatConversationNewestFirst() throws Exception {
        FileStore store = new FileStore(dir);
        var oldest = store(store, "dm:an:binh", "oldest", 1_000);
        var newest = store(store, "dm:an:binh", "newest", 3_000);
        var middle = store(store, "dm:an:binh", "middle", 2_000);
        store(store, "dm:an:chi", "other", 4_000);
        store(store, "avatar:an", "avatar", 5_000);
        var list = store.list("dm:an:binh", 10);
        assertEquals(java.util.List.of(newest, middle, oldest), list.stream().map(FileStore.StoredFile::meta).toList());
        assertEquals(3_000L, list.get(0).uploadedAt());
        assertEquals(2, store.list("dm:an:binh", 2).size());
        assertEquals(newest, store.list("dm:an:binh", 2).get(0).meta());
    }
    @Test void listSkipsIncompleteUploads() throws Exception {
        FileStore store = new FileStore(dir);
        var done = store(store, "dm:an:binh", "done", 1_000);
        var pending = store.begin(meta(5, "pending.bin"));
        // Orphan metadata without its content and a corrupt metadata file must not break the list.
        var orphan = store(store, "dm:an:binh", "orphan", 2_000);
        Files.delete(dir.resolve(orphan.fileId() + ".bin"));
        Files.writeString(dir.resolve(UUID.randomUUID() + ".json"), "{not json");
        assertEquals(java.util.List.of(done), store.list("dm:an:binh", 10).stream().map(FileStore.StoredFile::meta).toList());
        pending.abort();
    }
    @Test void fileNameSanitized() throws Exception {
        var upload = new FileStore(dir).begin(meta(1, "..\\..\\evil.txt"));
        upload.write(0, new byte[]{1});
        assertEquals("evil.txt", upload.complete().fileName());
    }
}
