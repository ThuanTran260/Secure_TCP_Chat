package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class MySqlFileStoreTest extends FileStoreContract {
    private Database db;

    @BeforeEach
    void openEmptyDatabase() throws IOException {
        db = MySqlTestDb.open();
        MySqlTestDb.reset(db);
        MySqlTestDb.insertUsers(db, "an", "binh");
    }

    @AfterEach
    void close() {
        if (db != null) db.close();
    }

    @Override
    FileIndex index() {
        return new MySqlFileIndex(db);
    }

    @Test
    void failedInsertDeletesBin() throws IOException {
        FileStore store = new FileStore(dir, new ForwardingFileIndex(index()) {
            @Override public void insert(FileStore.FileMeta meta, long uploadedAt) throws IOException {
                throw new IOException("insert refused");
            }
        });
        FileStore.FileMeta meta = meta(DM, "a.png");

        IOException failure = assertThrows(IOException.class, () -> upload(store, meta));

        assertEquals("insert refused", failure.getMessage());
        assertFalse(Files.exists(dir.resolve(meta.fileId() + ".bin")));
        assertFalse(Files.exists(dir.resolve(meta.fileId() + ".part")));
        assertEquals(Optional.empty(), store.meta(meta.fileId()));
        assertEquals(Set.of(), index().ids());
    }

    /** The row can be committed although the insert reports a failure; the content must then stay. */
    @Test
    void insertThatCommitsAndThenThrowsKeepsTheFile() throws IOException {
        FileStore store = new FileStore(dir, new ForwardingFileIndex(index()) {
            @Override public void insert(FileStore.FileMeta meta, long uploadedAt) throws IOException {
                super.insert(meta, uploadedAt);
                throw new IOException("connection lost after commit");
            }
        });

        FileStore.FileMeta meta = upload(store, meta(DM, "a.png"));

        assertEquals(List.of(meta), store.list(DM, 10).stream().map(FileStore.StoredFile::meta).toList());
        assertEquals(Optional.of(meta), open().meta(meta.fileId()));
        try (var in = open().open(meta.fileId())) {
            assertArrayEquals(new byte[] {7, 8, 9}, in.readAllBytes());
        }
    }

    /** The server may still be committing when the client gives up; the check has to wait for the outcome. */
    @Test
    void insertStillCommittingKeepsTheFile() throws Exception {
        List<Thread> commits = new ArrayList<>();
        FileStore store = new FileStore(dir, new ForwardingFileIndex(index()) {
            @Override public void insert(FileStore.FileMeta meta, long uploadedAt) throws IOException {
                commits.add(MySqlTestDb.commitLater(c -> {
                    MySqlFileIndex.insertRow(c, meta, uploadedAt);
                    return null;
                }, Duration.ofSeconds(1)));
                throw new IOException("read timed out");
            }
        });
        try {
            FileStore.FileMeta meta = upload(store, meta(DM, "a.png"));

            assertEquals(Optional.of(meta), open().meta(meta.fileId()));
        } finally {
            for (Thread commit : commits) commit.join();
        }
    }

    /** With neither answer the content stays; the next start sets it aside if there is no row. */
    @Test
    void failedInsertAndLookupKeepTheContent() throws IOException {
        FileStore.FileMeta meta = meta(DM, "a.png");
        FileStore store = new FileStore(dir, new ForwardingFileIndex(index()) {
            @Override public void insert(FileStore.FileMeta refused, long uploadedAt) throws IOException {
                throw new IOException("insert refused");
            }

            @Override public boolean stored(String fileId) throws IOException {
                throw new IOException("lookup refused");
            }
        });

        LogCapture log = LogCapture.attach(ChatServer.LOG);
        UnconfirmedWriteException failure;
        try {
            failure = assertThrows(UnconfirmedWriteException.class, () -> upload(store, meta));
        } finally {
            log.detach();
        }

        assertTrue(log.messages().stream().anyMatch(line -> line.contains(meta.fileId())
                && line.contains("IOException: lookup refused")), log.messages().toString());
        assertEquals("insert refused", failure.getMessage());
        assertEquals(List.of("lookup refused"),
                Arrays.stream(failure.getSuppressed()).map(Throwable::getMessage).toList());
        assertTrue(Files.exists(dir.resolve(meta.fileId() + ".bin")));
    }

    /** Ties on the stored time are broken by insertion order, whatever the file ids are. */
    @Test
    void sameMillisecondListsLatestInsertFirst() throws IOException {
        FileStore.FileMeta first = meta("bbbbbbbb-0000-0000-0000-000000000000", DM, "first");
        FileStore.FileMeta second = meta("cccccccc-0000-0000-0000-000000000000", DM, "second");
        FileStore.FileMeta third = meta("aaaaaaaa-0000-0000-0000-000000000000", DM, "third");
        for (FileStore.FileMeta meta : List.of(first, second, third)) index().insert(meta, 1_234_567_890_123L);

        assertEquals(List.of(
                        new FileStore.StoredFile(third, 1_234_567_890_123L),
                        new FileStore.StoredFile(second, 1_234_567_890_123L),
                        new FileStore.StoredFile(first, 1_234_567_890_123L)),
                index().list(DM, 10));
    }
}
