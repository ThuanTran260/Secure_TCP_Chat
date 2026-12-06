package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.model.ChatMessage;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.stage.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;

/** Owns players so a conversation switch or window close releases native resources. */
public final class MediaBubbles {
    private final Executor work;
    private final Window owner;
    private final Consumer<Throwable> errors;
    private final SaveTarget target;
    /** Resolves a message to its complete local file, downloading it if needed. */
    private final Function<ChatMessage, CompletableFuture<Path>> loader;
    private final List<VideoPlayer> players = new ArrayList<>();
    /** The item most recently started; starting another one pauses it. */
    private VideoPlayer active;
    private final List<Stage> previews = new ArrayList<>();
    private boolean disposed;

    /** Asks where an attachment should be saved; empty means the user cancelled. */
    @FunctionalInterface
    interface SaveTarget { Optional<Path> choose(String suggestedName); }

    public MediaBubbles(ChatClient client, MediaCache cache, Executor work, Window owner, Consumer<Throwable> errors) {
        this(work, owner, errors, saveDialog(owner), message -> cache.get(client, message.getFileId(), message.getFileName()));
    }

    MediaBubbles(Executor work, Window owner, Consumer<Throwable> errors, SaveTarget target,
                 Function<ChatMessage, CompletableFuture<Path>> loader) {
        this.work = work; this.owner = owner; this.errors = errors; this.target = target; this.loader = loader;
    }

    public Node create(ChatMessage message) {
        // Only the content is rebuilt between states, so a running save keeps reporting on a visible label.
        VBox content = new VBox(8);
        VBox box = new VBox(8, content, saveRow(message)); box.setMaxWidth(340);
        if ("file".equals(message.getKind())) fileCard(content, message);
        else load(content, message);
        return box;
    }

    private void load(VBox box, ChatMessage message) {
        Label loading = new Label("Đang tải " + name(message) + "…"); loading.getStyleClass().add("muted");
        box.getChildren().setAll(loading);
        // Composing turns an exception thrown by the loader itself into an ordinary load failure.
        CompletableFuture.completedFuture(message).thenCompose(loader).whenComplete((path, failure) -> Platform.runLater(() -> {
            if (disposed) return;
            if (failure != null) { loadFailed(box, message); return; }
            switch (message.getKind()) {
                case "image" -> { box.getChildren().clear(); image(box, message, path); }
                // The loading label stays until the player opens.
                case "video", "audio" -> player(box, message, path);
                default -> { box.getChildren().clear(); fileCard(box, message); }
            }
        }));
    }

    private void loadFailed(VBox box, ChatMessage message) {
        Button retry = new Button("Thử tải lại"); retry.getStyleClass().add("media-action");
        retry.setOnAction(event -> load(box, message));
        box.getChildren().setAll(new Label("Không tải được tệp này"));
        fileCard(box, message);
        box.getChildren().add(retry);
    }

    private void image(VBox box, ChatMessage message, Path path) {
        Image image = new Image(path.toUri().toString(), 0, 0, true, true, true);
        ImageView view = new ImageView(image); view.setFitWidth(240); view.setFitHeight(240); view.setPreserveRatio(true); view.setSmooth(true);
        view.setCursor(Cursor.HAND); view.setOnMouseClicked(event -> preview(image, name(message)));
        box.getChildren().add(view);
        image.errorProperty().addListener((observable, oldValue, failed) -> { if (failed) imageFailed(box, message); });
        if (image.isError()) imageFailed(box, message);
    }

    /** Opens the large-image window; it is owned by this instance, so dispose closes it. */
    void preview(Image image, String title) {
        Stage preview = new Stage(); preview.initOwner(owner); preview.setTitle(title);
        ImageView full = new ImageView(image); full.setPreserveRatio(true);
        StackPane pane = new StackPane(full); pane.setPadding(new Insets(16)); pane.setStyle("-fx-background-color: #17202e;");
        full.fitWidthProperty().bind(pane.widthProperty().subtract(32)); full.fitHeightProperty().bind(pane.heightProperty().subtract(32));
        preview.setScene(new Scene(pane, 800, 600)); previews.add(preview);
        preview.setOnHidden(hidden -> previews.remove(preview)); preview.show();
    }

