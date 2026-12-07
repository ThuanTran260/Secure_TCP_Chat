package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.testsupport.ChatPeers;
import com.example.securechat.testsupport.TestFiles;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.imageio.ImageIO;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static com.example.securechat.gui.VideoPlayerTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** The profile window opened from a real view; server lines are handed to the view the way ChatApp does. */
@Timeout(45)
class ProfileWindowTest {
    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "test-profile-io"); t.setDaemon(true); return t; });
    private static final String TITLE = "Thông tin tài khoản";
    private static final String STRANGER = "Kết bạn để xem thông tin và hình ảnh";
    private static final String GROUP = "group:00000000-0000-0000-0000-000000000001";
    @TempDir Path dir;
    private ChatPeers env;
    private ChatPeers.Peer an;
    private ChatPeers.Peer binh;
    private MainView view;

    @BeforeAll static void toolkit() {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        // Closing the last window must not shut the shared toolkit down for the tests that follow.
        runFx(() -> Platform.setImplicitExit(false));
    }

    @AfterAll static void stopIo() { IO.shutdownNow(); }

    @BeforeEach void openView() throws Exception {
        env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh");
        an = env.login("an");
        binh = env.login("binh");
        String tmp = System.getProperty("java.io.tmpdir");
        view = fx(() -> {
            System.setProperty("java.io.tmpdir", dir.toString()); // keeps the media cache inside the test directory
            try {
                MainView created = new MainView(an.client, "an", IO, () -> { });
                new Scene(created, 1000, 700);
                created.onMessage(ChatMessage.friend("binh", "Bình", null, "friends"));
                return created;
            } finally { System.setProperty("java.io.tmpdir", tmp); }
        });
    }

    @AfterEach void close() throws Exception {
        runFx(() -> {
            view.dispose();
            List.copyOf(Window.getWindows()).forEach(Window::hide);
        });
        env.close();
        TestFiles.deleteWhenReleased(dir.resolve("securechat-cache")); // pictures may still be decoding
    }

    @Test void friendProfileTurnsIntoTheStrangerViewAfterUnfriend() throws Exception {
        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        deliver("file_list_end");

        List<String> friend = profileTexts();
        // The name is the one the server answers with, not the one the view was given at set-up.
        assertTrue(friend.containsAll(List.of("binh", "@binh", "Nhắn tin", "Hủy kết bạn", "Thông tin cá nhân", "Giới tính",
                "Ngày sinh", "Giới thiệu", "Chưa cập nhật", "Nhóm chung (0)", "Hình ảnh", "Chưa có ảnh nào")), friend.toString());
        assertFalse(friend.contains(STRANGER) || friend.contains("Chỉnh sửa"), friend.toString());

        binh.client.removeFriend("an");
        deliver("friend");
        deliver("profile_info");
        // Another state change must not ask for the same profile again.
        runFx(() -> view.onMessage(ChatMessage.groupInfo(GROUP, "Nhóm", List.of("an", "binh"), "an")));
        an.assertNoMessage(m -> "profile_info".equals(m.getType()));

        List<String> stranger = profileTexts();
        assertTrue(stranger.containsAll(List.of("Kết bạn", STRANGER, "Nhóm chung (1)")), stranger.toString());
        for (String hidden : List.of("Nhắn tin", "Hủy kết bạn", "Thông tin cá nhân", "Giới tính", "Hình ảnh"))
            assertFalse(stranger.contains(hidden), hidden + " in " + stranger);
    }

    @Test void albumPhotosShowByDayWithCaptionAndOpenLarge() throws Exception {
        Path picture = dir.resolve("dalat.png");
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
        binh.client.uploadAlbumPhoto(picture, "Chiều Đà Lạt");
        binh.awaitType("message");

        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        deliver("file_info");
        deliver("file_list_end");
        waitFor(() -> fx(() -> !thumbnails().isEmpty()), 8_000);

        List<String> texts = profileTexts();
        assertTrue(texts.containsAll(List.of("Hôm nay", "Chiều Đà Lạt")), texts.toString());
        assertFalse(texts.contains("Xóa ảnh") || texts.contains("Đăng ảnh"), "Only the owner may post or delete: " + texts);
        runFx(() -> click(thumbnails().get(0)));
        assertEquals(1, fx(() -> showing("dalat.png").size()), "The large image window should be open");

        runFx(view::dispose);
        assertEquals(0, fx(() -> showing("dalat.png").size()), "Logout must close the large image too");
    }

    @Test void oneWindowPerUserAndDisposeClosesEveryOne() {
        runFx(() -> { view.openProfile("binh"); view.openProfile("Binh"); view.openProfile("an"); });

        assertEquals(2, fx(() -> showing(TITLE).size()));
        List<String> mine = fx(() -> showing(TITLE).stream().map(ProfileWindowTest::texts)
                .filter(texts -> texts.contains("@an")).findFirst().orElseThrow());
        assertTrue(mine.containsAll(List.of("Chỉnh sửa", "Đăng ảnh", "Thông tin cá nhân", "Hình ảnh")), mine.toString());
        assertFalse(mine.stream().anyMatch(text -> text.startsWith("Nhóm chung")), mine.toString());

        runFx(view::dispose);

        assertEquals(0, fx(() -> showing(TITLE).size()));
    }

    @Test void openingAShownProfileAgainFetchesItsNewPhotos() throws Exception {
        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        deliver("file_list_end");
        Path picture = dir.resolve("dalat.png");
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
        binh.client.uploadAlbumPhoto(picture, "Chiều Đà Lạt");
        binh.awaitType("message");

        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        deliver("file_info");
        deliver("file_list_end");

        assertTrue(profileTexts().contains("Chiều Đà Lạt"), profileTexts().toString());
        an.assertNoMessage(m -> "profile_info".equals(m.getType()) || "file_list_end".equals(m.getType()));
    }

    @Test void openingAShownStrangerProfileAgainAsksOnlyForTheProfile() throws Exception {
        runFx(() -> view.openProfile("chi"));
        deliver("profile_info");

        runFx(() -> view.openProfile("chi"));

        deliver("profile_info");
        an.assertNoMessage(m -> "file_list_end".equals(m.getType()) || "error".equals(m.getType()));
    }

    @Test void closedWindowStopsFollowingTheStateAndCanBeOpenedAgain() throws Exception {
        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        runFx(() -> showing(TITLE).get(0).hide());

        binh.client.removeFriend("an");
        deliver("friend");
        an.assertNoMessage(m -> "profile_info".equals(m.getType()));

        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        assertTrue(profileTexts().contains(STRANGER));
        an.assertNoMessage(m -> "profile_info".equals(m.getType()));
    }

    @Test void messageButtonOpensTheDmAndClosesTheWindow() {
        runFx(() -> view.openProfile("binh"));

        runFx(() -> button(showing(TITLE).get(0), "Nhắn tin").fire());

        assertEquals(0, fx(() -> showing(TITLE).size()));
        assertTrue(fx(() -> texts(view).contains("Không hoạt động")), "The DM header should show the friend's status");
    }

    @Test void entryPointsOpenTheProfile() {
        assertOpens("@an", () -> click(label(view, "@an · Đang hoạt động")));

        runFx(() -> {
            view.onMessage(ChatMessage.groupInfo(GROUP, "Nhóm", List.of("an", "binh"), "an"));
            select("dm:an:binh");
        });
        assertOpens("@binh", () -> click(label(view.getCenter(), "Bình")));

        ChatMessage line = ChatMessage.message("chào");
        line.setTo(GROUP); line.setFrom("binh"); line.setTimestamp(1L);
        runFx(() -> { view.onMessage(line); select(GROUP); });
        assertOpens("@binh", () -> {
            view.applyCss(); view.layout(); // the timeline is reachable only once the scroll pane has its skin
            click(nodes(view.getCenter()).stream()
                    .filter(node -> node.getStyleClass().contains("bubble-sender")).findFirst().orElseThrow());
        });

        // The group header keeps leading to the group information, not to a profile.
        runFx(() -> click(label(view.getCenter(), "Nhóm")));
        assertEquals(0, fx(() -> showing(TITLE).size()));
        assertOpens("@binh", () -> click(label(root(showing("Thông tin nhóm").get(0)), "@binh")));

        runFx(() -> {
            button(view, "Thêm bạn").fire();
            Parent dialog = root(showing("Thêm bạn").get(0));
            nodes(dialog).stream().filter(TextField.class::isInstance).map(TextField.class::cast).findFirst().orElseThrow().setText("chi");
            button(dialog, "Tìm").fire();
            view.onMessage(ChatMessage.searchResult("chi", "Chi", null, "none"));
            view.onMessage(ChatMessage.searchEnd("chi"));
        });
        assertOpens("@chi", () -> click(label(root(showing("Thêm bạn").get(0)), "@chi")));
    }

    @Test void editSavesTheChangesAndAsksForMyProfileAgain() throws Exception {
        runFx(() -> view.openProfile("an"));
        deliver("profile_info");

        Platform.runLater(() -> button(showing(TITLE).get(0), "Chỉnh sửa").fire());
        waitFor(() -> fx(() -> !showing("Chỉnh sửa").isEmpty()), 8_000);
        runFx(() -> {
            Window dialog = showing("Chỉnh sửa").get(0);
            assertTrue(button(dialog, "Lưu").isDisabled(), "Nothing has changed yet");
            DatePicker birth = find(dialog, DatePicker.class);
            birth.getEditor().setText("31/02/2000");
            assertTrue(button(dialog, "Lưu").isDisabled(), "Not a date");
            birth.getEditor().setText("17/05/2004");
            @SuppressWarnings("unchecked")
            ComboBox<String> gender = find(dialog, ComboBox.class);
            gender.setValue("Nữ");
            field(dialog, "Giới thiệu").setText("Xin chào");
            button(dialog, "Lưu").fire();
        });
        deliver("profile_info");

        List<String> mine = profileTexts();
        assertTrue(mine.containsAll(List.of("Nữ", "17/05/2004", "Xin chào")), mine.toString());

        // Enter on an impossible date must neither save nor turn into a cleared date.
        Platform.runLater(() -> button(showing(TITLE).get(0), "Chỉnh sửa").fire());
        waitFor(() -> fx(() -> !showing("Chỉnh sửa").isEmpty()), 8_000);
        runFx(() -> {
            Window dialog = showing("Chỉnh sửa").get(0);
            DatePicker birth = find(dialog, DatePicker.class);
            TextField editor = birth.getEditor();
            editor.setText("31/02/2000");
            Event.fireEvent(editor, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            Event.fireEvent(editor, new KeyEvent(KeyEvent.KEY_RELEASED, "", "", KeyCode.ENTER, false, false, false, false));
            assertTrue(dialog.isShowing());
            assertEquals(LocalDate.of(2004, 5, 17), birth.getValue());
            assertEquals("31/02/2000", editor.getText());
            assertTrue(button(dialog, "Lưu").isDisabled(), "Not a date");
            button(dialog, "Hủy").fire();
        });
    }

    @Test void postedPhotoAppearsWithItsCaptionAndCanBeDeleted() throws Exception {
        Path picture = dir.resolve("hue.png");
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
        runFx(() -> {
            view.openProfile("an");
            view.profileWindows.get("an").openDialog = chooser -> picture.toFile();
        });
        deliver("profile_info");
        deliver("file_list_end");

        Platform.runLater(() -> button(showing(TITLE).get(0), "Đăng ảnh").fire());
        waitFor(() -> fx(() -> !showing("Đăng ảnh").isEmpty()), 8_000);
        runFx(() -> {
            Window dialog = showing("Đăng ảnh").get(0);
            field(dialog, "Chú thích").setText("  Mưa Huế  ");
            button(dialog, "Đăng ảnh").fire();
        });
        deliver("message");
        deliver("file_info");
        deliver("file_list_end");
        assertTrue(profileTexts().containsAll(List.of("Mưa Huế", "Xóa ảnh")), profileTexts().toString());
        assertFalse(fx(() -> texts(view).stream().anyMatch(text -> text.contains("hue.png"))), "No chat shows the album post");

        Platform.runLater(() -> button(showing(TITLE).get(0), "Xóa ảnh").fire());
        waitFor(() -> fx(() -> !showing("Xóa ảnh").isEmpty()), 8_000);
        runFx(() -> {
            Window confirm = showing("Xóa ảnh").get(0);
            assertTrue(texts(confirm).contains("Bạn có chắc muốn xóa ảnh này?"), texts(confirm).toString());
            button(confirm, "Xóa ảnh").fire();
        });
        deliver("file_deleted");

        assertTrue(profileTexts().contains("Chưa có ảnh nào"), profileTexts().toString());
    }

    @Test void postingAPhotoDoesNotWaitForTheCommandThread() throws Exception {
        Path picture = dir.resolve("hue.png");
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
        openMyProfileChoosing(picture);
        deliver("file_list_end");

        CountDownLatch release = new CountDownLatch(1);
        try {
            // Text sends share this thread, so an upload on it would hold them back.
            runFx(() -> view.run(release::await));
            postChosenPhoto();

            an.awaitType("message");
            assertEquals("hue.png", an.awaitType("file_info").getFileName());
        } finally { release.countDown(); }
    }

    @Test void failedPhotoPostShowsTheErrorPopup() throws Exception {
        Path large = dir.resolve("large.png");
        try (RandomAccessFile file = new RandomAccessFile(large.toFile(), "rw")) {
            file.setLength(10L * 1024 * 1024 + 1);
        }
        openMyProfileChoosing(large);

        postChosenPhoto();

        waitFor(() -> fx(() -> !showing("Secure Chat").isEmpty()), 8_000);
        List<String> popup = fx(() -> texts(showing("Secure Chat").get(0)));
        assertTrue(popup.contains("Ảnh vượt quá 10 MB"), popup.toString());
    }

    /** The server uses this code for every profile field, not only the display name. */
    @Test void refusedProfileChangeShowsAGeneralMessage() {
        runFx(() -> view.onMessage(ChatMessage.error("INVALID_PROFILE", null, null)));

        List<String> popup = fx(() -> texts(showing("Secure Chat").get(0)));
        assertTrue(popup.contains("Thông tin hồ sơ không hợp lệ"), popup.toString());
    }

    @Test void commandsAfterLogoutAreDropped() {
        // A photo upload may fail after logout and still report through the command runner.
        runFx(() -> { view.dispose(); view.run(() -> fail("Must not run after logout")); });
    }

    @Test void albumPhotosDownloadOnePageAtATime() throws Exception {
        postAlbum(30);
        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        deliverAlbum(30);

        assertDownloads(24);
        runFx(() -> button(showing(TITLE).get(0), "Xem thêm").fire());

        assertDownloads(30);
        assertFalse(profileTexts().contains("Xem thêm"), profileTexts().toString());

        // Asking for the list again keeps the photos already asked for on screen.
        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        deliverAlbum(30);
        assertFalse(profileTexts().contains("Xem thêm"), profileTexts().toString());
        runFx(() -> showing(TITLE).get(0).hide());
        runFx(() -> view.openProfile("binh"));
        assertFalse(profileTexts().contains("Xem thêm"), profileTexts().toString());
    }

    @Test void smallAlbumDownloadsEveryPhotoWithoutAButton() throws Exception {
        postAlbum(10);
        runFx(() -> view.openProfile("binh"));
        deliver("profile_info");
        deliverAlbum(10);

        assertDownloads(10);
        assertFalse(profileTexts().contains("Xem thêm"), profileTexts().toString());
    }

    @Test void listensOnlyWhileShown() {
        runFx(() -> {
            ChatState state = new ChatState("an");
            AvatarImages avatars = new AvatarImages(null, new MediaCache(dir.resolve("unused")), () -> { });
            ProfileWindow window = new ProfileWindow(null, null, state, avatars, null, "an", "binh",
                    action -> { }, IO, user -> { }, user -> { }, (image, title) -> { });
            assertEquals(0, state.listenerCount());
            assertEquals(1, avatars.loadListenerCount(), "only the one the cache was built with");
            for (int opening = 0; opening < 2; opening++) {
                window.show();
                window.show(); // brought to the front, not registered twice
                assertEquals(1, state.listenerCount());
                assertEquals(2, avatars.loadListenerCount());
                window.close();
                assertEquals(0, state.listenerCount());
                assertEquals(1, avatars.loadListenerCount());
            }
        });
    }

    @Test void loadingMorePhotosKeepsTheTilesAlreadyShown() throws Exception {
        MediaCache cache = new MediaCache(dir.resolve("securechat-cache").resolve("tiles"));
        List<ChatMessage> listed = GroupInfoDialogTest.cachedPhotos(cache, ConversationIds.album("an"), 30);
        List<String> requested = new ArrayList<>();
        cache.onRequest = requested::add;
        ChatState state = new ChatState("an");
        runFx(() -> {
            ProfileWindow window = new ProfileWindow(null, null, state, new AvatarImages(null, cache, () -> { }), cache,
                    "an", "an", action -> { }, IO, user -> { }, user -> { }, (image, title) -> { });
            window.show();
            listed.forEach(state::apply);
        });
        List<Node> first = fx(this::tiles);
        assertEquals(24, first.size());
        waitFor(() -> fx(() -> thumbnails().size() == 24), 8_000);

        runFx(() -> button(showing(TITLE).get(0), "Xem thêm").fire());

        List<Node> all = fx(this::tiles);
        assertEquals(30, all.size());
        for (int i = 0; i < 24; i++) assertSame(first.get(i), all.get(i), "tile " + i);
        runFx(() -> {
            for (int i = 0; i < 30; i++) {
                String id = listed.get(i).getFileId();
                assertEquals(1, Collections.frequency(requested, id), "requests for photo " + i);
            }
            state.apply(ChatMessage.fileDeleted(listed.get(29).getFileId()));
        });

        List<Node> rebuilt = fx(this::tiles);
        assertEquals(29, rebuilt.size());
        assertTrue(Collections.disjoint(all, rebuilt), "A new file list is built anew");
    }

    @Test void failedTilesAreRetriedOnlyOnRequest() throws Exception {
        MediaCache cache = new MediaCache(dir.resolve("securechat-cache").resolve("tiles"));
        List<ChatMessage> listed = GroupInfoDialogTest.cachedPhotos(cache, ConversationIds.album("an"), 30);
        Path missing = cache.pathFor(listed.get(12).getFileId(), "dalat.png");
        Path corrupt = cache.pathFor(listed.get(13).getFileId(), "dalat.png");
        byte[] picture = Files.readAllBytes(missing);
        Files.delete(missing);
        Files.writeString(corrupt, "not an image");
        List<String> requested = new ArrayList<>();
        cache.onRequest = requested::add;
        ChatClient offline = new ChatClient(SSLContext.getDefault()); // never connected, so a download fails at once
        ChatState state = new ChatState("an");
        ProfileWindow window = fx(() -> {
            ProfileWindow created = new ProfileWindow(null, offline, state, new AvatarImages(offline, cache, () -> { }), cache,
                    "an", "an", action -> { }, IO, user -> { }, user -> { }, (image, title) -> { });
            created.show();
            listed.forEach(state::apply);
            return created;
        });
        waitFor(() -> fx(() -> GroupInfoDialogTest.settled(tiles(), 22, 2)), 8_000);
        List<Node> first = fx(this::tiles);
        List<Node> loaded = fx(this::thumbnails);

        Files.write(missing, picture);
        runFx(() -> {
            state.apply(ChatMessage.friend("binh", "Bình", null, "friends")); // any state change
            assertEquals(first, tiles(), "A state change rebuilds nothing");
            assertEquals(24, requested.size(), "nothing is asked for again");
        });

        runFx(() -> button(showing(TITLE).get(0), "Xem thêm").fire());
        waitFor(() -> fx(() -> GroupInfoDialogTest.settled(tiles(), 29, 1)), 8_000); // the corrupt one fails once more
        assertTrue(fx(this::tiles).containsAll(loaded), "Loaded tiles are kept");

        Files.write(corrupt, picture);
        runFx(() -> {
            state.apply(ChatMessage.friend("chi", "Chi", null, "friends"));
            GroupInfoDialogTest.assertRequests(listed, requested, 2, 2);
            window.close();
            window.show();
        });
        waitFor(() -> fx(() -> GroupInfoDialogTest.settled(tiles(), 30, 0)), 8_000);
        runFx(() -> assertEquals(3, Collections.frequency(requested, listed.get(13).getFileId())));
    }

    private List<Node> tiles() {
        return nodes(root(showing(TITLE).get(0))).stream().filter(node -> node.getStyleClass().contains("media-tile")).toList();
    }

    private void postAlbum(int count) throws Exception {
        Path picture = dir.resolve("dalat.png");
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
        for (int i = 0; i < count; i++) {
            binh.client.uploadAlbumPhoto(picture, null);
            binh.awaitType("message");
        }
    }

    private void deliverAlbum(int count) throws InterruptedException {
        for (int i = 0; i < count; i++) deliver("file_info");
        deliver("file_list_end");
    }

    /** Every requested photo ends up in the media cache, so the files there are the downloads asked for. */
    private void assertDownloads(int expected) throws Exception {
        waitFor(() -> cached() >= expected, 8_000);
        Thread.sleep(500); // time for a download beyond the expected ones to land
        assertEquals(expected, cached(), "downloaded photos");
    }

    private long cached() {
        Path root = dir.resolve("securechat-cache").resolve("an");
        if (!Files.isDirectory(root)) return 0;
        try (Stream<Path> files = Files.list(root)) {
            return files.filter(file -> file.getFileName().toString().endsWith("_dalat.png")).count();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private void openMyProfileChoosing(Path picture) throws InterruptedException {
        runFx(() -> {
            view.openProfile("an");
            view.profileWindows.get("an").openDialog = chooser -> picture.toFile();
        });
        deliver("profile_info");
    }

    private void postChosenPhoto() throws InterruptedException {
        Platform.runLater(() -> button(showing(TITLE).get(0), "Đăng ảnh").fire());
        waitFor(() -> fx(() -> !showing("Đăng ảnh").isEmpty()), 8_000);
        runFx(() -> button(showing("Đăng ảnh").get(0), "Đăng ảnh").fire());
    }

    private static <T extends Node> T find(Window window, Class<T> type) {
        return nodes(root(window)).stream().filter(type::isInstance).map(type::cast).findFirst()
                .orElseThrow(() -> new AssertionError("No " + type.getSimpleName()));
    }

    private static TextField field(Window window, String prompt) {
        return nodes(root(window)).stream().filter(TextField.class::isInstance).map(TextField.class::cast)
                .filter(field -> prompt.equals(field.getPromptText())).findFirst()
                .orElseThrow(() -> new AssertionError("No field " + prompt));
    }

    private void assertOpens(String handle, Runnable action) {
        runFx(action);
        assertTrue(profileTexts().contains(handle), "Expected the profile of " + handle + ": " + profileTexts());
        runFx(() -> showing(TITLE).forEach(Window::hide));
    }

    private void deliver(String type) throws InterruptedException {
        ChatMessage line = an.awaitType(type);
        runFx(() -> view.onMessage(line));
    }

    /** Texts of the single open profile window. */
    private List<String> profileTexts() {
        return fx(() -> {
            List<Window> open = showing(TITLE);
            assertEquals(1, open.size(), "open profile windows");
            return texts(open.get(0));
        });
    }

    private List<Node> thumbnails() {
        return nodes(root(showing(TITLE).get(0))).stream().filter(node -> node.getStyleClass().contains("media-tile")
                && nodes(node).stream().anyMatch(ImageView.class::isInstance)).toList();
    }

    @SuppressWarnings("unchecked")
    private void select(String id) {
        ListView<ChatState.Conversation> list = (ListView<ChatState.Conversation>) nodes(view.getLeft()).stream()
                .filter(ListView.class::isInstance).findFirst().orElseThrow();
        list.getSelectionModel().select(list.getItems().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow());
    }

    private static List<Window> showing(String title) {
        return List.<Window>copyOf(Window.getWindows().stream()
                .filter(window -> window instanceof Stage stage && stage.isShowing() && title.equals(stage.getTitle())).toList());
    }

    private static Parent root(Window window) {
        Parent root = window.getScene().getRoot();
        root.applyCss(); root.layout();
        return root;
    }

    private static List<String> texts(Window window) { return texts(root(window)); }

    private static List<String> texts(Node node) {
        return nodes(node).stream().filter(Labeled.class::isInstance).map(found -> ((Labeled) found).getText())
                .filter(Objects::nonNull).toList();
    }

    private static List<Node> nodes(Node root) {
        List<Node> found = new ArrayList<>(List.of(root));
        if (root instanceof Parent parent) parent.getChildrenUnmodifiable().forEach(child -> found.addAll(nodes(child)));
        return found;
    }

    private static Label label(Node root, String text) {
        return nodes(root).stream().filter(Label.class::isInstance).map(Label.class::cast)
                .filter(label -> text.equals(label.getText())).findFirst().orElseThrow(() -> new AssertionError("No label " + text));
    }

    private static Button button(Window window, String text) { return button(root(window), text); }

    private static Button button(Node root, String text) {
        return nodes(root).stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow(() -> new AssertionError("No button " + text));
    }

    /** Runs the click handler that a mouse click on {@code node} would reach. */
    private static void click(Node node) {
        Node target = node;
        while (target != null && target.getOnMouseClicked() == null) target = target.getParent();
        assertNotNull(target, "Nothing to click at " + node);
        target.getOnMouseClicked().handle(null);
    }
}
