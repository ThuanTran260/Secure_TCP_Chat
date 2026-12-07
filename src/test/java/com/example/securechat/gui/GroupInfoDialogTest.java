package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.ChatPeers;
import com.example.securechat.testsupport.TestFiles;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Labeled;
import javafx.scene.control.TabPane;
import javafx.scene.image.ImageView;
import javax.imageio.ImageIO;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static com.example.securechat.gui.VideoPlayerTest.*;
import static org.junit.jupiter.api.Assertions.*;

class GroupInfoDialogTest {
    private static final String GROUP = "group:00000000-0000-0000-0000-000000000001";
    private static ChatState.SharedFile file(String id, String kind) {
        return new ChatState.SharedFile(id, id + ".bin", "application/octet-stream", 1, kind, "an", 1L, null);
    }

    @Test void mediaKeepsImagesAndVideosInOrder() {
        List<ChatState.SharedFile> all = List.of(file("a", "image"), file("b", "file"), file("c", "video"), file("d", "audio"));
        assertEquals(List.of("a", "c"), GroupInfoDialog.media(all).stream().map(ChatState.SharedFile::fileId).toList());
    }

    @Test void documentsKeepFilesAndAudioInOrder() {
        List<ChatState.SharedFile> all = List.of(file("a", "image"), file("b", "file"), file("c", "video"), file("d", "audio"));
        assertEquals(List.of("b", "d"), GroupInfoDialog.documents(all).stream().map(ChatState.SharedFile::fileId).toList());
    }

    @Test void unknownKindsBelongToNeitherTab() {
        List<ChatState.SharedFile> all = List.of(file("a", "weird"), file("b", null));
        assertTrue(GroupInfoDialog.media(all).isEmpty());
        assertTrue(GroupInfoDialog.documents(all).isEmpty());
    }

    @Test void emptyListGivesEmptyTabs() {
        assertTrue(GroupInfoDialog.media(List.of()).isEmpty());
        assertTrue(GroupInfoDialog.documents(List.of()).isEmpty());
    }

    @Test void formatSizeUsesBinaryUnits() {
        assertEquals("0 B", GroupInfoDialog.formatSize(0));
        assertEquals("512 B", GroupInfoDialog.formatSize(512));
        assertEquals("1023 B", GroupInfoDialog.formatSize(1023));
        assertEquals("1.0 KB", GroupInfoDialog.formatSize(1024));
        assertEquals("1.5 KB", GroupInfoDialog.formatSize(1536));
        assertEquals("2.0 MB", GroupInfoDialog.formatSize(2L * 1024 * 1024));
        assertEquals("25.0 MB", GroupInfoDialog.formatSize(25L * 1024 * 1024));
    }

    @Test void formatSizeIgnoresNegativeValues() {
        assertEquals("0 B", GroupInfoDialog.formatSize(-5));
    }

    @Test @Timeout(45) void listensOnlyWhileShown(@TempDir Path dir) {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        runFx(() -> {
            Platform.setImplicitExit(false);
            ChatState state = new ChatState("an");
            state.apply(ChatMessage.groupInfo(GROUP, "Nhóm", List.of("an", "binh"), "an"));
            MediaCache cache = new MediaCache(dir);
            AvatarImages avatars = new AvatarImages(null, cache, () -> { });
            GroupInfoDialog dialog = new GroupInfoDialog(null, null, state, avatars, cache, GROUP,
                    action -> { }, Runnable::run, failure -> { }, user -> { });
            assertListeners(state, avatars, 0);
            for (int opening = 0; opening < 2; opening++) {
                dialog.show();
                dialog.show(); // fires the showing event again, which must not register twice
                assertListeners(state, avatars, 1);
                dialog.hide();
                assertListeners(state, avatars, 0);
            }
            // A change made while hidden is on screen at the next opening, and later ones keep arriving.
            state.apply(ChatMessage.groupInfo(GROUP, "Đổi lúc đóng", List.of("an", "binh"), "an"));
            dialog.show();
            assertTrue(shows(dialog, "Đổi lúc đóng"));
            state.apply(ChatMessage.groupInfo(GROUP, "Đổi lúc mở", List.of("an", "binh"), "an"));
            assertTrue(shows(dialog, "Đổi lúc mở"));
            dialog.hide();
        });
    }

