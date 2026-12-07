package com.example.securechat.gui;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AvatarImagesTest {
    /** 640x480 picture: left third red, centre third green, right third blue. */
    private static byte[] stripedJpeg() throws IOException {
        BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.RED); g.fillRect(0, 0, 214, 480);
        g.setColor(Color.GREEN); g.fillRect(214, 0, 212, 480);
        g.setColor(Color.BLUE); g.fillRect(426, 0, 214, 480);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpg", out));
        return out.toByteArray();
    }

    @Test void landscapeJpegBecomesCentreCropped128PngSquare() throws IOException {
        byte[] png = AvatarImages.toAvatarPng(stripedJpeg());
        BufferedImage result = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(128, result.getWidth());
        assertEquals(128, result.getHeight());
        // PNG signature proves the encoded format.
        assertEquals((byte) 0x89, png[0]);
        assertEquals('P', png[1]);
        // The 480px square cut from the middle spans x 80..560, so the red/blue edges
        // are mostly cropped away and green dominates the centre.
        assertGreen(result, 64, 64);
        // Distinguishes a crop from a plain squash: cropped x=40 maps to source x~230 (green) but a squash
        // would map it to x=200 (red); likewise cropped x=88 is source x~410 (green) vs squashed x=440 (blue).
        assertGreen(result, 40, 64);
        assertGreen(result, 88, 64);
    }

    @Test void portraitInputIsCentreCroppedToSquare() throws IOException {
        // 100x300: red top third, green middle third, blue bottom third; the centre square is all green.
        BufferedImage tall = new BufferedImage(100, 300, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = tall.createGraphics();
        g.setColor(Color.RED); g.fillRect(0, 0, 100, 100);
        g.setColor(Color.GREEN); g.fillRect(0, 100, 100, 100);
        g.setColor(Color.BLUE); g.fillRect(0, 200, 100, 100);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(tall, "png", out);
        BufferedImage result = ImageIO.read(new ByteArrayInputStream(AvatarImages.toAvatarPng(out.toByteArray())));
        assertEquals(128, result.getWidth());
        assertEquals(128, result.getHeight());
        // A squash would show red near the top and blue near the bottom.
        assertGreen(result, 64, 6);
        assertGreen(result, 64, 64);
        assertGreen(result, 64, 121);
    }

    private static void assertGreen(BufferedImage image, int x, int y) {
        Color c = new Color(image.getRGB(x, y));
        assertTrue(c.getGreen() > 150 && c.getRed() < 100 && c.getBlue() < 100, "pixel (" + x + "," + y + ") should be green: " + c);
    }

    @Test void nonImageBytesAreRejected() {
        assertThrows(IOException.class, () -> AvatarImages.toAvatarPng("not an image".getBytes()));
        assertThrows(IOException.class, () -> AvatarImages.toAvatarPng(new byte[0]));
    }

    @Test void coverIsThreeToOne() throws IOException {
        BufferedImage wide = new BufferedImage(4000, 1000, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = wide.createGraphics();
        // The centred 3000x1000 crop removes exactly the two red 500px bands.
        g.setColor(Color.RED); g.fillRect(0, 0, 4000, 1000);
        g.setColor(Color.GREEN); g.fillRect(500, 0, 3000, 1000);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(wide, "jpg", out));
        byte[] png = AvatarImages.toCoverPng(out.toByteArray());
        BufferedImage result = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals((byte) 0x89, png[0]);
        assertEquals(960, result.getWidth());
        assertEquals(320, result.getHeight());
        assertGreen(result, 4, 160);
        assertGreen(result, 955, 160);
    }

    @Test void coverStepsDownWhenTooLarge() throws IOException {
        BufferedImage noise = new BufferedImage(3000, 1000, BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(7);
        for (int y = 0; y < 1000; y++) {
            for (int x = 0; x < 3000; x++) noise.setRGB(x, y, random.nextInt(0x1000000));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(noise, "png", out));
        byte[] png = AvatarImages.toCoverPng(out.toByteArray());
        BufferedImage result = ImageIO.read(new ByteArrayInputStream(png));
        assertTrue(result.getWidth() < 960, "width " + result.getWidth());
        assertEquals(result.getWidth(), 3 * result.getHeight());
        assertTrue(png.length <= 512 * 1024, "bytes " + png.length);
    }

    @Test void coverRejectsNonImage() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> AvatarImages.toCoverPng("not an image".getBytes()));
        assertEquals("Không thể dùng ảnh này làm ảnh bìa", error.getMessage());
    }
}