    /**
     * Opens a window with the same player or file card a chat bubble shows for this attachment. The window gets
     * its own instance, so closing it stops and releases its player, even one that is still loading.
     */
    void preview(ChatMessage message) {
        MediaBubbles own = new MediaBubbles(work, owner, errors, target, loader);
        Stage preview = new Stage(); preview.initOwner(owner); preview.setTitle(name(message));
        StackPane pane = new StackPane(own.create(message)); pane.setPadding(new Insets(16));
        preview.setScene(new Scene(pane, 400, 480)); previews.add(preview);
        preview.setOnHidden(hidden -> { previews.remove(preview); own.dispose(); }); preview.show();
    }

    private void imageFailed(VBox box, ChatMessage message) {
        box.getChildren().setAll(new Label("Không hiển thị được ảnh này"));
        fileCard(box, message);
    }

    private void player(VBox box, ChatMessage message, Path path) {
        boolean video = "video".equals(message.getKind());
        VideoPlayer.open(path, 320, 320, work).whenComplete((player, failure) -> Platform.runLater(() -> {
            if (disposed) { if (player != null) player.dispose(); return; }
            box.getChildren().clear();
            if (failure != null) { playbackFailed(box, message, video); return; }
            players.add(player); controls(box, message, player, video);
        }));
    }

    private void controls(VBox box, ChatMessage message, VideoPlayer player, boolean video) {
        // The Group gives a rotated picture its on-screen size in the layout.
        if (video && player.hasVideo()) box.getChildren().add(new Group(player.view()));
        else { Label title = new Label(video ? name(message) : "Tin nhắn thoại"); title.getStyleClass().add("attachment-title"); box.getChildren().add(title); }
        Button play = new Button("▶"); play.getStyleClass().add("media-play");
        String total = MediaTiming.format(player.durationMicros());
        Label time = new Label(total); time.getStyleClass().add("muted");
        Slider seek = new Slider(0, Math.max(1, player.durationMicros() / 1_000_000d), 0); seek.setPrefWidth(video ? 200 : 160); HBox.setHgrow(seek, Priority.ALWAYS);
        play.setOnAction(event -> {
            if (player.playingProperty().get()) { player.pause(); return; }
            if (active != null && active != player) active.suspend();
            active = player; player.play();
        });
        player.playingProperty().addListener((observable, previous, playing) -> play.setText(playing ? "⏸" : "▶"));
        player.positionMicrosProperty().addListener((observable, previous, position) -> {
            if (!seek.isValueChanging() && !seek.isPressed()) seek.setValue(position.longValue() / 1_000_000d);
            time.setText(MediaTiming.format(position.longValue()) + " / " + total);
        });
        seekOnRelease(seek, () -> player.seek(Math.round(seek.getValue() * 1_000_000)));
        player.setOnError(error -> {
            player.dispose(); players.remove(player); if (active == player) active = null;
            box.getChildren().clear(); playbackFailed(box, message, video);
        });
        HBox controls = new HBox(8, play, seek, time); controls.setAlignment(Pos.CENTER_LEFT); box.getChildren().add(controls);
    }

