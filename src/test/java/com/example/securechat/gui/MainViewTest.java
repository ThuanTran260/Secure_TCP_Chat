package com.example.securechat.gui;

import com.example.securechat.client.ClientConfig;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.ChatPeers;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Labeled;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static com.example.securechat.gui.MediaBubblesPlaybackTest.find;
import static com.example.securechat.gui.VideoPlayerTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** The real view on a real client and server; server lines are handed to it the way ChatApp does. */
@Timeout(45)
class MainViewTest {
    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "test-view-io"); t.setDaemon(true); return t; });
    @TempDir Path dir;

    @BeforeAll static void toolkit() {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        // Closing the last window must not shut the shared toolkit down for the tests that follow.
        runFx(() -> Platform.setImplicitExit(false));
    }

    @AfterAll static void stopIo() { IO.shutdownNow(); }

    @Test void attachmentStaysInItsConversationWhenUnfriendedWhileChoosing() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            var chi = env.login("chi");
            Path secret = Files.write(dir.resolve("secret.txt"), new byte[] {1, 2, 3});
            MainView view = openDm(an);
            try {
                runFx(() -> {
                    // The native chooser runs a nested event loop, so server lines arrive while it is open.
                    view.openDialog = chooser -> {
                        try {
                            binh.client.removeFriend("an");
                            view.onMessage(an.await(m -> "friend".equals(m.getType()) && "none".equals(m.getRelation())));
                        } catch (Exception e) { throw new AssertionError(e); }
                        return secret.toFile();
                    };
                    view.chooseAttachment("File");
                });
                ChatMessage answer = an.await(m -> "error".equals(m.getType()) || "message".equals(m.getType()));
                assertEquals("error NOT_FRIENDS dm:an:binh", answer.getType() + " " + answer.getContent() + " " + answer.getTo());
                chi.assertNoMessage(m -> "message".equals(m.getType()));
            } finally { runFx(view::dispose); }
        }
    }

    @Test void mediaWindowsCloseWhenTheOpenDmDisappears() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            Path picture = dir.resolve("picture.png");
            ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
            MainView view = openDm(an);
            try {
                binh.client.uploadFile("dm:an:binh", picture, "image");
                ChatMessage line = an.awaitType("message");
                runFx(() -> view.onMessage(line));
                waitFor(() -> fx(() -> thumbnail(view).isPresent()), 8_000);
                runFx(() -> thumbnail(view).orElseThrow().getOnMouseClicked().handle(null));
                assertTrue(fx(() -> showing("picture.png")), "The large image window should be open");

                runFx(() -> view.onMessage(ChatMessage.friend("binh", "Bình", null, "none")));

                assertFalse(fx(() -> showing("picture.png")), "Media of a removed DM must be released");
            } finally { runFx(view::dispose); }
        }
    }

    @Test void logoutClosesTheAddFriendDialog() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            MainView view = openDm(an);
            Stage stage = fx(() -> { Stage shown = new Stage(); shown.setScene(view.getScene()); shown.show(); return shown; });
            try {
                runFx(() -> nodes(view).stream().filter(node -> node instanceof Button button && "Thêm bạn".equals(button.getText()))
                        .map(Button.class::cast).findFirst().orElseThrow().fire());
                assertEquals(1, fx(() -> ownedBy(stage)), "The add-friend dialog should be open");

                runFx(view::dispose);

                assertEquals(0, fx(() -> ownedBy(stage)), "Logout must leave no window of the old view");
            } finally {
                runFx(() -> { view.dispose(); List.copyOf(Window.getWindows()).forEach(Window::hide); });
            }
        }
    }

    private static long ownedBy(Stage owner) {
        return Window.getWindows().stream()
                .filter(window -> window instanceof Stage stage && stage.getOwner() == owner && stage.isShowing()).count();
    }

    @Test void declinedRequestStaysLockedUntilTheServerRemovesIt() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            var chi = env.login("chi");
            MainView view = openDm(an);
            try {
                chi.client.sendFriendRequest("an");
                ChatMessage request = an.await(m -> "friend".equals(m.getType()) && "incoming".equals(m.getRelation()));
                runFx(() -> view.onMessage(request));
                runFx(() -> buttons(view, "Từ chối").get(0).fire());

                ChatMessage answer = an.await(m -> "friend".equals(m.getType()) && "none".equals(m.getRelation()));
                assertEquals("chi", answer.getUsername());
                assertEquals(List.of(true), fx(() -> buttons(view, "Từ chối").stream().map(Button::isDisabled).toList()));

                runFx(() -> view.onMessage(answer));
                assertEquals(List.of(), fx(() -> buttons(view, "Từ chối")));

                // The same person asking again gets a fresh row whose buttons work.
                runFx(() -> view.onMessage(request));
                assertEquals(List.of(false), fx(() -> buttons(view, "Từ chối").stream().map(Button::isDisabled).toList()));
            } finally { runFx(view::dispose); }
        }
    }

    /** Buttons of the view, including those inside scroll panes, whose content is no child before a window shows them. */
    private static List<Button> buttons(Node root, String text) {
        return nodes(root).stream()
                .flatMap(node -> node instanceof ScrollPane pane ? nodes(pane.getContent()).stream() : java.util.stream.Stream.of(node))
                .filter(node -> node instanceof Button button && text.equals(button.getText()))
                .map(Button.class::cast).toList();
    }

    @Test void noTlsTextInViews() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            MainView view = openDm(an);
            try {
                List<String> shown = fx(() -> {
                    List<String> texts = new ArrayList<>(shownTexts(view));
                    texts.addAll(shownTexts(new LoginView(IO, ClientConfig.fromArgs(List.of()), (client, user) -> { })));
                    return texts;
                });
                assertTrue(shown.contains("Đăng nhập") && shown.contains("Đăng xuất"), "Both views must be walked: " + shown);
                assertEquals(List.of(), shown.stream().filter(text -> text.contains("TLS")).toList());
            } finally { runFx(view::dispose); }
        }
    }

    /** Every Labeled text of a view as shown in a window, including what control skins hold. */
    private static List<String> shownTexts(Parent view) {
        Scene scene = view.getScene() != null ? view.getScene() : new Scene(view, 1000, 700);
        Stage stage = new Stage(); stage.setScene(scene); stage.show();
        try {
            view.applyCss(); view.layout();
            return nodes(view).stream().filter(Labeled.class::isInstance).map(node -> ((Labeled) node).getText())
                    .filter(Objects::nonNull).toList();
        } finally { stage.hide(); }
    }

    private static List<Node> nodes(Node root) {
        List<Node> found = new ArrayList<>(List.of(root));
        if (root instanceof Parent parent) parent.getChildrenUnmodifiable().forEach(child -> found.addAll(nodes(child)));
        return found;
    }

    private static boolean showing(String title) {
        return Window.getWindows().stream().anyMatch(window -> window instanceof Stage stage && title.equals(stage.getTitle()));
    }

    /** The clickable picture of an image bubble in the timeline. */
    private static Optional<ImageView> thumbnail(MainView view) {
        ScrollPane scroll = (ScrollPane) ((BorderPane) view.getCenter()).getCenter();
        return find(scroll.getContent(), ImageView.class).stream().filter(image -> image.getOnMouseClicked() != null).findFirst();
    }

    /** A view for {@code an} with the friend {@code binh}'s DM opened through the sidebar. */
    private MainView openDm(ChatPeers.Peer an) {
        String tmp = System.getProperty("java.io.tmpdir");
        return fx(() -> {
            System.setProperty("java.io.tmpdir", dir.toString()); // keeps the media cache inside the test directory
            try {
                MainView view = new MainView(an.client, "an", IO, () -> { });
                new Scene(view, 1000, 700);
                view.onMessage(ChatMessage.friend("binh", "Bình", null, "friends"));
                conversationList(view).getSelectionModel().select(0);
                return view;
            } finally { System.setProperty("java.io.tmpdir", tmp); }
        });
    }

    private static ListView<?> conversationList(MainView view) {
        return ((Pane) view.getLeft()).getChildren().stream().filter(ListView.class::isInstance)
                .map(node -> (ListView<?>) node).findFirst().orElseThrow();
    }
}
