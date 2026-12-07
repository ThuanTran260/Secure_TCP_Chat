package com.example.securechat.server;

import com.example.securechat.testsupport.TestImages;
import com.example.securechat.testsupport.TestPng;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class ImageHeadersTest {
    @TempDir Path dir;

    private Optional<ImageHeaders.Size> read(byte[] data) throws IOException {
        return ImageHeaders.read(Files.write(dir.resolve("image"), data));
    }

    private static Optional<ImageHeaders.Size> size(int width, int height) {
        return Optional.of(new ImageHeaders.Size(width, height));
    }

    @Test void readsPng() throws Exception {
        assertEquals(size(16000, 12000), read(TestPng.bytes(16000, 12000, 33)));
        assertEquals(size(7, 5), read(TestImages.real("png", 7, 5)));
    }

    @Test void readsJpegFrameHeaderAfterOtherSegments() throws Exception {
        assertEquals(size(9000, 8000), read(TestImages.jpeg(0xC0, 9000, 8000)));
        assertEquals(size(65535, 40000), read(TestImages.jpeg(0xC2, 65535, 40000)));
        assertEquals(size(31, 17), read(TestImages.jpeg(0xCF, 31, 17)));
        assertEquals(size(7, 5), read(TestImages.real("jpg", 7, 5)));
    }

    @Test void jpegTableMarkersAreNotFrameHeaders() throws Exception {
        // DHT, JPG and DAC share the SOF number range; none of them declares a size.
        for (int marker : new int[] {0xC4, 0xC8, 0xCC}) {
            byte[] data = TestImages.jpeg(marker, 20, 10);
            assertThrows(IllegalStateException.class, () -> read(data), "marker " + marker);
        }
    }

    @Test void jpegFillAndStrayBytesAreSkippedLikeLibjpeg() throws Exception {
        // 0xFF fill bytes, garbage and a stuffed zero (FF00) may all precede a marker; libjpeg discards them.
        for (byte[] data : new byte[][] {
                {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xC0, 0, 7, 8, 0, 3, 0, 4},
                {(byte) 0xFF, (byte) 0xD8, 0x12, (byte) 0xFF, (byte) 0xC0, 0, 7, 8, 0, 3, 0, 4},
                {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 0, 2, (byte) 0xFF, (byte) 0xC0, 0, 7, 8, 0, 3, 0, 4},
                {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xFF, 0, 0x55, (byte) 0xFF, (byte) 0xC0, 0, 7, 8, 0, 3, 0, 4}}) {
            assertEquals(size(4, 3), read(data), Arrays.toString(data));
        }
        assertEquals(size(9000, 9000), read(TestImages.jpegWithStrayBytes(9000, 9000)));
        // Nothing but garbage, or image data reached through it, still leaves no size.
        for (byte[] data : new byte[][] {
                {(byte) 0xFF, (byte) 0xD8, 0x12, 0x34},
                {(byte) 0xFF, (byte) 0xD8, 0x12, (byte) 0xFF, (byte) 0xDA, 0, 2},
                {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, (byte) 0xFF, (byte) 0xD9}}) {
            assertThrows(IllegalStateException.class, () -> read(data), Arrays.toString(data));
        }
    }

    @Test void readsGifAndBmp() throws Exception {
        assertEquals(size(65535, 300), read(TestImages.gif(65535, 300)));
        assertEquals(size(100000, 90000), read(TestImages.bmp(100000, 90000)));
        // A negative height marks a top-down bitmap; MIN_VALUE has no absolute value and stays negative.
        assertEquals(size(10, 10), read(TestImages.bmp(10, -10)));
        assertEquals(size(10, Integer.MIN_VALUE), read(TestImages.bmp(10, Integer.MIN_VALUE)));
        assertEquals(size(-10, 10), read(TestImages.bmp(-10, 10)));
        assertEquals(size(40000, 30), read(TestImages.coreBmp(40000, 30)));
        assertEquals(size(7, 5), read(TestImages.real("gif", 7, 5)));
        assertEquals(size(7, 5), read(TestImages.real("bmp", 7, 5)));
    }

    @Test void countsEveryGifFrame() throws Exception {
        assertEquals(frames(65), read(TestImages.animatedGif(1000, 800, 65)));
        assertEquals(frames(1), read(TestImages.animatedGif(1000, 800, 1)));
        assertEquals(frames(1), read(TestImages.animatedGif(1000, 800, 0)), "No frame counts as one");
    }

    @Test void gifExtensionsAndColourTablesBetweenFramesAreSkipped() throws Exception {
        // Graphic control, a comment in two blocks and the looping application extension; the 0x2C bytes
        // inside them are data, not frames.
        byte[] control = {0x21, (byte) 0xF9, 4, 0, 0x2C, 0x2C, 0, 0};
        byte[] comment = {0x21, (byte) 0xFE, 2, 0x2C, 0x2C, 1, 0x2C, 0};
        byte[] loop = {0x21, (byte) 0xFF, 11, 'N', 'E', 'T', 'S', 'C', 'A', 'P', 'E', '2', '.', '0', 3, 1, 0x2C, 0, 0};
        assertEquals(frames(3), read(concat(TestImages.gifScreen(1000, 800), loop, control, TestImages.gifFrame(true),
                comment, control, TestImages.gifFrame(false), comment, TestImages.gifFrame(true), new byte[] {0x3B})));
    }

    @Test void emptyFirstApplicationBlockDoesNotEndTheExtension() throws Exception {
        // JavaFX reads past this empty block, so the frames behind it are loaded by viewers.
        byte[] odd = {0x21, (byte) 0xFF, 0, 1, 7, 0};
        assertEquals(frames(2), read(concat(TestImages.gifScreen(1000, 800), TestImages.gifFrame(false), odd,
                TestImages.gifFrame(false), new byte[] {0x3B})));
    }

    @Test void truncatedOrDamagedGifCountsTheFramesBeforeTheBreak() throws Exception {
        byte[] two = concat(TestImages.gifScreen(1000, 800), TestImages.gifFrame(false), TestImages.gifFrame(false));
        assertEquals(frames(2), read(two));
        assertEquals(frames(2), read(Arrays.copyOf(two, two.length - 3)), "Cut inside the second frame");
        assertEquals(frames(2), read(concat(two, new byte[] {0x21})));
        assertEquals(frames(2), read(concat(two, new byte[] {0x21, (byte) 0xFE, 9, 1})));
        assertEquals(frames(2), read(concat(two, new byte[] {0x7A}, TestImages.gifFrame(false))));
        assertEquals(frames(2), read(concat(two, new byte[] {0x3B}, TestImages.gifFrame(false))));
        assertEquals(frames(1), read(Arrays.copyOf(two, 10)), "Only the screen size is left");
    }

    private static Optional<ImageHeaders.Size> frames(int count) {
        return Optional.of(new ImageHeaders.Size(1000, 800, count));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }

    @Test void unknownContentHasNoSize() throws Exception {
        assertEquals(Optional.empty(), read("hello, not a picture".getBytes(StandardCharsets.UTF_8)));
        assertEquals(Optional.empty(), read(new byte[] {1}));
        assertEquals(Optional.empty(), read(new byte[] {(byte) 0x89, 'P', 'N', 'G'}));
    }

    @Test void knownSignatureWithUnreadableHeaderIsRefused() throws Exception {
        byte[] notIhdr = TestPng.bytes(10, 10, 33);
        notIhdr[12] = 'X';
        for (byte[] data : new byte[][] {
                Arrays.copyOf(TestPng.bytes(10, 10, 33), 20),
                notIhdr,
                {(byte) 0xFF, (byte) 0xD8},
                {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x10, 0},
                {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9},
                Arrays.copyOf(TestImages.gif(10, 10), 8),
                Arrays.copyOf(TestImages.bmp(10, 10), 20),
                "BM is only text".getBytes(StandardCharsets.US_ASCII)}) {
            assertThrows(IllegalStateException.class, () -> read(data), Arrays.toString(data));
        }
    }
}
