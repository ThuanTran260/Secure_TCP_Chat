package com.example.securechat.testsupport;

import java.nio.ByteBuffer;
import java.util.Random;

/**
 * Builds byte arrays that start with a valid PNG signature and IHDR chunk of the requested size,
 * followed by filler. They are not decodable images; they only satisfy the server's header check.
 */
public final class TestPng {
    private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private TestPng() {}

    /** A header-valid PNG-like blob of {@code totalLength} bytes (at least 33) declaring {@code width} x {@code height}. */
    public static byte[] bytes(int width, int height, int totalLength) {
        if (totalLength < 33) throw new IllegalArgumentException("Too short for signature + IHDR");
        byte[] data = new byte[totalLength];
        new Random(84).nextBytes(data);
        ByteBuffer header = ByteBuffer.wrap(data);
        header.put(SIGNATURE);
        header.putInt(13);
        header.put(new byte[] {'I', 'H', 'D', 'R'});
        header.putInt(width);
        header.putInt(height);
        return data;
    }

    /** A valid 128 x 128 header of the given length. */
    public static byte[] bytes(int totalLength) {
        return bytes(128, 128, totalLength);
    }
}
