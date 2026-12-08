package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Behaviour every {@link FileStore} metadata backend must share. */
abstract class FileStoreContract {
    static final String DM = "dm:an:binh";
    private static final String OTHER = "dm:an:chi";
    private static final byte[] BYTES = {7, 8, 9};

    @TempDir Path dir;

    /** A new index over the current backend. */
    abstract FileIndex index() throws IOException;

    /** A store over the current backend; calling it again simulates a restart. */
    FileStore open() throws IOException {
        return new FileStore(dir, index());
    }

    static FileStore.FileMeta meta(String id, String conversation, String name) {
        return new FileStore.FileMeta(id, conversation, "an", name, "image/png", BYTES.length, "image", "Đà Lạt 😀");
    }

    static FileStore.FileMeta meta(String conversation, String name) {
        return meta(UUID.randomUUID().toString(), conversation, name);
    }

    static FileStore.FileMeta upload(FileStore store, FileStore.FileMeta meta) throws IOException {
        FileStore.Upload upload = store.begin(meta);
        upload.write(0, BYTES);
        return upload.complete();
    }

    private static List<FileStore.FileMeta> metas(List<FileStore.StoredFile> files) {
        return files.stream().map(FileStore.StoredFile::meta).toList();
    }

    private Path bin(FileStore.FileMeta meta) {
        return dir.resolve(meta.fileId() + ".bin");
    }

    @Test
    void completeListDeleteAcrossRestart() throws IOException {
        long before = System.currentTimeMillis();
        FileStore store = open();
        FileStore.FileMeta first = upload(store, meta(DM, "ảnh một.png"));
        FileStore.FileMeta second = upload(store, new FileStore.FileMeta(UUID.randomUUID().toString(), DM, "binh",
                "notes.txt", null, BYTES.length, null, null));
        long after = System.currentTimeMillis();
        List<FileStore.StoredFile> listed = store.list(DM, 10);

        FileStore reopened = open();

        assertEquals(Optional.of(first), reopened.meta(first.fileId()));
        assertEquals(Optional.of(second), reopened.meta(second.fileId()));
        assertEquals(listed, reopened.list(DM, 10));
        for (FileStore.StoredFile file : listed) {
            // File times may come from a coarser clock than currentTimeMillis.
            assertTrue(file.uploadedAt() >= before - 2_000 && file.uploadedAt() <= after + 2_000,
                    "uploadedAt " + file.uploadedAt() + " not between " + before + " and " + after);
        }
        assertEquals(List.of(), reopened.list(DM, 0));
        assertEquals(List.of(), reopened.list(DM, -1));
        try (var in = reopened.open(first.fileId())) {
            assertArrayEquals(BYTES, in.readAllBytes());
        }

        assertTrue(reopened.delete(first.fileId()));
        assertFalse(reopened.delete(first.fileId()));

        FileStore afterDelete = open();
        assertEquals(Optional.empty(), afterDelete.meta(first.fileId()));
        assertEquals(List.of(second), metas(afterDelete.list(DM, 10)));
        assertFalse(Files.exists(bin(first)));
        assertEquals(Set.of(second.fileId()), index().ids());
        assertEquals(0, afterDelete.danglingRows());
    }

    @Test
    void listNewestFirstEvenWithinOneMillisecond() throws IOException {
        // The JSON index breaks equal file times by file id, so the ids here descend as the uploads go on.
        FileStore store = open();
        FileStore.FileMeta first = upload(store, meta("cccccccc-0000-0000-0000-000000000000", DM, "first"));
        FileStore.FileMeta second = upload(store, meta("bbbbbbbb-0000-0000-0000-000000000000", DM, "second"));
        FileStore.FileMeta third = upload(store, meta("aaaaaaaa-0000-0000-0000-000000000000", DM, "third"));

        assertEquals(List.of(third, second, first), metas(open().list(DM, 10)));
        assertEquals(List.of(third, second), metas(open().list(DM, 2)));
    }

