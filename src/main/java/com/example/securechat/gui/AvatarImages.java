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
 * Profile photos: crops/scales picked images to the PNGs that are uploaded (128x128 avatar, 3:1 cover),
 * and loads other users' avatars through {@link MediaCache}. Instances are used from the JavaFX thread only.
 */
public final class AvatarImages {
    static final int SIZE = 128;
    /** Cover widths tried from the largest; the height is a third of the width. */
    private static final int[] COVER_WIDTHS = {960, 840, 720, 600, 480};
    static final String COVER_ERROR = "Không thể dùng ảnh này làm ảnh bìa";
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
        while (current.getWidth() >= SIZE * 2) current = scale(current, current.getWidth() / 2, current.getHeight() / 2);
        return png(scale(current, SIZE, SIZE));
    }

    /**
     * Centre-crops {@code data} to 3:1 and encodes it as the largest of the cover sizes whose PNG fits the
     * upload limit. Throws {@link IllegalArgumentException} when the data cannot become a cover.
     */
    public static byte[] toCoverPng(byte[] data) {
        try {
            BufferedImage source = ImageIO.read(new ByteArrayInputStream(data));
            if (source == null) throw new IllegalArgumentException(COVER_ERROR);
            int height = Math.min(source.getHeight(), source.getWidth() / 3);
            if (height == 0) throw new IllegalArgumentException(COVER_ERROR);
            int width = height * 3;
            BufferedImage current = copy(source.getSubimage(
                    (source.getWidth() - width) / 2, (source.getHeight() - height) / 2, width, height));
            while (current.getWidth() >= COVER_WIDTHS[0] * 2) {
                current = scale(current, current.getWidth() / 2, current.getHeight() / 2);
            }
            for (int target : COVER_WIDTHS) {
                byte[] png = png(scale(current, target, target / 3));
                if (png.length <= ChatClient.MAX_COVER_BYTES) return png;
            }
            throw new IllegalArgumentException(COVER_ERROR);
        } catch (IOException e) {
            throw new IllegalArgumentException(COVER_ERROR, e);
        }
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) throw new IOException("Không thể mã hóa ảnh PNG");
        return out.toByteArray();
    }

    private static BufferedImage copy(BufferedImage image) { return scale(image, image.getWidth(), image.getHeight()); }

    private static BufferedImage scale(BufferedImage image, int width, int height) {
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(image, 0, 0, width, height, null);
        } finally { g.dispose(); }
        return result;
    }

    /** Registers another view to redraw whenever an avatar photo finishes loading (FX thread). */
    public void addLoadListener(Runnable listener) { loadListeners.add(Objects.requireNonNull(listener)); }

    public void removeLoadListener(Runnable listener) { loadListeners.remove(listener); }

    /** For tests: how many views redraw on a load, the constructor's one included. */
    int loadListenerCount() { return loadListeners.size(); }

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
