package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.sun.nio.file.ExtendedOpenOption;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FileStoreTest {
    @TempDir Path dir;
    private FileStore.FileMeta meta(long size, String name) {
        return new FileStore.FileMeta(UUID.randomUUID().toString(), "dm:an:binh", "an", name, "application/octet-stream", size, "file", null);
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
        assertThrows(IllegalArgumentException.class, () -> store.begin(new FileStore.FileMeta("../../oops", "lobby", "an", "x", "x", 1, "file", null)));
        assertThrows(IllegalArgumentException.class, () -> store.begin(meta(Protocol.MAX_FILE_BYTES + 1L, "x")));
        assertThrows(IllegalArgumentException.class, () -> store.open("../../oops"));
    }
    private FileStore.FileMeta store(FileStore store, String conversation, String name, long modified) throws Exception {
        var meta = new FileStore.FileMeta(UUID.randomUUID().toString(), conversation, "an", name,
                "application/octet-stream", 1, "file", null);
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
    @Test void captionPersists() throws Exception {
        FileStore store = new FileStore(dir);
        var meta = new FileStore.FileMeta(UUID.randomUUID().toString(), "album:an", "an", "a.png", "image/png", 1,
                "image", "Đà Lạt");
        var upload = store.begin(meta);
        upload.write(0, new byte[]{1});
        assertEquals("Đà Lạt", upload.complete().caption());
        assertEquals("Đà Lạt", new FileStore(dir).meta(meta.fileId()).orElseThrow().caption());
    }
    @Test void oldMetaWithoutCaptionLoads() throws Exception {
        String id = UUID.randomUUID().toString();
        Files.write(dir.resolve(id + ".bin"), new byte[]{1});
        Files.writeString(dir.resolve(id + ".json"), "{\"fileId\":\"" + id + "\",\"conversationId\":\"lobby\","
                + "\"uploader\":\"an\",\"fileName\":\"x.bin\",\"mime\":\"application/octet-stream\","
                + "\"size\":1,\"kind\":\"file\"}");
        var loaded = new FileStore(dir).meta(id).orElseThrow();
        assertEquals("x.bin", loaded.fileName());
        assertNull(loaded.caption());
    }
    @Test void deleteRemovesFileAndMeta() throws Exception {
        FileStore store = new FileStore(dir);
        var meta = store(store, "album:an", "a", 1_000);
        assertTrue(store.delete(meta.fileId()));
        assertTrue(store.meta(meta.fileId()).isEmpty());
        assertTrue(store.list("album:an", 10).isEmpty());
        assertThrows(java.io.IOException.class, () -> store.open(meta.fileId()));
        try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
    }
    @Test void deleteUnknownReturnsFalse() throws Exception {
        FileStore store = new FileStore(dir);
        var pending = store.begin(meta(5, "pending.bin"));
        assertFalse(store.delete(UUID.randomUUID().toString()));
        assertFalse(store.delete("../../oops"));
        assertFalse(store.delete(null));
        assertFalse(store.delete(pending.metadata().fileId()), "An unfinished upload is not a stored file");
        pending.abort();
    }
    @Test void deleteConversationRemovesOnlyItsFiles() throws Exception {
        FileStore store = new FileStore(dir);
        var first = store(store, "dm:an:binh", "first", 1_000);
        var second = store(store, "dm:an:binh", "second", 2_000);
        var other = store(store, "dm:an:chi", "other", 3_000);
        assertEquals(2, store.deleteConversation("dm:an:binh"));
        assertTrue(store.meta(first.fileId()).isEmpty());
        assertTrue(store.meta(second.fileId()).isEmpty());
        assertEquals(other, store.meta(other.fileId()).orElseThrow());
        try (var files = Files.list(dir)) { assertEquals(2, files.count()); }
        assertEquals(0, store.deleteConversation("dm:an:binh"));
    }
    /** Only Windows can be made to refuse a delete this way. */
    @Test @EnabledOnOs(OS.WINDOWS) void deleteConversationTriesEveryFileAfterAFailure() throws Exception {
        FileStore store = new FileStore(dir);
        var oldest = store(store, "dm:an:binh", "oldest", 1_000);
        var middle = store(store, "dm:an:binh", "middle", 2_000);
        var newest = store(store, "dm:an:binh", "newest", 3_000);
        var share = Set.of(StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE);
        // The newest is tried first and the oldest last, so both failures surround a file that can be removed.
        try (var first = Files.newByteChannel(dir.resolve(newest.fileId() + ".json"), share);
             var last = Files.newByteChannel(dir.resolve(oldest.fileId() + ".json"), share)) {
            IOException failure = assertThrows(IOException.class, () -> store.deleteConversation("dm:an:binh"));
            assertEquals(1, failure.getSuppressed().length);
            assertTrue(failure.getMessage().contains(newest.fileId()), failure.getMessage());
        }
        assertTrue(store.meta(middle.fileId()).isEmpty());
        assertFalse(Files.exists(dir.resolve(middle.fileId() + ".bin")));
        assertTrue(store.meta(newest.fileId()).isPresent());
        assertTrue(store.meta(oldest.fileId()).isPresent());
    }
    @Test void fileNameSanitized() throws Exception {
        var upload = new FileStore(dir).begin(meta(1, "..\\..\\evil.txt"));
        upload.write(0, new byte[]{1});
        assertEquals("evil.txt", upload.complete().fileName());
    }
}