    private static boolean shows(GroupInfoDialog dialog, String text) {
        return nodes(dialog).stream().anyMatch(node -> node instanceof Labeled labeled && text.equals(labeled.getText()));
    }

    /** The avatar cache always keeps the listener it was built with. */
    private static void assertListeners(ChatState state, AvatarImages avatars, int windows) {
        assertEquals(windows, state.listenerCount(), "state listeners");
        assertEquals(windows + 1, avatars.loadListenerCount(), "avatar load listeners");
    }

    @Test @Timeout(45) void loadingMorePhotosKeepsTheTilesAlreadyShown(@TempDir Path dir) throws Exception {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        MediaCache cache = new MediaCache(dir.resolve("cache"));
        List<ChatMessage> listed = cachedPhotos(cache, GROUP, 30);
        List<String> requested = new ArrayList<>();
        cache.onRequest = requested::add;
        ChatState state = new ChatState("an");
        GroupInfoDialog dialog = fx(() -> {
            Platform.setImplicitExit(false);
            state.apply(ChatMessage.groupInfo(GROUP, "Nhóm", List.of("an", "binh"), "an"));
            GroupInfoDialog created = new GroupInfoDialog(null, null, state, new AvatarImages(null, cache, () -> { }), cache,
                    GROUP, action -> { }, Runnable::run, failure -> { }, user -> { });
            created.show();
            listed.forEach(state::apply);
            TabPane tabs = nodes(created).stream().filter(TabPane.class::isInstance).map(TabPane.class::cast)
                    .findFirst().orElseThrow();
            tabs.getSelectionModel().select(1);
            return created;
        });
        try {
            List<Node> first = fx(() -> tiles(dialog));
            assertEquals(24, first.size());
            waitFor(() -> fx(() -> first.stream().allMatch(GroupInfoDialogTest::decoded)), 8_000);

            runFx(() -> more(dialog).orElseThrow().fire());

            List<Node> all = fx(() -> tiles(dialog));
            assertEquals(30, all.size());
            for (int i = 0; i < 24; i++) assertSame(first.get(i), all.get(i), "tile " + i);
            runFx(() -> {
                for (int i = 0; i < 30; i++) {
                    String id = listed.get(i).getFileId();
                    assertEquals(1, Collections.frequency(requested, id), "requests for photo " + i);
                }
                state.apply(ChatMessage.fileDeleted(listed.get(29).getFileId()));
            });

            List<Node> rebuilt = fx(() -> tiles(dialog));
            assertEquals(29, rebuilt.size());
            assertTrue(Collections.disjoint(all, rebuilt), "A new file list is built anew");
        } finally { runFx(dialog::close); }
        TestFiles.deleteWhenReleased(dir.resolve("cache")); // the tiles may still be decoding
    }

