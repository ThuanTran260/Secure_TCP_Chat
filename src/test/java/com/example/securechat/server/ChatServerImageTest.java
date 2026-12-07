package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.RawTlsClient;
import com.example.securechat.testsupport.TestImages;
import com.example.securechat.testsupport.TestPng;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

/** The pixel limit on every upload of kind {@code image}. */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatServerImageTest extends ServerFeatureTestSupport {
    private static final String ALBUM = "album:an";

    private RawTlsClient an;
    private RawTlsClient binh;
    private String group;

    @BeforeEach void createGroup() throws Exception {
        an = loginReady("an");
        binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.groupCreate("Nhóm", List.of("binh")));
        group = await(an, m -> "group_info".equals(m.getType())).getTo();
    }

    @Test void oversizedPngIsRefusedInAlbumAndGroup() throws Exception {
        byte[] bomb = TestPng.bytes(16000, 16000, 100);
        assertRefused(ALBUM, bomb);
        assertRefused(group, bomb);
        assertNoMessage(binh, m -> "message".equals(m.getType()));
    }

    @Test void exactlySixtyFourMegapixelsIsAccepted() throws Exception {
        byte[] png = TestPng.bytes(8000, 8000, 100);
        assertAccepted(ALBUM, png);
        assertAccepted(group, png);
        assertRefused(group, TestPng.bytes(8000, 8001, 100));
    }

    @Test void oversizedJpegGifAndBmpAreRefused() throws Exception {
        assertRefused(group, TestImages.jpeg(0xC0, 9000, 9000));
        assertRefused("dm:an:binh", TestImages.gif(9000, 9000));
        assertRefused("lobby", TestImages.bmp(9000, 9000));
    }

    @Test void jpegFrameHeaderBehindStrayBytesIsMeasured() throws Exception {
        assertRefused(group, TestImages.jpegWithStrayBytes(9000, 9000));
        assertAccepted(group, TestImages.jpegWithStrayBytes(64, 48));
    }

    @Test void emptyDimensionsAndTruncatedHeadersAreRefused() throws Exception {
        assertRefused(group, TestPng.bytes(0, 10, 100));
        assertRefused(group, TestPng.bytes(10, -1, 100));
        assertRefused(ALBUM, Arrays.copyOf(TestPng.bytes(10, 10, 100), 20));
    }

    @Test void topDownBitmapIsMeasuredByItsAbsoluteHeight() throws Exception {
        assertAccepted(group, TestImages.bmp(2, -2));
        assertRefused(group, TestImages.bmp(9000, -9000));
        assertRefused(group, TestImages.bmp(2, Integer.MIN_VALUE));
        assertRefused(group, TestImages.bmp(-2, 2));
    }

    @Test void everyFrameOfAnAnimatedGifCountsTowardsTheLimit() throws Exception {
        assertAccepted(group, TestImages.animatedGif(1000, 1000, 64));
        assertRefused(group, TestImages.animatedGif(1000, 1000, 65));
        assertRefused(ALBUM, TestImages.animatedGif(1000, 1000, 65));
    }

    @Test void ordinaryImagesAndUnknownFormatsAreAccepted() throws Exception {
        assertAccepted(ALBUM, TestImages.real("png", 64, 48));
        assertAccepted(group, TestImages.real("jpg", 64, 48));
        assertAccepted(group, "<svg/>".getBytes(StandardCharsets.UTF_8));
    }

    private void assertRefused(String conversation, byte[] data) throws Exception {
        String id = upload(conversation, data);
        assertEquals(id, error(an, "FILE_INVALID").getFileId());
        try (var paths = Files.list(dataDir.resolve("files"))) {
            assertEquals(0, paths.filter(p -> p.getFileName().toString().startsWith(id)).count());
        }
    }

    private void assertAccepted(String conversation, byte[] data) throws Exception {
        String id = upload(conversation, data);
        ChatMessage reply = await(an, m -> id.equals(m.getFileId()));
        assertEquals("message", reply.getType(), reply.getContent());
        assertTrue(server.files().meta(id).isPresent());
    }

    private String upload(String conversation, byte[] data) throws Exception {
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, conversation, "a.png", "image/png", data.length, "image"));
        for (int offset = 0, index = 0; offset < data.length; offset += Protocol.FILE_CHUNK_BYTES, index++) {
            byte[] chunk = Arrays.copyOfRange(data, offset, Math.min(data.length, offset + Protocol.FILE_CHUNK_BYTES));
            an.send(ChatMessage.fileChunk(id, index, Base64.getEncoder().encodeToString(chunk)));
        }
        an.send(ChatMessage.fileEnd(id));
        return id;
    }
}