    @Test
    void deleteConversationRemovesOnlyItsRows() throws IOException {
        FileStore store = open();
        FileStore.FileMeta first = upload(store, meta(DM, "first"));
        FileStore.FileMeta second = upload(store, meta(DM, "second"));
        FileStore.FileMeta other = upload(store, meta(OTHER, "other"));

        assertEquals(2, store.deleteConversation(DM));

        assertEquals(Set.of(other.fileId()), index().ids());
        assertFalse(Files.exists(bin(first)));
        assertFalse(Files.exists(bin(second)));
        FileStore reopened = open();
        assertEquals(List.of(), reopened.list(DM, 10));
        assertEquals(Optional.of(other), reopened.meta(other.fileId()));
        assertEquals(0, reopened.deleteConversation(DM));
    }

    @Test
    void orphanBinSweptAtStart() throws IOException {
        FileStore.FileMeta stored = upload(open(), meta(DM, "kept"));
        Path orphan = Files.write(dir.resolve(UUID.randomUUID() + ".bin"), BYTES);
        Path part = Files.write(dir.resolve(UUID.randomUUID() + ".part"), BYTES);
        List<Path> foreign = new ArrayList<>();
        for (String name : List.of(".store-id", "notes.bin", "1-1-1-1-1.bin", "readme.txt")) {
            foreign.add(Files.write(dir.resolve(name), BYTES));
        }

        FileStore reopened = open();

        assertFalse(Files.exists(orphan));
        assertArrayEquals(BYTES, Files.readAllBytes(dir.resolve("orphaned").resolve(orphan.getFileName())));
        assertFalse(Files.exists(part));
        for (Path file : foreign) assertTrue(Files.exists(file), file.toString());
        assertTrue(Files.exists(bin(stored)));
        assertEquals(Optional.of(stored), reopened.meta(stored.fileId()));
        assertEquals(0, reopened.danglingRows());
    }

    @Test
    void orphanWithATakenNameIsKeptBesideTheEarlierOne() throws IOException {
        String name = UUID.randomUUID() + ".bin";
        for (byte[] content : List.of(new byte[] {1}, new byte[] {2}, new byte[] {3})) {
            Files.write(dir.resolve(name), content);
            open();
        }

        Path orphaned = dir.resolve("orphaned");
        assertArrayEquals(new byte[] {1}, Files.readAllBytes(orphaned.resolve(name)));
        assertArrayEquals(new byte[] {2}, Files.readAllBytes(orphaned.resolve(name + ".1")));
        assertArrayEquals(new byte[] {3}, Files.readAllBytes(orphaned.resolve(name + ".2")));
    }

    @Test
    void movedOrphansAreWarnedOnceWithTheCountOnly() throws IOException {
        Files.write(dir.resolve(UUID.randomUUID() + ".bin"), BYTES);
        Files.write(dir.resolve(UUID.randomUUID() + ".bin"), BYTES);

        LogCapture log = LogCapture.attach(ChatServer.LOG);
        try {
            open();
            // The folder they were moved to is not swept again.
            open();
        } finally {
            log.detach();
        }

        assertEquals(List.of("[WARN] 2 stored files without an index entry were moved to orphaned/"), log.messages());
    }

    @Test
    void rowWithoutBinHidden() throws IOException {
        FileStore store = open();
        FileStore.FileMeta older = upload(store, meta("bbbbbbbb-0000-0000-0000-000000000000", DM, "older"));
        FileStore.FileMeta lost = upload(store, meta("aaaaaaaa-0000-0000-0000-000000000000", DM, "lost"));
        Files.delete(bin(lost));

        List<LogRecord> warnings = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) {
                if (record.getLevel() == Level.WARNING) warnings.add(record);
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        ChatServer.LOG.addHandler(handler);
        FileStore reopened;
        try {
            reopened = open();
        } finally {
            ChatServer.LOG.removeHandler(handler);
        }

        assertEquals(1, reopened.danglingRows());
        assertEquals(1, warnings.size());
        String warning = warnings.get(0).getMessage();
        assertTrue(warning.contains(" 1 "), warning);
        assertFalse(warning.contains(lost.fileId()) || warning.contains("lost"), warning);
        assertEquals(Optional.empty(), reopened.meta(lost.fileId()));
        assertEquals(List.of(older), metas(reopened.list(DM, 10)));
        // A hidden entry must not take a place from a file that can be shown.
        assertEquals(List.of(older), metas(reopened.list(DM, 1)));
        assertThrows(IllegalArgumentException.class, () -> reopened.begin(lost));
        assertFalse(reopened.delete(lost.fileId()));
        assertEquals(1, reopened.deleteConversation(DM));
        assertEquals(Set.of(lost.fileId()), index().ids());
        assertEquals(lost, index().find(lost.fileId()).orElseThrow().meta());
    }

