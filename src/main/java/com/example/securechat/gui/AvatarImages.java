package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javafx.application.Platform;
import javafx.scene.image.Image;
import javafx.scene.layout.StackPane;
import javax.imageio.ImageIO;

/**
 * Avatar photos: crops/scales picked images to the 128x128 PNG that is uploaded, and loads other
 * users' avatars through {@link MediaCache}. Instances are used from the JavaFX thread only.
 */
public final class AvatarImages {
    static final int SIZE = 128;
    private final ChatClient client;
    private final MediaCache cache;
    private final List<Runnable> loadListeners = new ArrayList<>();
    /** Decoded photos by file id; a null value marks an image that failed to load, so it is not retried. */
    private final Map<String, Image> loaded = new HashMap<>();
    private final Set<String> pending = new HashSet<>();

    public AvatarImages(ChatClient client, MediaCache cache, Runnable onLoaded) {
        this.client = client; this.cache = cache; loadListeners.add(onLoaded);
    }

    /** Centre-crops {@code data} to a square, scales it to 128x128 and encodes it as PNG. */
    public static byte[] toAvatarPng(byte[] data) throws IOException {
        BufferedImage source = ImageIO.read(new ByteArrayInputStream(data));
        if (source == null) throw new IOException("Tệp không phải ảnh hợp lệ");
        int side = Math.min(source.getWidth(), source.getHeight());
        BufferedImage square = source.getSubimage((source.getWidth() - side) / 2, (source.getHeight() - side) / 2, side, side);
        BufferedImage current = copy(square);
        // Halve repeatedly so a large photo is not aliased by a single big downscale.
        while (current.getWidth() >= SIZE * 2) current = scale(current, current.getWidth() / 2);
        current = scale(current, SIZE);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(current, "png", out)) throw new IOException("Không thể mã hóa ảnh PNG");
        return out.toByteArray();
    }

    private static BufferedImage copy(BufferedImage image) { return scale(image, image.getWidth()); }

    private static BufferedImage scale(BufferedImage image, int size) {
        BufferedImage result = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(image, 0, 0, size, size, null);
        } finally { g.dispose(); }
        return result;
    }

    /** Registers another view to redraw whenever an avatar photo finishes loading (FX thread). */
    public void addLoadListener(Runnable listener) { loadListeners.add(Objects.requireNonNull(listener)); }

    /** The decoded photo, or null when there is none yet (missing, still downloading or unreadable). */
    public Image image(String fileId) {
        if (fileId == null || fileId.isBlank()) return null;
        if (loaded.containsKey(fileId)) return loaded.get(fileId);
        if (pending.add(fileId)) download(fileId);
        return null;
    }

    private void download(String fileId) {
        try {
            cache.get(client, fileId, "avatar.png").whenComplete((path, error) -> Platform.runLater(() -> {
                pending.remove(fileId);
                Image image = null;
                if (error == null && path != null) {
                    Image candidate = new Image(path.toUri().toString(), SIZE, SIZE, false, true, false);
                    if (!candidate.isError()) image = candidate;
                }
                loaded.put(fileId, image);
                if (image != null) List.copyOf(loadListeners).forEach(Runnable::run);
            }));
        } catch (RuntimeException invalidId) {
            pending.remove(fileId);
            loaded.put(fileId, null);
        }
    }

    /** Avatar with the photo when available, otherwise the letter circle for the display name. */
    public StackPane avatar(String username, String displayName, String fileId, double size) {
        return Avatars.of(username, displayName, image(fileId), size);
    }

    /** Avatar for a user as currently known to {@code state}. */
    public StackPane avatar(ChatState state, String username, double size) {
        String fileId = state.person(username).map(ChatState.Person::avatarFileId).orElse(null);
        return avatar(username, state.displayName(username), fileId, size);
    }
}
