package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.JsonCodec;
import com.example.securechat.testsupport.RawTlsClient;
import com.example.securechat.testsupport.TestPng;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Photo albums, captions, cover images and photo delete. an and binh are friends; chi is a stranger. */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatServerAlbumTest extends ServerFeatureTestSupport {
    private static final String ALBUM = "album:an";
    private static final int ALBUM_LIMIT = 10 * 1024 * 1024;
    private static final int COVER_LIMIT = 512 * 1024;

    private RawTlsClient an;
    private RawTlsClient binh;
    private RawTlsClient chi;

    @BeforeEach void loginUsers() throws Exception {
        an = loginReady("an");
        binh = loginReady("binh");
        chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
    }

    @Test void ownerUploadsAlbumPhotoWithCaption() throws Exception {
        byte[] png = TestPng.bytes(5000);
        String id = postPhoto("Đà Lạt", png);
        assertNoMessage(binh, m -> "message".equals(m.getType()));
        an.send(ChatMessage.historyRequest(ALBUM));
        error(an, "UNKNOWN_CONVERSATION");
        List<ChatMessage> listed = list(binh);
        assertEquals(1, listed.size());
        assertEquals(id, listed.get(0).getFileId());
        assertEquals("Đà Lạt", listed.get(0).getCaption());
        assertEquals("an", listed.get(0).getFrom());
        assertEquals("image", listed.get(0).getKind());
    }

    @Test void friendDownloadsAlbumPhoto() throws Exception {
        byte[] png = TestPng.bytes(5000);
        String id = postPhoto(null, png);
        binh.send(ChatMessage.fileGet(id));
        assertArrayEquals(png, download(binh, id));
    }

    @Test void strangerCannotListOrDownloadAlbum() throws Exception {
        String id = postPhoto("riêng tư", TestPng.bytes(5000));
        chi.send(ChatMessage.fileListRequest(ALBUM));
        error(chi, "NOT_FRIENDS");
        assertNoMessage(chi, m -> "file_info".equals(m.getType()) || "file_list_end".equals(m.getType()));
        chi.send(ChatMessage.fileGet(id));
        assertEquals(id, error(chi, "NOT_FRIENDS").getFileId());
        assertNoMessage(chi, m -> "file_chunk".equals(m.getType()));
    }

    @Test void unfriendHidesAlbum() throws Exception {
        String id = postPhoto("cũ", TestPng.bytes(5000));
        assertEquals(1, list(binh).size());
        binh.send(ChatMessage.friendRemove("an"));
        await(binh, m -> "friend".equals(m.getType()) && "an".equals(m.getUsername()) && "none".equals(m.getRelation()));
        binh.send(ChatMessage.fileListRequest(ALBUM));
        error(binh, "NOT_FRIENDS");
        assertNoMessage(binh, m -> "file_info".equals(m.getType()) || "file_list_end".equals(m.getType()));
        binh.send(ChatMessage.fileGet(id));
        error(binh, "NOT_FRIENDS");
        assertNoMessage(binh, m -> "file_chunk".equals(m.getType()));
    }

    @Test void nonOwnerCannotUploadToAlbum() throws Exception {
        String id = UUID.randomUUID().toString();
        binh.send(ChatMessage.fileStart(id, ALBUM, "a.png", "image/png", 100, "image", "x"));
        assertEquals(id, error(binh, "NOT_MEMBER").getFileId());
        assertNothingStored(id);
    }

    @Test void albumAcceptsOnlyImages() throws Exception {
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, ALBUM, "a.bin", "application/octet-stream", 100, "file"));
        assertEquals(id, error(an, "FILE_INVALID").getFileId());
        assertNothingStored(id);
    }

    @Test void albumRejectsOverTenMegabytes() throws Exception {
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, ALBUM, "big.png", "image/png", ALBUM_LIMIT + 1L, "image"));
        assertEquals(id, error(an, "FILE_TOO_LARGE").getFileId());
        assertNothingStored(id);
    }

    @Test void captionRules() throws Exception {
        for (String bad : new String[] {"😀".repeat(201), "a\u0007"}) {
            String id = UUID.randomUUID().toString();
            an.send(ChatMessage.fileStart(id, ALBUM, "a.png", "image/png", 100, "image", bad));
            assertEquals(id, error(an, "FILE_INVALID").getFileId());
            assertNothingStored(id);
        }
        String trimmed = postPhoto("  hi  ", TestPng.bytes(100));
        assertEquals("hi", server.files().meta(trimmed).orElseThrow().caption());
        String blank = postPhoto("   ", TestPng.bytes(100));
        assertNull(server.files().meta(blank).orElseThrow().caption());
    }

    @Test void captionOutsideAnAlbumIsIgnored() throws Exception {
        String id = upload(an, "lobby", "a.png", "image", "a\u0007", TestPng.bytes(100));
        await(binh, m -> "message".equals(m.getType()) && id.equals(m.getFileId()));
        assertNull(server.files().meta(id).orElseThrow().caption());
    }

    @Test void longestCaptionFitsEveryLine() throws Exception {
        // The test client's line reader fails on any line over the limit; the assertions make that explicit.
        String caption = "😀".repeat(200);
        String id = upload(an, ALBUM, "ả".repeat(116) + ".png", "image", caption, TestPng.bytes(100));
        assertFits(await(an, m -> "message".equals(m.getType()) && id.equals(m.getFileId())));
        for (RawTlsClient reader : List.of(an, binh)) {
            List<ChatMessage> listed = list(reader);
            assertEquals(1, listed.size());
            assertEquals(caption, listed.get(0).getCaption());
            assertEquals(120, listed.get(0).getFileName().length());
            assertFits(listed.get(0));
        }
    }

    @Test void ownerDeletesAlbumPhoto() throws Exception {
        String id = postPhoto("xóa", TestPng.bytes(5000));
        assertEquals(1, list(binh).size());
        an.send(ChatMessage.fileDelete(id));
        assertEquals(id, await(an, m -> "file_deleted".equals(m.getType())).getFileId());
        assertTrue(list(binh).isEmpty());
        binh.send(ChatMessage.fileGet(id));
        assertEquals(id, error(binh, "FILE_NOT_FOUND").getFileId());
        assertNothingStored(id);
    }

    @Test void deleteRules() throws Exception {
        String photo = postPhoto("giữ", TestPng.bytes(100));
        binh.send(ChatMessage.fileDelete(photo));
        assertEquals(photo, error(binh, "NOT_MEMBER").getFileId());
        assertEquals(List.of(photo), list(binh).stream().map(ChatMessage::getFileId).toList());

        String shared = upload(an, "dm:an:binh", "a.png", "image", null, TestPng.bytes(100));
        await(an, m -> "message".equals(m.getType()) && shared.equals(m.getFileId()));
        an.send(ChatMessage.fileDelete(shared));
        assertEquals(shared, error(an, "FILE_INVALID").getFileId());
        assertTrue(server.files().meta(shared).isPresent());

        String unknown = UUID.randomUUID().toString();
        an.send(ChatMessage.fileDelete(unknown));
        assertEquals(unknown, error(an, "FILE_INVALID").getFileId());
        an.send(ChatMessage.fileDelete(null));
        error(an, "FILE_INVALID");
    }

    @Test void coverUpload() throws Exception {
        byte[] png = TestPng.bytes(960, 320, 5000);
        String id = upload(an, "avatar:an", "cover.png", "cover", null, png);
        await(an, m -> "message".equals(m.getType()) && id.equals(m.getFileId()));
        assertNoMessage(binh, m -> "message".equals(m.getType()));
        assertNoMessage(chi, m -> "message".equals(m.getType()));
        chi.send(ChatMessage.fileGet(id));
        assertArrayEquals(png, download(chi, id));

        for (int[] size : new int[][] {{961, 320}, {960, 321}}) {
            String bad = upload(an, "avatar:an", "cover.png", "cover", null, TestPng.bytes(size[0], size[1], 3000));
            assertEquals(bad, error(an, "FILE_INVALID").getFileId());
            assertNothingStored(bad);
        }
        String big = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(big, "avatar:an", "cover.png", "image/png", COVER_LIMIT + 1L, "cover"));
        assertEquals(big, error(an, "FILE_TOO_LARGE").getFileId());
        String foreign = UUID.randomUUID().toString();
        binh.send(ChatMessage.fileStart(foreign, "avatar:an", "cover.png", "image/png", 100, "cover"));
        assertEquals(foreign, error(binh, "NOT_MEMBER").getFileId());
        assertNothingStored(foreign);
    }

    /** an posts a photo into the own album and waits for the completion notice. */
    private String postPhoto(String caption, byte[] data) throws Exception {
        String id = upload(an, ALBUM, "a.png", "image", caption, data);
        await(an, m -> "message".equals(m.getType()) && id.equals(m.getFileId()));
        return id;
    }

    private String upload(RawTlsClient client, String conversation, String name, String kind, String caption,
                          byte[] data) throws Exception {
        String id = UUID.randomUUID().toString();
        client.send(ChatMessage.fileStart(id, conversation, name, "image/png", data.length, kind, caption));
        for (int offset = 0, index = 0; offset < data.length; offset += Protocol.FILE_CHUNK_BYTES, index++) {
            byte[] chunk = Arrays.copyOfRange(data, offset, Math.min(data.length, offset + Protocol.FILE_CHUNK_BYTES));
            client.send(ChatMessage.fileChunk(id, index, Base64.getEncoder().encodeToString(chunk)));
        }
        client.send(ChatMessage.fileEnd(id));
        return id;
    }

    /** The {@code file_info} lines of an's album as {@code client} receives them. */
    private List<ChatMessage> list(RawTlsClient client) throws Exception {
        client.send(ChatMessage.fileListRequest(ALBUM));
        List<ChatMessage> found = new ArrayList<>();
        while (true) {
            ChatMessage next = await(client, m -> "file_info".equals(m.getType())
                    || "file_list_end".equals(m.getType()) || "error".equals(m.getType()));
            assertNotEquals("error", next.getType(), next.getContent());
            if ("file_list_end".equals(next.getType())) return found;
            found.add(next);
        }
    }

    private byte[] download(RawTlsClient client, String id) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            ChatMessage m = await(client, next -> id.equals(next.getFileId())
                    && ("file_chunk".equals(next.getType()) || "file_end".equals(next.getType())));
            if ("file_end".equals(m.getType())) return out.toByteArray();
            out.writeBytes(Base64.getDecoder().decode(m.getData()));
        }
    }

    private static void assertFits(ChatMessage message) {
        assertTrue(Protocol.fitsLine(JsonCodec.encode(message)), message.getType());
    }

    private void assertNothingStored(String id) throws Exception {
        try (var paths = Files.list(dataDir.resolve("files"))) {
            assertEquals(0, paths.filter(p -> p.getFileName().toString().startsWith(id)).count());
        }
    }
}
