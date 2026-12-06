package com.example.securechat.gui;

import com.example.securechat.model.ChatMessage;
import javafx.application.Platform;
import javafx.event.EventType;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import static com.example.securechat.gui.VideoPlayerTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Chat bubbles driven through their real controls, with attachments already present in the media cache. */
class MediaBubblesPlaybackTest {
    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "test-io"); t.setDaemon(true); return t; });
    @TempDir static Path dir;
    private static Path video, audio;
    private MediaCache cache;
    private MediaBubbles bubbles;
    private final List<Throwable> failures = new CopyOnWriteArrayList<>();

    @BeforeAll static void setUp() throws Exception {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        // Closing the last preview window must not shut the shared toolkit down for the tests that follow.
        runFx(() -> Platform.setImplicitExit(false));
        video = MediaFixtures.mp4(dir, true, true, 3);
        audio = MediaFixtures.mp4(dir, false, true, 2);
    }

    @BeforeEach void create() {
        cache = new MediaCache(dir.resolve("cache-" + UUID.randomUUID()));
        bubbles = fx(() -> new MediaBubbles(null, cache, IO, null, error -> { }));
    }

    @AfterEach void dispose() throws Exception {
        runFx(bubbles::dispose);
        waitFor(() -> noThread("media-decode") && noThread("media-release"), 5_000);
    }

    @Test @Timeout(20) void videoBubbleShowsPosterAndControls() throws Exception {
        Node bubble = bubble("video", "clip.mp4", video);
        waitForControls(bubble);
        assertEquals(1, find(bubble, ImageView.class).size());
        assertEquals("▶", playButton(bubble).getText());
        assertEquals(3, fx(() -> find(bubble, Slider.class).get(0).getMax()), 0.3);
        assertTrue(texts(bubble).contains("0:03"), texts(bubble).toString());
    }

    @Test @Timeout(20) void audioBubbleHasTitleAndNoPicture() throws Exception {
        Node bubble = bubble("audio", "voice.m4a", audio);
        waitForControls(bubble);
        assertTrue(find(bubble, ImageView.class).isEmpty());
        assertTrue(texts(bubble).contains("Tin nhắn thoại"), texts(bubble).toString());
    }

    @Test @Timeout(20) void startingSecondItemPausesTheFirst() throws Exception {
        Node first = bubble("video", "one.mp4", video), second = bubble("audio", "two.m4a", audio);
        waitForControls(first); waitForControls(second);
        runFx(() -> playButton(first).fire());
        waitFor(() -> text(first).equals("⏸"), 3_000);
        runFx(() -> playButton(second).fire());
        waitFor(() -> text(second).equals("⏸") && text(first).equals("▶"), 3_000);
        runFx(() -> playButton(second).fire());
        waitFor(() -> text(second).equals("▶"), 3_000);
    }

    @Test @Timeout(20) void disposingStopsPlayback() throws Exception {
        Node bubble = bubble("video", "clip.mp4", video);
        waitForControls(bubble);
        runFx(() -> playButton(bubble).fire());
        waitFor(() -> !noThread("media-decode"), 3_000);
        runFx(bubbles::dispose);
        waitFor(() -> noThread("media-decode"), 2_000);
    }

    @Test @Timeout(30) void closingAPreviewWindowStopsItsPlayer() throws Exception {
        String title = "preview-" + UUID.randomUUID() + ".mp4";
        ChatMessage message = cachedMessage("video", title, video);
        runFx(() -> bubbles.preview(message));
        javafx.stage.Window window = fx(() -> javafx.stage.Window.getWindows().stream().filter(w -> w instanceof javafx.stage.Stage stage && title.equals(stage.getTitle())).findFirst().orElseThrow());
        Node root = fx(() -> window.getScene().getRoot());
        waitForControls(root);
        runFx(() -> playButton(root).fire());
        waitFor(() -> !noThread("media-decode"), 3_000);
        runFx(window::hide); // the parent bubbles stay alive: only this window's player must go
        waitFor(() -> noThread("media-decode"), 3_000);
    }

    @Test @Timeout(20) void unplayableVideoOffersSaving() throws Exception {
        Node bubble = bubble("video", "bad.mp4", MediaFixtures.garbage(dir));
        waitFor(() -> texts(bubble).contains("Không phát được video này"), 8_000);
        assertEquals(List.of("Lưu về máy"), fx(() -> find(bubble, Button.class).stream().map(Button::getText).toList()));
    }

    @Test @Timeout(20) void unplayableAudioOffersSaving() throws Exception {
        Node bubble = bubble("audio", "bad.mp3", MediaFixtures.garbage(dir));
        waitFor(() -> texts(bubble).contains("Không phát được âm thanh này"), 8_000);
        assertEquals(List.of("Lưu về máy"), fx(() -> find(bubble, Button.class).stream().map(Button::getText).toList()));
    }

    @Test @Timeout(20) void videoBubbleHasSaveButton() throws Exception {
        Node bubble = bubble("video", "clip.mp4", video);
        waitForControls(bubble);
        assertEquals(1, saveButtonCount(bubble), buttonTexts(bubble).toString());
    }

    @Test @Timeout(20) void audioBubbleHasSaveButton() throws Exception {
        Node bubble = bubble("audio", "voice.m4a", audio);
        waitForControls(bubble);
        assertEquals(1, saveButtonCount(bubble), buttonTexts(bubble).toString());
    }

    @Test @Timeout(20) void imageBubbleHasOneSaveButton() throws Exception {
        Path picture = dir.resolve("picture.png");
        ImageIO.write(new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB), "png", picture.toFile());
        Node bubble = bubble("image", "picture.png", picture);
        waitFor(() -> fx(() -> find(bubble, ImageView.class).stream().anyMatch(v -> v.getImage().getProgress() == 1)), 8_000);
        assertEquals(1, saveButtonCount(bubble), buttonTexts(bubble).toString());
    }

    @Test @Timeout(20) void undisplayableImageKeepsOneSaveButton() throws Exception {
        Node bubble = bubble("image", "bad.png", MediaFixtures.garbage(dir));
        waitFor(() -> texts(bubble).contains("Không hiển thị được ảnh này"), 8_000);
        assertTrue(texts(bubble).contains("📄  bad.png"), texts(bubble).toString());
        assertEquals(1, saveButtonCount(bubble), buttonTexts(bubble).toString());
    }

    @Test @Timeout(20) void fileBubbleHasSaveButton() throws Exception {
        Node bubble = bubble("file", "report.pdf", audio);
        assertEquals(List.of("Lưu về máy"), buttonTexts(bubble));
    }

    @Test @Timeout(20) void loadingBubbleHasSaveButton() throws Exception {
        useSaving(name -> Optional.empty(), message -> new CompletableFuture<>(), IO);
        Node bubble = bubble("video", "clip.mp4", video);
        assertTrue(texts(bubble).contains("Đang tải clip.mp4…"), texts(bubble).toString());
        assertEquals(List.of("Lưu về máy"), buttonTexts(bubble));
    }

    @Test @Timeout(20) void retryReloadsBubble() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        useSaving(name -> Optional.empty(), message -> loads.incrementAndGet() == 1
                ? CompletableFuture.failedFuture(new java.io.IOException("offline")) : cached(message), IO);
        Node bubble = bubble("video", "clip.mp4", video);
        waitFor(() -> texts(bubble).contains("Không tải được tệp này"), 8_000);
        assertEquals(List.of("Thử tải lại", "Lưu về máy"), buttonTexts(bubble));
        assertTrue(texts(bubble).contains("📄  clip.mp4"), texts(bubble).toString());
        assertTrue(texts(bubble).stream().anyMatch(t -> t.endsWith(" KB") || t.endsWith(" MB")), texts(bubble).toString());
        runFx(() -> find(bubble, Button.class).stream().filter(b -> "Thử tải lại".equals(b.getText())).findFirst().orElseThrow().fire());
        waitForControls(bubble);
        assertEquals(2, loads.get());
        assertFalse(texts(bubble).contains("Không tải được tệp này"), texts(bubble).toString());
        assertFalse(buttonTexts(bubble).contains("Thử tải lại"), buttonTexts(bubble).toString());
        assertEquals(1, saveButtonCount(bubble), buttonTexts(bubble).toString());
    }

    @Test @Timeout(20) void loaderThatThrowsShowsTheFailureState() throws Exception {
        // MediaCache.get throws straight away for an invalid file id.
        useSaving(name -> Optional.empty(), message -> { throw new IllegalArgumentException("bad id"); }, IO);
        Node bubble = bubble("video", "clip.mp4", video);
        waitFor(() -> texts(bubble).contains("Không tải được tệp này"), 8_000);
        assertTrue(texts(bubble).contains("📄  clip.mp4"), texts(bubble).toString());
        assertEquals(List.of("Thử tải lại", "Lưu về máy"), buttonTexts(bubble));
    }

    @Test @Timeout(20) void saveDuringLoadWaitsForDownload() throws Exception {
        Path chosen = Files.createTempDirectory(dir, "out").resolve("clip.mp4");
        CompletableFuture<Path> download = new CompletableFuture<>();
        useSaving(name -> Optional.of(chosen), message -> download, IO);
        Node bubble = bubble("video", "clip.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        assertEquals("Đang lưu…", saveStatus(bubble));
        assertFalse(Files.exists(chosen));
        download.complete(video);
        waitFor(() -> saveStatus(bubble).equals("Đã lưu: clip.mp4"), 5_000);
        assertEquals(-1, Files.mismatch(video, chosen));
        waitForControls(bubble);
        assertEquals("Đã lưu: clip.mp4", saveStatus(bubble));
        assertEquals(1, saveButtonCount(bubble), buttonTexts(bubble).toString());
    }

    @Test @Timeout(20) void saveStatusStaysOnTheBubbleWhenAnErrorReplacesItsContent() throws Exception {
        Path garbage = MediaFixtures.garbage(dir);
        Path chosen = Files.createTempDirectory(dir, "out").resolve("bad.png");
        // Separate futures let the bubble reach its error state while the save is still running.
        CompletableFuture<Path> shown = new CompletableFuture<>(), saved = new CompletableFuture<>();
        AtomicInteger loads = new AtomicInteger();
        useSaving(name -> Optional.of(chosen), message -> loads.incrementAndGet() == 1 ? shown : saved, IO);
        Node bubble = bubble("image", "bad.png", garbage);
        runFx(() -> saveButton(bubble).fire());
        shown.complete(garbage);
        waitFor(() -> texts(bubble).contains("Không hiển thị được ảnh này"), 8_000);
        assertEquals(1, saveButtonCount(bubble), buttonTexts(bubble).toString());
        assertEquals("Đang lưu…", saveStatus(bubble));
        assertTrue(saveDisabled(bubble));
        saved.complete(garbage);
        waitFor(() -> saveStatus(bubble).equals("Đã lưu: bad.png"), 5_000);
        assertFalse(saveDisabled(bubble));
    }

    @Test @Timeout(20) void saveButtonIsDisabledWhileSaving() throws Exception {
        Path chosen = Files.createTempDirectory(dir, "out").resolve("clip.mp4");
        CompletableFuture<Path> download = new CompletableFuture<>();
        AtomicInteger loads = new AtomicInteger();
        useSaving(name -> Optional.of(chosen), message -> { loads.incrementAndGet(); return download; }, Runnable::run);
        Node bubble = bubble("file", "clip.mp4", video);
        assertFalse(saveDisabled(bubble));
        runFx(() -> saveButton(bubble).fire());
        assertTrue(saveDisabled(bubble));
        runFx(() -> saveButton(bubble).fire());
        assertEquals(1, loads.get());
        download.complete(video);
        assertFalse(saveDisabled(bubble));
    }

    @Test @Timeout(20) void saveCopiesCachedFileToChosenPath() throws Exception {
        Path chosen = Files.createTempDirectory(dir, "out").resolve("clip.mp4");
        List<String> suggested = new CopyOnWriteArrayList<>();
        useSaving(name -> { suggested.add(name); return Optional.of(chosen); }, this::cached, IO);
        Node bubble = bubble("file", "Video Tết?.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        waitFor(() -> saveStatus(bubble).equals("Đã lưu: clip.mp4"), 5_000);
        assertEquals(-1, Files.mismatch(video, chosen));
        assertEquals(List.of("Video Tết_.mp4"), suggested);
        assertEquals(List.of(chosen), list(chosen.getParent()));
    }

    @Test @Timeout(20) void saveCancelledDoesNothing() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        useSaving(name -> Optional.empty(), message -> { loads.incrementAndGet(); return cached(message); }, IO);
        Node bubble = bubble("file", "clip.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        assertEquals(0, loads.get());
        assertEquals("", saveStatus(bubble));
    }

    @Test @Timeout(20) void saveFailureReportsError() throws Exception {
        // A destination below a regular file can never be written.
        Path chosen = Files.createTempFile(dir, "blocker", ".txt").resolve("clip.mp4");
        useSaving(name -> Optional.of(chosen), this::cached, IO);
        Node bubble = bubble("file", "clip.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        waitFor(() -> !failures.isEmpty(), 5_000);
        assertEquals("Không lưu được tệp này", saveStatus(bubble));
        assertTrue(saveStatusShown(bubble));
        assertFalse(saveDisabled(bubble));
        assertEquals(1, failures.size());
    }

    @Test @Timeout(20) void saveReportsALoaderThatThrows() throws Exception {
        Path chosen = Files.createTempDirectory(dir, "out").resolve("clip.mp4");
        // MediaCache.get throws straight away for an invalid file id.
        useSaving(name -> Optional.of(chosen), message -> { throw new IllegalArgumentException("bad id"); }, IO);
        Node bubble = bubble("file", "clip.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        waitFor(() -> !failures.isEmpty(), 5_000);
        assertEquals("Không lưu được tệp này", saveStatus(bubble));
    }

    @Test @Timeout(20) @EnabledOnOs(OS.WINDOWS) void failedCopyKeepsTheExistingTarget() throws Exception {
        Path out = Files.createTempDirectory(dir, "out");
        Path chosen = Files.writeString(out.resolve("clip.mp4"), "old content");
        Path source = Files.copy(video, Files.createTempDirectory(dir, "src").resolve("clip.mp4"));
        useSaving(name -> Optional.of(chosen), message -> CompletableFuture.completedFuture(source), IO);
        Node bubble = bubble("file", "clip.mp4", video);
        // A Windows byte-range lock lets the copy start but makes reading the source fail.
        try (FileChannel channel = FileChannel.open(source, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock lock = channel.lock()) {
            runFx(() -> saveButton(bubble).fire());
            waitFor(() -> !failures.isEmpty(), 5_000);
        }
        assertTrue(Files.exists(chosen), "the file being overwritten was destroyed");
        assertEquals("old content", Files.readString(chosen));
        assertEquals(List.of(chosen), list(out));
    }

    @Test @Timeout(20) void failedMoveIntoPlaceLeavesNoTemporaryFile() throws Exception {
        Path out = Files.createTempDirectory(dir, "out");
        // A non-empty directory can never be replaced by the finished copy.
        Path chosen = Files.createDirectory(out.resolve("clip.mp4"));
        Path kept = Files.createFile(chosen.resolve("keep.txt"));
        useSaving(name -> Optional.of(chosen), this::cached, IO);
        Node bubble = bubble("file", "clip.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        waitFor(() -> !failures.isEmpty(), 5_000);
        assertEquals(List.of(chosen), list(out));
        assertEquals(List.of(kept), list(chosen));
    }

    @Test @Timeout(20) void emptySaveStatusTakesNoSpace() throws Exception {
        useSaving(name -> Optional.of(dir.resolve("never.mp4")), message -> new CompletableFuture<>(), IO);
        Node bubble = bubble("file", "clip.mp4", video);
        assertFalse(saveStatusShown(bubble));
        runFx(() -> saveButton(bubble).fire());
        assertTrue(saveStatusShown(bubble));
    }

    @Test @Timeout(20) void saveShowsProgressUntilTheDownloadCompletes() throws Exception {
        Path chosen = Files.createTempDirectory(dir, "out").resolve("clip.mp4");
        CompletableFuture<Path> download = new CompletableFuture<>();
        useSaving(name -> Optional.of(chosen), message -> download, Runnable::run);
        Node bubble = bubble("file", "clip.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        assertEquals("Đang lưu…", saveStatus(bubble));
        assertFalse(Files.exists(chosen));
        download.complete(video);
        assertEquals("Đã lưu: clip.mp4", saveStatus(bubble));
        assertEquals(-1, Files.mismatch(video, chosen));
    }

    @Test @Timeout(20) void disposingMidSaveFinishesTheCopyWithoutUpdatingTheBubble() throws Exception {
        Path chosen = Files.createTempDirectory(dir, "out").resolve("clip.mp4");
        CompletableFuture<Path> download = new CompletableFuture<>();
        // A direct executor makes the copy and the queued UI update happen as soon as the download completes.
        useSaving(name -> Optional.of(chosen), message -> download, Runnable::run);
        Node bubble = bubble("file", "clip.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        runFx(bubbles::dispose);
        download.complete(video);
        assertEquals("Đang lưu…", saveStatus(bubble));
        assertEquals(-1, Files.mismatch(video, chosen));
        assertTrue(failures.isEmpty(), failures.toString());
    }

    @Test @Timeout(20) void disposingMidSaveStillReportsACopyFailure() throws Exception {
        Path chosen = Files.createTempFile(dir, "blocker", ".txt").resolve("clip.mp4");
        CompletableFuture<Path> download = new CompletableFuture<>();
        useSaving(name -> Optional.of(chosen), message -> download, Runnable::run);
        Node bubble = bubble("file", "clip.mp4", video);
        runFx(() -> saveButton(bubble).fire());
        runFx(bubbles::dispose);
        download.complete(video);
        // Reading the status goes through the FX queue, so the queued completion has run by now.
        assertEquals("Đang lưu…", saveStatus(bubble));
        assertEquals(1, failures.size(), failures.toString());
    }

    @Test void suggestedNameSanitises() {
        assertEquals("c_d_.mp4", MediaBubbles.suggestedName("a/b\\c:d?.mp4"));
        assertEquals("Video Tết.mp4", MediaBubbles.suggestedName("Video Tết.mp4"));
        assertEquals("attachment", MediaBubbles.suggestedName(null));
        assertEquals("attachment", MediaBubbles.suggestedName(""));
    }

    @Test @Timeout(20) void draggingOrClickingTheSeekBarSeeksOnce() {
        AtomicInteger seeks = new AtomicInteger();
        Slider slider = fx(() -> { Slider s = new Slider(0, 10, 0); MediaBubbles.seekOnRelease(s, seeks::incrementAndGet); return s; });
        runFx(() -> { // drag the thumb
            slider.fireEvent(mouse(MouseEvent.MOUSE_PRESSED));
            slider.setValueChanging(true); slider.setValue(4); slider.setValueChanging(false);
            slider.fireEvent(mouse(MouseEvent.MOUSE_RELEASED));
        });
        assertEquals(1, seeks.get());
        runFx(() -> { // click on the track
            slider.fireEvent(mouse(MouseEvent.MOUSE_PRESSED)); slider.setValue(7); slider.fireEvent(mouse(MouseEvent.MOUSE_RELEASED));
        });
        assertEquals(2, seeks.get());
    }

    /** Replaces the bubbles under test with one whose save dialog and download are controlled by the test. */
    private void useSaving(MediaBubbles.SaveTarget target, Function<ChatMessage, CompletableFuture<Path>> loader, Executor work) {
        bubbles = fx(() -> new MediaBubbles(work, null, failures::add, target, loader));
    }
    private CompletableFuture<Path> cached(ChatMessage message) { return cache.get(null, message.getFileId(), message.getFileName()); }
    private static Button saveButton(Node root) {
        return find(root, Button.class).stream().filter(b -> "save".equals(b.getUserData())).findFirst().orElseThrow();
    }
    private static String saveStatus(Node root) { return fx(() -> find(saveButton(root).getParent(), Label.class).get(0).getText()); }
    private static boolean saveStatusShown(Node root) {
        return fx(() -> { Label status = find(saveButton(root).getParent(), Label.class).get(0); return status.isVisible() && status.isManaged(); });
    }
    private static List<Path> list(Path directory) throws java.io.IOException {
        try (var paths = Files.list(directory)) { return paths.toList(); }
    }
    private static boolean saveDisabled(Node root) { return fx(() -> saveButton(root).isDisabled()); }

    private static MouseEvent mouse(EventType<MouseEvent> type) {
        return new MouseEvent(type, 0, 0, 0, 0, MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, false, null);
    }

    private Node bubble(String kind, String name, Path content) throws Exception {
        ChatMessage message = cachedMessage(kind, name, content);
        return fx(() -> bubbles.create(message));
    }

    private ChatMessage cachedMessage(String kind, String name, Path content) throws Exception {
        String id = UUID.randomUUID().toString();
        Path cached = cache.pathFor(id, name);
        Files.createDirectories(cached.getParent()); Files.copy(content, cached);
        ChatMessage message = ChatMessage.fileStart(id, "lobby", name, "application/octet-stream", Files.size(cached), kind);
        return message;
    }

    private static void waitForControls(Node bubble) throws InterruptedException {
        waitFor(() -> fx(() -> playButton(bubble) != null), 8_000);
    }
    private static Button playButton(Node root) {
        return find(root, Button.class).stream().filter(b -> b.getStyleClass().contains("media-play")).findFirst().orElse(null);
    }
    private static String text(Node bubble) { return fx(() -> playButton(bubble).getText()); }
    private static List<String> buttonTexts(Node bubble) { return fx(() -> find(bubble, Button.class).stream().map(Button::getText).toList()); }
    private static long saveButtonCount(Node bubble) { return buttonTexts(bubble).stream().filter("Lưu về máy"::equals).count(); }
    private static List<String> texts(Node bubble) { return fx(() -> find(bubble, Label.class).stream().map(Label::getText).toList()); }
    private static <T> List<T> find(Node root, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof Parent parent && !(root instanceof javafx.scene.control.Control)) parent.getChildrenUnmodifiable().forEach(child -> found.addAll(find(child, type)));
        return found;
    }
    private static boolean noThread(String name) {
        return Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.isAlive() && name.equals(t.getName()));
    }
}
