package com.example.securechat.gui;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.ChatPeers;
import com.example.securechat.testsupport.TestPng;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.zip.CRC32;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static com.example.securechat.gui.VideoPlayerTest.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
class ProfileEditDialogTest {
    private static final ProfileEditDialog.Form FILLED =
            new ProfileEditDialog.Form("An Nguyễn", "2004-05-17", "female", "Xin chào");
    @TempDir Path dir;

    @Test void genderMapping() {
        assertEquals("male", ProfileEditDialog.genderCode("Nam"));
        assertEquals("female", ProfileEditDialog.genderCode("Nữ"));
        assertEquals("other", ProfileEditDialog.genderCode("Khác"));
        assertEquals("", ProfileEditDialog.genderCode(""));
        assertEquals("", ProfileEditDialog.genderCode(null));
        assertEquals("Nam", ProfileEditDialog.genderLabel("male"));
        assertEquals("Nữ", ProfileEditDialog.genderLabel("female"));
        assertEquals("Khác", ProfileEditDialog.genderLabel("other"));
        assertEquals("", ProfileEditDialog.genderLabel(""));
        assertEquals("", ProfileEditDialog.genderLabel(null));
    }

    @Test void unchangedFieldsSendNull() throws Exception {
        ProfileEditDialog.Result same = ProfileEditDialog.changes(FILLED, FILLED, null, null);
        assertEquals(new ProfileEditDialog.Result(null, null, null, null, null, null), same);

        ProfileEditDialog.Result renamed = ProfileEditDialog.changes(FILLED,
                new ProfileEditDialog.Form("An Trần", "2004-05-17", "female", "Xin chào"), null, null);
        assertEquals(new ProfileEditDialog.Result("An Trần", null, null, null, null, null), renamed);

        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            an.client.updateProfile("An Nguyễn", null, "2004-05-17", "female", "Xin chào", null);

            ProfileEditDialog.apply(an.client, renamed);

            ChatMessage info = myProfile(an);
            assertEquals("An Trần", info.getDisplayName());
            assertEquals("2004-05-17", info.getBirthDate());
            assertEquals("female", info.getGender());
            assertEquals("Xin chào", info.getBio());
        }
    }

    @Test void clearedFieldsSendEmpty() throws Exception {
        ProfileEditDialog.Result cleared = ProfileEditDialog.changes(FILLED,
                new ProfileEditDialog.Form("An Nguyễn", "", "", ""), null, null);
        assertEquals(new ProfileEditDialog.Result(null, "", "", "", null, null), cleared);

        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            an.client.updateProfile("An Nguyễn", null, "2004-05-17", "female", "Xin chào", null);

            ProfileEditDialog.apply(an.client, cleared);

            ChatMessage info = myProfile(an);
            assertEquals("An Nguyễn", info.getDisplayName());
            assertNull(info.getBirthDate());
            assertNull(info.getGender());
            assertNull(info.getBio());
        }
    }

    @Test void picturesAreUploadedThenPublishedInOneUpdate() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = loggedIn(env);

            ProfileEditDialog.apply(an.client, new ProfileEditDialog.Result(null, null, null, null,
                    TestPng.bytes(128, 128, 3_000), TestPng.bytes(960, 320, 4_000)));

            ChatMessage profile = an.await(m -> "profile".equals(m.getType()) || "error".equals(m.getType()));
            assertEquals("profile", profile.getType(), profile.getContent());
            assertNotNull(profile.getAvatarFileId());
            assertNotNull(profile.getCoverFileId());
            an.assertNoMessage(m -> "profile".equals(m.getType()) || "error".equals(m.getType()));
        }
    }

    @Test void nothingChangedSendsNothing() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = loggedIn(env);

            ProfileEditDialog.apply(an.client, ProfileEditDialog.changes(FILLED, FILLED, null, null));

            an.assertNoMessage(m -> "profile".equals(m.getType()) || "error".equals(m.getType()));
        }
    }

    @Test void birthDateTextBecomesIsoWithinTheServerRange() {
        LocalDate today = LocalDate.of(2026, 12, 7);
        assertEquals("", ProfileEditDialog.birthDateCode("  ", today));
        assertEquals("2004-05-17", ProfileEditDialog.birthDateCode("17/05/2004", today));
        assertEquals("2004-05-07", ProfileEditDialog.birthDateCode(" 7/5/2004 ", today));
        assertEquals("1900-01-01", ProfileEditDialog.birthDateCode("01/01/1900", today));
        assertEquals("2026-12-07", ProfileEditDialog.birthDateCode("07/12/2026", today));
        for (String bad : new String[] {"08/12/2026", "31/12/1899", "31/02/2000", "2004-05-17", "17/05/04", "abc"}) {
            assertNull(ProfileEditDialog.birthDateCode(bad, today), bad);
        }
    }

    @Test void textLimitCountsCodePointsAndRefusesControlCharacters() {
        assertTrue(ProfileEditDialog.validText("", 100));
        assertTrue(ProfileEditDialog.validText("😀".repeat(100), 100));
        assertTrue(ProfileEditDialog.validText("  " + "a".repeat(100) + "  ", 100));
        assertFalse(ProfileEditDialog.validText("😀".repeat(101), 100));
        assertFalse(ProfileEditDialog.validText("a\nb", 100));
        assertFalse(ProfileEditDialog.validText("a\u007Fb", 100));
    }

    @Test void nameNeedsOneToThirtyCharacters() {
        assertTrue(ProfileEditDialog.validName("A"));
        assertTrue(ProfileEditDialog.validName("😀".repeat(30)));
        assertFalse(ProfileEditDialog.validName("   "));
        assertFalse(ProfileEditDialog.validName(null));
        assertFalse(ProfileEditDialog.validName("a".repeat(31)));
    }

    @Test void coverIsReadFromTheChosenFile() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(1200, 400, BufferedImage.TYPE_INT_RGB), "png", out));
        Path picture = Files.write(dir.resolve("wide.png"), out.toByteArray());

        assertEquals((byte) 0x89, ProfileEditDialog.coverFrom(picture)[0]);
    }

    @Test void everyCoverFailureHasTheSameMessage() throws Exception {
        Path large = dir.resolve("large.png");
        try (RandomAccessFile file = new RandomAccessFile(large.toFile(), "rw")) {
            file.setLength(15L * 1024 * 1024 + 1);
        }
        Path text = Files.writeString(dir.resolve("text.png"), "not an image");
        // The decoder fails on these dimensions with a RuntimeException, not an IOException.
        Path overflowing = Files.write(dir.resolve("overflow.png"), pngHeader(65_535, 65_535));
        for (Path bad : new Path[] {large, text, overflowing, dir.resolve("missing.png")}) {
            var error = assertThrows(IllegalArgumentException.class, () -> ProfileEditDialog.coverFrom(bad), bad.toString());
            assertEquals("Không thể dùng ảnh này làm ảnh bìa", error.getMessage(), bad.toString());
        }
    }

    @Test void avatarIsReadAndConvertedOffTheFxThread() throws Exception {
        Queue<Runnable> held = new ArrayDeque<>();
        ProfileEditDialog dialog = shownDialog(held);
        try {
            Path picked = dir.resolve("avatar.png");
            runFx(() -> {
                dialog.pickAvatar(picked);
                assertTrue(button(dialog, "Lưu").isDisabled(), "Save waits for the conversion");
                assertTrue(button(dialog, "Đổi ảnh đại diện").isDisabled());
                assertTrue(button(dialog, "Đổi ảnh bìa").isDisabled());
            });
            // Written after the pick, so reading it on the FX thread would have failed.
            Files.write(picked, picture(200, 200));
            assertNull(fx(() -> result(dialog).avatarPng()), "Nothing is converted yet");
            assertEquals(1, held.size());

            held.remove().run();

            runFx(() -> {
                assertNotNull(result(dialog).avatarPng());
                assertTrue(((StackPane) content(dialog).get(0)).lookupAll("*").stream().anyMatch(ImageView.class::isInstance),
                        "The preview shows the new photo");
                assertFalse(button(dialog, "Lưu").isDisabled());
                assertFalse(button(dialog, "Đổi ảnh đại diện").isDisabled());
                assertFalse(button(dialog, "Đổi ảnh bìa").isDisabled());
            });
        } finally { runFx(dialog::close); }
    }

    @Test void coverFailureIsReportedAndTheNextPickSucceeds() throws Exception {
        Queue<Runnable> held = new ArrayDeque<>();
        ProfileEditDialog dialog = shownDialog(held);
        try {
            Path text = Files.writeString(dir.resolve("text.png"), "not an image");
            runFx(() -> {
                dialog.pickCover(text);
                assertTrue(button(dialog, "Đổi ảnh bìa").isDisabled());
                assertFalse(texts(dialog).contains(AvatarImages.COVER_ERROR), "Not read yet");
            });
            held.remove().run();
            runFx(() -> {
                assertTrue(texts(dialog).contains(AvatarImages.COVER_ERROR), texts(dialog).toString());
                assertTrue(button(dialog, "Lưu").isDisabled(), "Nothing has changed");
                assertFalse(button(dialog, "Đổi ảnh bìa").isDisabled());
                assertFalse(button(dialog, "Đổi ảnh đại diện").isDisabled());
            });

            Path wide = Files.write(dir.resolve("wide.png"), picture(1200, 400));
            double before = fx(() -> dialog.getDialogPane().getScene().getWindow().getHeight());
            runFx(() -> dialog.pickCover(wide));
            held.remove().run();

            runFx(() -> {
                assertNotNull(result(dialog).coverPng());
                assertTrue(content(dialog).get(1).isVisible(), "The cover preview is shown");
                assertTrue(dialog.getDialogPane().getScene().getWindow().getHeight() > before, "The window grows with it");
                assertFalse(texts(dialog).contains(AvatarImages.COVER_ERROR), "The error is gone");
                assertFalse(button(dialog, "Lưu").isDisabled());
            });
        } finally { runFx(dialog::close); }
    }

    @Test void avatarFailuresAreReportedAndLeaveNothingToSave() throws Exception {
        Path large = dir.resolve("large.png");
        try (RandomAccessFile file = new RandomAccessFile(large.toFile(), "rw")) {
            file.setLength(15L * 1024 * 1024 + 1);
        }
        Path text = Files.writeString(dir.resolve("text.png"), "not an image");
        Queue<Runnable> held = new ArrayDeque<>();
        ProfileEditDialog dialog = shownDialog(held);
        try {
            assertAvatarRefused(dialog, held, large, "Ảnh quá lớn (tối đa 15 MB)");
            assertAvatarRefused(dialog, held, text, "Tệp không phải ảnh hợp lệ");
        } finally { runFx(dialog::close); }
    }

    private static void assertAvatarRefused(ProfileEditDialog dialog, Queue<Runnable> held, Path picked, String message) {
        runFx(() -> dialog.pickAvatar(picked));
        held.remove().run();
        runFx(() -> {
            assertTrue(texts(dialog).contains(message), texts(dialog).toString());
            assertNull(result(dialog).avatarPng());
            assertTrue(button(dialog, "Lưu").isDisabled(), "Nothing has changed");
            assertFalse(button(dialog, "Đổi ảnh đại diện").isDisabled());
            assertFalse(button(dialog, "Đổi ảnh bìa").isDisabled());
        });
    }

    @Test void resultForAClosedDialogIsDropped() throws Exception {
        Queue<Runnable> held = new ArrayDeque<>();
        ProfileEditDialog dialog = shownDialog(held);
        Path picked = Files.write(dir.resolve("avatar.png"), picture(200, 200));
        runFx(() -> dialog.pickAvatar(picked));
        runFx(dialog::close);

        held.remove().run();

        assertNull(fx(() -> result(dialog).avatarPng()));
    }

    private ProfileEditDialog shownDialog(Queue<Runnable> held) {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        return fx(() -> {
            Platform.setImplicitExit(false);
            ProfileEditDialog dialog = new ProfileEditDialog(null, new ChatState("an"),
                    new AvatarImages(null, new MediaCache(dir), () -> { }), "an", held::add);
            dialog.show();
            return dialog;
        });
    }

    private static byte[] picture(int width, int height) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out));
        return out.toByteArray();
    }

    private static Button button(ProfileEditDialog dialog, String text) {
        ButtonType type = dialog.getDialogPane().getButtonTypes().stream()
                .filter(candidate -> text.equals(candidate.getText())).findFirst().orElse(null);
        if (type != null) return (Button) dialog.getDialogPane().lookupButton(type);
        return content(dialog).stream().filter(HBox.class::isInstance).flatMap(row -> ((HBox) row).getChildren().stream())
                .filter(node -> node instanceof Button found && text.equals(found.getText()))
                .map(Button.class::cast).findFirst().orElseThrow();
    }

    private static List<Node> content(ProfileEditDialog dialog) {
        return ((VBox) dialog.getDialogPane().getContent()).getChildren();
    }

    private static List<String> texts(ProfileEditDialog dialog) {
        return content(dialog).stream().filter(node -> node instanceof Label && node.isVisible())
                .map(node -> ((Label) node).getText()).toList();
    }

    /** What the dialog would hand back if Save were pressed now. */
    private static ProfileEditDialog.Result result(ProfileEditDialog dialog) {
        ButtonType save = dialog.getDialogPane().getButtonTypes().stream()
                .filter(type -> "Lưu".equals(type.getText())).findFirst().orElseThrow();
        return dialog.getResultConverter().call(save);
    }

    /** Logs in and reads past the lines the server sends by itself at login. */
    private static ChatPeers.Peer loggedIn(ChatPeers env) throws Exception {
        ChatPeers.Peer an = env.login("an");
        myProfile(an);
        return an;
    }

    private static ChatMessage myProfile(ChatPeers.Peer peer) throws IOException, InterruptedException {
        peer.client.requestProfile("an");
        ChatMessage answer = peer.await(m -> "profile_info".equals(m.getType()) || "error".equals(m.getType()));
        assertEquals("profile_info", answer.getType(), answer.getContent());
        return answer;
    }

    /** A PNG that announces the given size and then ends with an empty image data chunk. */
    private static byte[] pngHeader(int width, int height) {
        ByteBuffer png = ByteBuffer.allocate(8 + 25 + 12 + 12);
        png.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        chunk(png, "IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height)
                .put(new byte[] {8, 6, 0, 0, 0}).array());
        chunk(png, "IDAT", new byte[0]);
        chunk(png, "IEND", new byte[0]);
        return png.array();
    }

    private static void chunk(ByteBuffer png, String type, byte[] data) {
        byte[] name = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(data);
        png.putInt(data.length).put(name).put(data).putInt((int) crc.getValue());
    }
}
