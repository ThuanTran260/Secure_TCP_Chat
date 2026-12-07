package com.example.securechat.testsupport;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;

/**
 * Small image files for tests. The forged ones only carry a header declaring a size and are not decodable;
 * {@link #real} encodes a genuine picture.
 */
public final class TestImages {
    private TestImages() {}

    /** SOI, an APP0 segment, then one frame header with the given SOF marker declaring the size. */
    public static byte[] jpeg(int sofMarker, int width, int height) {
        ByteBuffer out = ByteBuffer.allocate(2 + 18 + 13 + 2);
        out.putShort((short) 0xFFD8);
        out.putShort((short) 0xFFE0).putShort((short) 16).put(new byte[14]);
        out.put((byte) 0xFF).put((byte) sofMarker).putShort((short) 11).put((byte) 8)
                .putShort((short) height).putShort((short) width).put(new byte[] {1, 1, 0x11, 0});
        out.putShort((short) 0xFFD9);
        return out.array();
    }

    /** {@link #jpeg} with garbage and a stuffed zero between APP0 and the frame header, as libjpeg tolerates. */
    public static byte[] jpegWithStrayBytes(int width, int height) {
        byte[] clean = jpeg(0xC0, width, height);
        int frameHeader = 20; // SOI and the 18-byte APP0 segment
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(clean, 0, frameHeader);
        out.writeBytes(new byte[] {0x12, 0x34, (byte) 0xFF, 0, 0, 2});
        out.write(clean, frameHeader, clean.length - frameHeader);
        return out.toByteArray();
    }

    public static byte[] gif(int width, int height) {
        return ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
                .put("GIF89a".getBytes(StandardCharsets.US_ASCII))
                .putShort((short) width).putShort((short) height).array();
    }

    /** A complete GIF with {@code frames} one-pixel frames on a {@code width} x {@code height} screen. */
    public static byte[] animatedGif(int width, int height, int frames) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(gifScreen(width, height));
        for (int i = 0; i < frames; i++) out.writeBytes(gifFrame(false));
        out.write(0x3B);
        return out.toByteArray();
    }

    /** Signature, logical screen descriptor and a global table of two colours. */
    public static byte[] gifScreen(int width, int height) {
        return ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("GIF89a".getBytes(StandardCharsets.US_ASCII))
                .putShort((short) width).putShort((short) height)
                .put((byte) 0x80).put((byte) 0).put((byte) 0)
                // These bytes are image separators, so a walk that does not skip the table miscounts.
                .put(new byte[] {0x2C, 0x2C, 0x2C, 0x2C, 0x2C, 0x2C}).array();
    }

    /** One decodable 1 x 1 frame, optionally with its own table of two colours. */
    public static byte[] gifFrame(boolean localTable) {
        ByteBuffer out = ByteBuffer.allocate(localTable ? 21 : 15).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 0x2C).putShort((short) 0).putShort((short) 0).putShort((short) 1).putShort((short) 1)
                .put((byte) (localTable ? 0x80 : 0));
        if (localTable) out.put(new byte[] {0x2C, 0x2C, 0x2C, 0x2C, 0x2C, 0x2C});
        out.put((byte) 2).put((byte) 2).put((byte) 0x44).put((byte) 0x01).put((byte) 0);
        return out.array();
    }

    /** A BMP with a 40-byte BITMAPINFOHEADER. */
    public static byte[] bmp(int width, int height) {
        return ByteBuffer.allocate(54).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 'B').put((byte) 'M').putInt(54).putInt(0).putInt(54)
                .putInt(40).putInt(width).putInt(height).array();
    }

    /** A BMP with the old 12-byte BITMAPCOREHEADER and its 16-bit size fields. */
    public static byte[] coreBmp(int width, int height) {
        return ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 'B').put((byte) 'M').putInt(26).putInt(0).putInt(26)
                .putInt(12).putShort((short) width).putShort((short) height).array();
    }

    /** A real encoded picture; {@code format} is an ImageIO name such as png or jpg. */
    public static byte[] real(String format, int width, int height) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, out)) {
                throw new IllegalArgumentException("No writer for " + format);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }
}