    /** The server's listing of {@code count} photos that are already in the cache, so no client is needed. */
    static List<ChatMessage> cachedPhotos(MediaCache cache, String conversation, int count) throws IOException {
        List<ChatMessage> lines = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = UUID.randomUUID().toString();
            Path picture = cache.pathFor(id, "dalat.png");
            Files.createDirectories(picture.getParent());
            ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
            lines.add(ChatMessage.fileInfo(conversation, id, "dalat.png", "image/png", 1, "image", "an",
                    System.currentTimeMillis()));
        }
        lines.add(ChatMessage.fileListEnd(conversation));
        return lines;
    }

    @Test @Timeout(45) void failedTilesAreRetriedOnlyOnRequest(@TempDir Path dir) throws Exception {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        MediaCache cache = new MediaCache(dir.resolve("cache"));
        List<ChatMessage> listed = cachedPhotos(cache, GROUP, 30);
        Path missing = cache.pathFor(listed.get(12).getFileId(), "dalat.png");
        Path corrupt = cache.pathFor(listed.get(13).getFileId(), "dalat.png");
        byte[] picture = Files.readAllBytes(missing);
        Files.delete(missing);
        Files.writeString(corrupt, "not an image");
        List<String> requested = new ArrayList<>();
        cache.onRequest = requested::add;
        ChatClient offline = new ChatClient(SSLContext.getDefault()); // never connected, so a download fails at once
        ChatState state = new ChatState("an");
        GroupInfoDialog dialog = fx(() -> {
            Platform.setImplicitExit(false);
            state.apply(ChatMessage.groupInfo(GROUP, "Nhóm", List.of("an", "binh"), "an"));
            GroupInfoDialog created = new GroupInfoDialog(null, offline, state, new AvatarImages(offline, cache, () -> { }),
                    cache, GROUP, action -> { }, Runnable::run, failure -> { }, user -> { });
            created.show();
            listed.forEach(state::apply);
            TabPane tabs = nodes(created).stream().filter(TabPane.class::isInstance).map(TabPane.class::cast)
                    .findFirst().orElseThrow();
            tabs.getSelectionModel().select(1);
            return created;
        });
        try {
            waitFor(() -> fx(() -> settled(tiles(dialog), 22, 2)), 8_000);
            List<Node> first = fx(() -> tiles(dialog));
            List<Node> loaded = fx(() -> first.stream().filter(GroupInfoDialogTest::decoded).toList());

            Files.write(missing, picture);
            runFx(() -> {
                state.apply(ChatMessage.groupInfo(GROUP, "Đổi tên", List.of("an", "binh"), "an"));
                assertEquals(first, tiles(dialog), "A state change rebuilds nothing");
                assertEquals(24, requested.size(), "nothing is asked for again");
            });

            runFx(() -> more(dialog).orElseThrow().fire());
            waitFor(() -> fx(() -> settled(tiles(dialog), 29, 1)), 8_000); // the corrupt one fails once more
            assertTrue(fx(() -> tiles(dialog)).containsAll(loaded), "Loaded tiles are kept");

            Files.write(corrupt, picture);
            runFx(() -> {
                state.apply(ChatMessage.groupInfo(GROUP, "Đổi lần nữa", List.of("an", "binh"), "an"));
                assertRequests(listed, requested, 2, 2);
                dialog.hide();
                dialog.show();
            });
            waitFor(() -> fx(() -> settled(tiles(dialog), 30, 0)), 8_000);
            runFx(() -> assertEquals(3, Collections.frequency(requested, listed.get(13).getFileId())));
        } finally { runFx(dialog::close); }
        TestFiles.deleteWhenReleased(dir.resolve("cache")); // the tiles may still be decoding
    }

    /** How often the missing photo (12) and the corrupt one (13) were asked for; every other one once. */
    static void assertRequests(List<ChatMessage> listed, List<String> requested, int missing, int corrupt) {
        for (int i = 0; i < 30; i++) {
            int expected = i == 12 ? missing : i == 13 ? corrupt : 1;
            assertEquals(expected, Collections.frequency(requested, listed.get(i).getFileId()), "requests for photo " + i);
        }
    }

    static boolean settled(List<Node> tiles, int decoded, int failed) {
        return tiles.stream().filter(GroupInfoDialogTest::decoded).count() == decoded
                && tiles.stream().filter(GroupInfoDialogTest::failed).count() == failed;
    }

    private static boolean failed(Node tile) {
        return nodes(tile).stream().anyMatch(node -> node instanceof Labeled labeled && "⚠".equals(labeled.getText()));
    }

    private static List<Node> tiles(GroupInfoDialog dialog) {
        return nodes(dialog).stream().filter(node -> node.getStyleClass().contains("media-tile")).toList();
    }

    private static boolean decoded(Node tile) {
        return nodes(tile).stream().anyMatch(node -> node instanceof ImageView view
                && view.getImage().getProgress() == 1 && !view.getImage().isError());
    }

    @Test @Timeout(45) void groupPhotosDownloadOnlyFromTheMediaTabOnePageAtATime(@TempDir Path dir) throws Exception {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        runFx(() -> Platform.setImplicitExit(false));
        ExecutorService io = Executors.newCachedThreadPool();
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            ChatPeers.Peer an = env.login("an");
            an.client.createGroup("Nhóm", List.of("binh"));
            ChatMessage group = an.awaitType("group_info");
            Path picture = dir.resolve("dalat.png");
            ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
            for (int i = 0; i < 30; i++) {
                an.client.uploadFile(group.getTo(), picture, "image");
                an.awaitType("message");
            }
            Path root = dir.resolve("cache");
            ChatState state = new ChatState("an");
            state.apply(group);
            GroupInfoDialog dialog = fx(() -> {
                MediaCache cache = new MediaCache(root);
                GroupInfoDialog created = new GroupInfoDialog(null, an.client, state,
                        new AvatarImages(an.client, cache, () -> { }), cache, group.getTo(), command -> io.execute(() -> {
                            try { command.run(); } catch (Exception e) { throw new AssertionError(e); }
                        }), io, failure -> { }, user -> { });
                created.show();
                return created;
            });
            try {
                List<ChatMessage> listed = new ArrayList<>();
                for (int i = 0; i < 30; i++) listed.add(an.awaitType("file_info"));
                listed.add(an.awaitType("file_list_end"));
                runFx(() -> listed.forEach(state::apply));

                assertDownloads(root, 0);
                runFx(() -> {
                    TabPane tabs = nodes(dialog).stream().filter(TabPane.class::isInstance).map(TabPane.class::cast)
                            .findFirst().orElseThrow();
                    tabs.getSelectionModel().select(tabs.getTabs().stream()
                            .filter(tab -> "Ảnh/Video".equals(tab.getText())).findFirst().orElseThrow());
                });
                assertDownloads(root, 24);
                runFx(() -> more(dialog).orElseThrow().fire());

                assertDownloads(root, 30);
                assertTrue(fx(() -> more(dialog).isEmpty()), "Everything is shown");
            } finally { runFx(dialog::close); }
            TestFiles.deleteWhenReleased(dir.resolve("cache")); // the tiles may still be decoding
        } finally { io.shutdownNow(); }
    }

    private static Optional<Button> more(GroupInfoDialog dialog) {
        return nodes(dialog).stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> "Xem thêm".equals(button.getText())).findFirst();
    }

    private static List<Node> nodes(GroupInfoDialog dialog) {
        Parent root = dialog.getDialogPane().getScene().getRoot();
        root.applyCss(); root.layout();
        return nodes(root);
    }

    private static List<Node> nodes(Node root) {
        List<Node> found = new ArrayList<>(List.of(root));
        if (root instanceof Parent parent) parent.getChildrenUnmodifiable().forEach(child -> found.addAll(nodes(child)));
        return found;
    }

    /** Every requested photo ends up in the media cache, so the files there are the downloads asked for. */
    private static void assertDownloads(Path root, int expected) throws Exception {
        waitFor(() -> cached(root) >= expected, 8_000);
        Thread.sleep(500); // time for a download beyond the expected ones to land
        assertEquals(expected, cached(root), "downloaded photos");
    }

    private static long cached(Path root) {
        if (!Files.isDirectory(root)) return 0;
        try (Stream<Path> files = Files.list(root)) {
            return files.filter(file -> file.getFileName().toString().endsWith("_dalat.png")).count();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
