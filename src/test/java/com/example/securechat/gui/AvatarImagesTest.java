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
        Color centre = new Color(result.getRGB(64, 64));
        assertTrue(centre.getGreen() > 150 && centre.getRed() < 100 && centre.getBlue() < 100, "centre should be green: " + centre);
    }

    @Test void portraitInputIsAlsoSquared() throws IOException {
        BufferedImage tall = new BufferedImage(100, 300, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(tall, "png", out);
        BufferedImage result = ImageIO.read(new ByteArrayInputStream(AvatarImages.toAvatarPng(out.toByteArray())));
        assertEquals(128, result.getWidth());
        assertEquals(128, result.getHeight());
    }

    @Test void nonImageBytesAreRejected() {
        assertThrows(IOException.class, () -> AvatarImages.toAvatarPng("not an image".getBytes()));
        assertThrows(IOException.class, () -> AvatarImages.toAvatarPng(new byte[0]));
    }
}
