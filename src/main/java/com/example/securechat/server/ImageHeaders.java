package com.example.securechat.server;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;

/**
 * Reads the size an image file declares in its header, for the formats viewers' clients can decode (PNG,
 * JPEG, GIF, BMP), and how many frames a GIF holds. Nothing is decoded, so a file claiming huge dimensions
 * costs no memory here.
 */
final class ImageHeaders {
    /** {@code frames} is 1 for every format but an animated GIF. */
    record Size(int width, int height, int frames) {
        Size(int width, int height) {
            this(width, height, 1);
        }
    }

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8};
    private static final byte[] GIF87 = "GIF87a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GIF89 = "GIF89a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] BMP = {'B', 'M'};
    private static final int IHDR_TYPE = 0x49484452; // "IHDR"
    private static final int BMP_CORE_HEADER = 12;
    private static final int BMP_MIN_INFO_HEADER = 16;

    private ImageHeaders() {}

    /**
     * Empty when the file starts with none of the four signatures. Throws {@link IllegalStateException}
     * when it does but no size can be read from what follows.
     */
    static Optional<Size> read(Path file) throws IOException {
        byte[] head = new byte[PNG.length];
        int length;
        try (var in = Files.newInputStream(file)) {
            length = in.readNBytes(head, 0, head.length);
        }
        try (DataInputStream in = open(file)) {
            if (startsWith(head, length, PNG)) {
                in.skipNBytes(PNG.length);
                return Optional.of(ihdr(in));
            }
            if (startsWith(head, length, JPEG)) return Optional.of(jpeg(in));
            if (startsWith(head, length, GIF87) || startsWith(head, length, GIF89)) return Optional.of(gif(in));
            if (startsWith(head, length, BMP)) return Optional.of(bmp(in));
            return Optional.empty();
        } catch (EOFException e) {
            throw unreadable();
        }
    }

    /** The size a PNG declares; {@link IllegalStateException} when the file is not a readable PNG. */
    static Size png(Path file) throws IOException {
        try (DataInputStream in = open(file)) {
            if (!Arrays.equals(in.readNBytes(PNG.length), PNG)) throw new IllegalStateException("Image is not a PNG");
            return ihdr(in);
        } catch (EOFException e) {
            throw unreadable();
        }
    }

    private static DataInputStream open(Path file) throws IOException {
        return new DataInputStream(new BufferedInputStream(Files.newInputStream(file)));
    }

    /** Reads the first chunk, which follows the signature. */
    private static Size ihdr(DataInputStream in) throws IOException {
        in.skipNBytes(4); // chunk length; the type that follows is what identifies the chunk
        if (in.readInt() != IHDR_TYPE) throw unreadable();
        int width = in.readInt();
        return new Size(width, in.readInt());
    }

    /** Walks the marker segments up to the first frame header (SOF0-SOF15). */
    private static Size jpeg(DataInputStream in) throws IOException {
        in.skipNBytes(JPEG.length);
        while (true) {
            int marker = nextMarker(in);
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) continue; // no length follows
            // Image data or the end before any frame header means there is no size.
            if (marker == 0xD9 || marker == 0xDA) throw unreadable();
            int length = in.readUnsignedShort();
            if (length < 2) throw unreadable();
            // C4, C8 and CC are DHT, JPG and DAC, not frame headers.
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                if (length < 7) throw unreadable();
                in.skipNBytes(1); // sample precision
                int height = in.readUnsignedShort();
                return new Size(in.readUnsignedShort(), height);
            }
            in.skipNBytes(length - 2);
        }
    }

    /**
     * Does what libjpeg's {@code next_marker} does, so this walk and the viewers' decoder find the same frame
     * header: bytes before 0xFF are discarded, further 0xFF are fill bytes, and FF00 is not a marker.
     */
    private static int nextMarker(DataInputStream in) throws IOException {
        int marker;
        do {
            while (in.readUnsignedByte() != 0xFF) {
                // stray byte
            }
            do {
                marker = in.readUnsignedByte();
            } while (marker == 0xFF);
        } while (marker == 0x00);
        return marker;
    }

    /** The logical screen descriptor follows the signature; viewers hold one such screen for every frame. */
    private static Size gif(DataInputStream in) throws IOException {
        in.skipNBytes(GIF89.length);
        ByteBuffer screen = littleEndian(in, 4);
        int width = Short.toUnsignedInt(screen.getShort());
        int height = Short.toUnsignedInt(screen.getShort());
        return new Size(width, height, Math.max(1, gifFrames(in)));
    }

    /**
     * Counts the image descriptors that follow the screen size. The count ends at the trailer, and also where
     * the file is cut off or damaged, because viewers still get the frames before that point.
     */
    private static int gifFrames(DataInputStream in) throws IOException {
        int frames = 0;
        try {
            int packed = in.readUnsignedByte();
            in.skipNBytes(2); // background colour and aspect ratio
            skipColourTable(in, packed);
            while (true) {
                int block = in.read();
                if (block == 0x21) { // extension
                    // The viewers' decoder takes the first block of an application extension even when it is
                    // empty, so an empty one does not end the extension.
                    if (in.readUnsignedByte() == 0xFF) in.skipNBytes(in.readUnsignedByte());
                    skipSubBlocks(in);
                } else if (block == 0x2C) { // image descriptor
                    frames++;
                    in.skipNBytes(8); // position and size
                    skipColourTable(in, in.readUnsignedByte());
                    in.skipNBytes(1); // LZW minimum code size
                    skipSubBlocks(in);
                } else {
                    return frames; // trailer, end of file or a byte no decoder gets past
                }
            }
        } catch (EOFException e) {
            return frames;
        }
    }

    private static void skipColourTable(DataInputStream in, int packed) throws IOException {
        if ((packed & 0x80) != 0) in.skipNBytes(3 << ((packed & 7) + 1));
    }

    private static void skipSubBlocks(DataInputStream in) throws IOException {
        for (int length = in.readUnsignedByte(); length != 0; length = in.readUnsignedByte()) in.skipNBytes(length);
    }

    /** The DIB header follows the 14-byte file header; its own size says how wide the size fields are. */
    private static Size bmp(DataInputStream in) throws IOException {
        in.skipNBytes(14);
        int headerSize = littleEndian(in, 4).getInt();
        if (headerSize == BMP_CORE_HEADER) {
            ByteBuffer size = littleEndian(in, 4);
            return new Size(Short.toUnsignedInt(size.getShort()), Short.toUnsignedInt(size.getShort()));
        }
        if (headerSize < BMP_MIN_INFO_HEADER) throw unreadable();
        ByteBuffer size = littleEndian(in, 8);
        int width = size.getInt();
        // A negative height marks a top-down bitmap. Integer.MIN_VALUE stays negative and is refused.
        return new Size(width, Math.abs(size.getInt()));
    }

    private static ByteBuffer littleEndian(DataInputStream in, int length) throws IOException {
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static boolean startsWith(byte[] head, int length, byte[] signature) {
        return length >= signature.length && Arrays.equals(head, 0, signature.length, signature, 0, signature.length);
    }

    private static IllegalStateException unreadable() {
        return new IllegalStateException("Image header cannot be read");
    }
}