    @Test
    void secondInsertOfAnIdFailsAndKeepsTheEntry() throws IOException {
        FileStore.FileMeta stored = upload(open(), meta(DM, "original"));
        FileStore.FileMeta impostor = meta(stored.fileId(), OTHER, "impostor");

        assertThrows(IOException.class, () -> index().insert(impostor, 5));

        assertEquals(stored, index().find(stored.fileId()).orElseThrow().meta());
    }

    @Test
    void failedRemoveKeepsTheFile() throws IOException {
        FileStore.FileMeta stored = upload(open(), meta(DM, "stays"));
        FileStore failing = new FileStore(dir, new ForwardingFileIndex(index()) {
            @Override public boolean remove(String fileId) throws IOException {
                throw new IOException("remove refused");
            }
        });

        assertThrows(IOException.class, () -> failing.delete(stored.fileId()));

        assertTrue(Files.exists(bin(stored)));
        assertEquals(Optional.of(stored), open().meta(stored.fileId()));
    }

    @Test
    void longNameIsCutBetweenCodePoints() throws IOException {
        String head = "a".repeat(119);
        // The emoji takes positions 119 and 120, so it does not fit and is dropped whole.
        FileStore.FileMeta straddling = upload(open(), meta(DM, head + "\uD83D\uDE00.png"));
        // One position earlier it fits and is kept whole.
        String fitting = "a".repeat(118) + "\uD83D\uDE00";
        FileStore.FileMeta kept = upload(open(), meta(DM, fitting + ".png"));

        assertEquals(head, straddling.fileName());
        assertEquals(fitting, kept.fileName());
        assertEquals(Optional.of(straddling), open().meta(straddling.fileId()));
        assertEquals(Optional.of(kept), open().meta(kept.fileId()));
    }

    @Test
    void unreadableIndexAtStartTouchesNothing() throws IOException {
        FileStore.FileMeta stored = upload(open(), meta(DM, "kept"));
        Path unknown = Files.write(dir.resolve(UUID.randomUUID() + ".bin"), BYTES);
        Path part = Files.write(dir.resolve(UUID.randomUUID() + ".part"), BYTES);
        FileIndex failing = new ForwardingFileIndex(index()) {
            @Override public Set<String> ids() throws IOException {
                throw new IOException("ids refused");
            }
        };

        IOException failure = assertThrows(IOException.class, () -> new FileStore(dir, failing));

        assertEquals("ids refused", failure.getMessage());
        assertTrue(Files.exists(bin(stored)));
        assertTrue(Files.exists(unknown));
        assertTrue(Files.exists(part));
        assertFalse(Files.exists(dir.resolve("orphaned")));
    }

    /** Passes every call on, so a test can break one of them. */
    static class ForwardingFileIndex implements FileIndex {
        private final FileIndex target;

        ForwardingFileIndex(FileIndex target) {
            this.target = target;
        }

        @Override public void insert(FileStore.FileMeta meta, long uploadedAt) throws IOException {
            target.insert(meta, uploadedAt);
        }

        @Override public Optional<FileStore.StoredFile> find(String fileId) throws IOException {
            return target.find(fileId);
        }

        @Override public boolean stored(String fileId) throws IOException {
            return target.stored(fileId);
        }

        @Override public List<FileStore.StoredFile> list(String conversationId, int limit) throws IOException {
            return target.list(conversationId, limit);
        }

        @Override public boolean remove(String fileId) throws IOException {
            return target.remove(fileId);
        }

        @Override public Set<String> ids() throws IOException {
            return target.ids();
        }
    }
}