    /** Runs {@code seek} once per gesture: when a thumb drag ends, or on mouse release after a track click. */
    static void seekOnRelease(Slider slider, Runnable seek) {
        boolean[] dragged = {false};
        slider.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> dragged[0] = false);
        slider.valueChangingProperty().addListener((observable, previous, changing) -> {
            if (changing) dragged[0] = true; else seek.run();
        });
        slider.setOnMouseReleased(event -> { if (!dragged[0]) seek.run(); });
    }

    private void playbackFailed(VBox box, ChatMessage message, boolean video) {
        box.getChildren().add(new Label(video ? "Không phát được video này" : "Không phát được âm thanh này"));
        fileCard(box, message);
    }

    private void fileCard(VBox box, ChatMessage message) {
        Label title = new Label("📄  " + name(message)); title.setWrapText(true); title.setMaxWidth(310); title.getStyleClass().add("attachment-title");
        long size = message.getSize() == null ? 0 : message.getSize();
        Label length = new Label(String.format(Locale.ROOT, "%.1f %s", size >= 1024 * 1024 ? size / (1024d * 1024) : size / 1024d, size >= 1024 * 1024 ? "MB" : "KB")); length.getStyleClass().add("muted");
        box.getChildren().addAll(title, length);
    }

    /** The "Lưu về máy" button with its status line; shared with the group file list. */
    Node saveRow(ChatMessage message) {
        Button save = new Button("Lưu về máy"); save.getStyleClass().add("media-action"); save.setUserData("save");
        Label status = new Label(); status.getStyleClass().add("muted"); status.setWrapText(true); status.setMaxWidth(310);
        // An empty label would still reserve a line below every attachment.
        status.visibleProperty().bind(status.textProperty().isNotEmpty()); status.managedProperty().bind(status.visibleProperty());
        save.setOnAction(event -> save(message, save, status));
        return new VBox(4, save, status);
    }

    private void save(ChatMessage message, Button button, Label status) {
        Optional<Path> chosen = target.choose(suggestedName(message.getFileName()));
        if (chosen.isEmpty()) return;
        Path destination = chosen.get();
        // Disabled until this save ends, so two copies never write the same target in parallel.
        button.setDisable(true);
        status.setText("Đang lưu…");
        // Composing turns an exception thrown by the loader itself into an ordinary save failure.
        CompletableFuture.completedFuture(message).thenCompose(loader).thenAcceptAsync(path -> {
            try { copyIntoPlace(path, destination); }
            catch (Exception e) { throw new CompletionException(e); }
        }, work).whenComplete((done, failure) -> Platform.runLater(() -> {
            if (!disposed) {
                button.setDisable(false);
                status.setText(failure == null ? "Đã lưu: " + destination.getFileName() : "Không lưu được tệp này");
            }
            // Reported even after a conversation switch, otherwise the user believes the file was saved.
            if (failure != null) errors.accept(failure);
        }));
    }

    /** Copies beside the destination first, so a failed copy never leaves a truncated file at the chosen path. */
    private static void copyIntoPlace(Path source, Path destination) throws IOException {
        Path part = destination.resolveSibling(UUID.randomUUID() + ".part");
        try {
            Files.copy(source, part);
            try { Files.move(part, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(part, destination, StandardCopyOption.REPLACE_EXISTING); }
        } finally {
            // Best effort: a cleanup problem must not hide why the save failed.
            try { Files.deleteIfExists(part); } catch (IOException ignored) { }
        }
    }

    private static SaveTarget saveDialog(Window owner) {
        return suggestedName -> {
            FileChooser chooser = new FileChooser(); chooser.setTitle("Lưu tệp về máy");
            chooser.setInitialFileName(suggestedName);
            return Optional.ofNullable(chooser.showSaveDialog(owner)).map(File::toPath);
        };
    }

    /** The last path segment of {@code fileName} with characters that file systems reject replaced. */
    static String suggestedName(String fileName) {
        if (fileName == null) return "attachment";
        String safe = fileName.replace('\\', '/'); safe = safe.substring(safe.lastIndexOf('/') + 1).replaceAll("[<>:\"|?*\\p{Cntrl}]", "_");
        return safe.isBlank() ? "attachment" : safe;
    }

    private static String name(ChatMessage message) { return message.getFileName() == null ? "Tệp đính kèm" : message.getFileName(); }
    public void dispose() { disposed = true; active = null; players.forEach(VideoPlayer::dispose); players.clear(); List.copyOf(previews).forEach(Stage::close); previews.clear(); }
}
