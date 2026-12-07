package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.model.ChatMessage;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Window;

/**
 * Group panel: members with owner actions, and the files shared in the group. It follows {@link ChatState}
 * while open and closes itself when the user is no longer in the group. Every client call runs through
 * {@code runner}, so none of them happens on the FX thread.
 */
public final class GroupInfoDialog extends Dialog<Void> {
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final int TILE = 96;
    private static final int MAX_NAME = 50;
    private final ChatClient client;
    private final ChatState state;
    private final AvatarImages avatars;
    private final MediaCache cache;
    private final String groupId;
    private final Consumer<MainView.Work> runner;
    private final Consumer<String> openProfile;
    private final Label name = new Label();
    private final Label count = new Label();
    private final Button rename = new Button("Đổi tên nhóm");
    private final Button addMembers = new Button("Thêm thành viên");
    private final VBox memberRows = new VBox(8);
    /** Registered on the state and the avatar cache only while the dialog is shown. */
    private final Runnable listener = this::render;
    private final FlowPane mediaGrid = new FlowPane(8, 8);
    /** The media grid with the button that asks for its next page. */
    private final VBox mediaBox = new VBox(mediaGrid);
    private final TilePages mediaPages = new TilePages();
    /** The tiles of {@code shownFiles} by file id, so "Xem thêm" does not decode the shown photos again. */
    private final Map<String, Node> mediaTiles = new HashMap<>();
    /** A failed tile has left {@code mediaTiles}, so the next refresh builds it again. */
    private boolean retryTiles;
    /** Tiles download as they are built, so none is built before the media tab has been selected. */
    private boolean mediaOpened;
    private final VBox fileRows = new VBox(10);
    private final StackPane mediaPane = new StackPane();
    private final StackPane filePane = new StackPane();
    /** Created per opening, because a disposed MediaBubbles cannot be reused. */
    private MediaBubbles media;
    /** The file list the two tabs were built from; compared by identity, as the state swaps in a new list. */
    private List<ChatState.SharedFile> shownFiles;

    public GroupInfoDialog(Window owner, ChatClient client, ChatState state, AvatarImages avatars, MediaCache cache,
                           String groupId, Consumer<MainView.Work> runner, Executor work, Consumer<Throwable> errors,
                           Consumer<String> openProfile) {
        this.client = client; this.state = state; this.avatars = avatars; this.cache = cache; this.groupId = groupId;
        this.runner = runner; this.openProfile = openProfile;
        initOwner(owner); initModality(Modality.NONE); setTitle("Thông tin nhóm");
        getDialogPane().getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        getDialogPane().getButtonTypes().add(new ButtonType("Đóng", ButtonBar.ButtonData.CANCEL_CLOSE));
        name.getStyleClass().add("chat-title"); count.getStyleClass().add("muted");
        rename.getStyleClass().add("small-button"); rename.setOnAction(event -> rename());
        VBox heading = new VBox(4, name, count); HBox.setHgrow(heading, Priority.ALWAYS); heading.setMinWidth(0);
        HBox top = new HBox(10, heading, rename); top.setAlignment(Pos.CENTER_LEFT);
        addMembers.getStyleClass().add("small-button"); addMembers.setOnAction(event -> addMembers());
        ScrollPane memberScroll = scroll(memberRows);
        VBox memberPane = new VBox(10, addMembers, memberScroll); memberPane.setPadding(new Insets(10));
        VBox.setVgrow(memberScroll, Priority.ALWAYS);
        Tab members = new Tab("Thành viên", memberPane);
        mediaGrid.setPadding(new Insets(10)); fileRows.setPadding(new Insets(10));
        mediaBox.setAlignment(Pos.TOP_CENTER);
        mediaPane.getChildren().setAll(scroll(mediaBox)); filePane.getChildren().setAll(scroll(fileRows));
        Tab photos = new Tab("Ảnh/Video", mediaPane);
        photos.selectedProperty().addListener((observable, previous, selected) -> {
            if (selected && !mediaOpened && shownFiles != null) { mediaOpened = true; renderMedia(); }
        });
        TabPane tabs = new TabPane(members, photos, new Tab("File", filePane));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        Button leave = new Button("Rời nhóm"); leave.getStyleClass().addAll("small-button", "danger-button"); leave.setOnAction(event -> leave());
        VBox content = new VBox(12, top, tabs, leave); content.setPadding(new Insets(8)); content.setPrefSize(440, 520);
        VBox.setVgrow(tabs, Priority.ALWAYS);
        getDialogPane().setContent(content);
        // Taken now: a closed dialog's pane has no scene when the showing event of its next opening fires.
        Window window = getDialogPane().getScene().getWindow();
        setOnShowing(event -> {
            media = new MediaBubbles(client, cache, work, window, errors);
            shownFiles = null;
            mediaOpened = photos.isSelected();
            runner.accept(() -> client.requestFileList(groupId));
            refresh();
            listen();
        });
        setOnHidden(event -> { unlisten(); if (media != null) media.dispose(); media = null; });
    }

    private void listen() {
        unlisten(); // showing fires again for a dialog that is already open
        state.addListener(listener);
        // Member rows are built with letter avatars first; redraw them once a photo has downloaded.
        avatars.addLoadListener(listener);
    }

    private void unlisten() {
        state.removeListener(listener);
        avatars.removeLoadListener(listener);
    }

    /** Files shown under Ảnh/Video: images and videos, in the given order. */
    static List<ChatState.SharedFile> media(List<ChatState.SharedFile> files) {
        return files.stream().filter(file -> "image".equals(file.kind()) || "video".equals(file.kind())).toList();
    }

    /** Files shown under File: documents and audio, in the given order. */
    static List<ChatState.SharedFile> documents(List<ChatState.SharedFile> files) {
        return files.stream().filter(file -> "file".equals(file.kind()) || "audio".equals(file.kind())).toList();
    }

    /** 1024-based size text: {@code 512 B}, {@code 1.5 KB}, {@code 2.0 MB}. */
    static String formatSize(long bytes) {
        if (bytes < 1024) return Math.max(bytes, 0) + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024d);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024d * 1024));
    }

    private static ScrollPane scroll(Node content) {
        ScrollPane scroll = new ScrollPane(content); scroll.setFitToWidth(true); scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return scroll;
    }

    private void render() {
        if (isShowing()) refresh();
    }

    private void refresh() {
        Optional<ChatState.Conversation> found = state.conversations().stream().filter(c -> c.id().equals(groupId)).findFirst();
        if (found.isEmpty()) { hide(); return; } // I left or was removed.
        ChatState.Conversation group = found.get();
        String owner = state.groupOwner(groupId).orElse(null);
        boolean iOwn = owner != null && owner.equalsIgnoreCase(state.me());
        name.setText(group.title()); count.setText(group.members().size() + " thành viên");
        rename.setManaged(iOwn); rename.setVisible(iOwn);
        List<String> candidates = addable(group);
        addMembers.setDisable(candidates.isEmpty());
        List<Node> rows = new ArrayList<>();
        for (String member : group.members()) rows.add(memberRow(member, owner != null && owner.equalsIgnoreCase(member), iOwn));
        memberRows.getChildren().setAll(rows);
        List<ChatState.SharedFile> files = state.sharedFiles(groupId);
        if (files != shownFiles && media != null) { shownFiles = files; renderFiles(files); }
        else if (retryTiles) renderMedia();
    }

    private Node memberRow(String member, boolean owner, boolean iOwn) {
        Label title = new Label(state.displayName(member)); title.getStyleClass().add("conversation-title"); title.setMinWidth(0);
        Label handle = new Label("@" + member); handle.getStyleClass().add("muted");
        VBox text = new VBox(3, title, handle); HBox.setHgrow(text, Priority.ALWAYS); text.setMinWidth(0);
        Node photo = avatars.avatar(state, member, 40);
        MainView.onClick(() -> openProfile.accept(member), photo, text);
        HBox row = new HBox(10, photo, text);
        row.setAlignment(Pos.CENTER_LEFT); row.getStyleClass().add("friend-row");
        if (owner) { Label badge = new Label("Trưởng nhóm"); badge.getStyleClass().add("owner-badge"); row.getChildren().add(badge); }
        if (iOwn && !member.equalsIgnoreCase(state.me())) {
            Button remove = new Button("Xóa khỏi nhóm"); remove.getStyleClass().addAll("small-button", "danger-button");
            remove.setOnAction(event -> { remove.setDisable(true); runner.accept(() -> client.removeGroupMember(groupId, member)); });
            row.getChildren().add(remove);
        }
        return row;
    }

    /** Friends of mine who are not in the group yet; the server only lets me add my own friends. */
    private List<String> addable(ChatState.Conversation group) {
        return state.friends().stream().map(ChatState.Person::username).filter(user -> !group.members().contains(user)).sorted().toList();
    }

    private void addMembers() {
        ChatState.Conversation group = state.conversations().stream().filter(c -> c.id().equals(groupId)).findFirst().orElse(null);
        if (group == null) return;
        Dialog<List<String>> picker = new Dialog<>();
        picker.initOwner(getDialogPane().getScene().getWindow()); picker.setTitle("Thêm thành viên"); picker.setHeaderText("Thêm thành viên");
        picker.getDialogPane().getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        VBox choices = new VBox(10); Map<String, CheckBox> boxes = new TreeMap<>();
        for (String user : addable(group)) {
            CheckBox check = new CheckBox(state.displayName(user) + "  @" + user); boxes.put(user, check); choices.getChildren().add(check);
        }
        ScrollPane scroll = new ScrollPane(choices); scroll.setFitToWidth(true); scroll.setPrefViewportHeight(230);
        VBox content = new VBox(scroll); content.setPadding(new Insets(8)); content.setPrefWidth(360);
        picker.getDialogPane().setContent(content);
        ButtonType add = new ButtonType("Thêm", ButtonBar.ButtonData.OK_DONE);
        picker.getDialogPane().getButtonTypes().addAll(add, new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE));
        Node confirm = picker.getDialogPane().lookupButton(add); confirm.setDisable(true);
        boxes.values().forEach(check -> check.selectedProperty().addListener((observable, previous, selected) ->
                confirm.setDisable(boxes.values().stream().noneMatch(CheckBox::isSelected))));
        picker.setResultConverter(button -> button == add
                ? boxes.entrySet().stream().filter(entry -> entry.getValue().isSelected()).map(Map.Entry::getKey).toList() : null);
        picker.showAndWait().filter(selected -> !selected.isEmpty()).ifPresent(selected -> runner.accept(() -> client.addGroupMembers(groupId, selected)));
    }

    private void rename() {
        TextInputDialog input = new TextInputDialog(name.getText());
        input.initOwner(getDialogPane().getScene().getWindow()); input.setTitle("Đổi tên nhóm"); input.setHeaderText("Đổi tên nhóm");
        input.setContentText("Tên nhóm (1–50 ký tự)");
        input.getDialogPane().getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        Node ok = input.getDialogPane().lookupButton(ButtonType.OK);
        ok.disableProperty().bind(input.getEditor().textProperty().map(text -> text.isBlank() || text.strip().length() > MAX_NAME));
        input.showAndWait().map(String::strip).filter(text -> !text.equals(name.getText()))
                .ifPresent(text -> runner.accept(() -> client.renameGroup(groupId, text)));
    }

    private void leave() {
        ButtonType yes = new ButtonType("Rời nhóm", ButtonBar.ButtonData.OK_DONE);
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, "Bạn có chắc muốn rời nhóm này?", yes, new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE));
        confirm.initOwner(getDialogPane().getScene().getWindow()); confirm.setTitle("Rời nhóm"); confirm.setHeaderText(null);
        confirm.showAndWait().filter(button -> button == yes).ifPresent(button -> runner.accept(() -> client.leaveGroup(groupId)));
    }

    private void renderFiles(List<ChatState.SharedFile> files) {
        fileRows.getChildren().clear();
        mediaTiles.clear();
        List<ChatState.SharedFile> visual = media(files), documents = documents(files);
        mediaPane.getChildren().setAll(visual.isEmpty() ? empty("Chưa có ảnh hoặc video") : scroll(mediaBox));
        filePane.getChildren().setAll(documents.isEmpty() ? empty("Chưa có file") : scroll(fileRows));
        for (ChatState.SharedFile file : documents) fileRows.getChildren().add(fileRow(file));
        renderMedia();
    }

    private void renderMedia() {
        retryTiles = false;
        mediaGrid.getChildren().clear();
        mediaBox.getChildren().setAll(mediaGrid);
        if (!mediaOpened) return;
        List<ChatState.SharedFile> source = shownFiles, visual = media(source);
        for (ChatState.SharedFile file : visual.subList(0, mediaPages.shown(visual.size())))
            mediaGrid.getChildren().add(mediaTiles.computeIfAbsent(file.fileId(), id -> tile(file, source)));
        if (mediaPages.hasMore(visual.size())) {
            Button more = new Button("Xem thêm"); more.getStyleClass().add("small-button");
            VBox.setMargin(more, new Insets(0, 0, 10, 0));
            more.setOnAction(event -> { mediaPages.more(); renderMedia(); });
            mediaBox.getChildren().add(more);
        }
    }

    private static Node empty(String text) {
        Label label = new Label(text); label.getStyleClass().add("muted");
        StackPane pane = new StackPane(label); pane.setPadding(new Insets(40)); return pane;
    }

    /** An attachment-shaped message, so the chat bubbles' save and preview code can serve this list too. */
    private static ChatMessage asMessage(ChatState.SharedFile file) {
        ChatMessage message = new ChatMessage();
        message.setFileId(file.fileId()); message.setFileName(file.fileName()); message.setMime(file.mime());
        message.setSize(file.size()); message.setKind(file.kind()); message.setFrom(file.uploader());
        return message;
    }

    private Node tile(ChatState.SharedFile file, List<ChatState.SharedFile> source) {
        ChatMessage message = asMessage(file); MediaBubbles owner = media;
        Label label = new Label("video".equals(file.kind()) ? "▶" : "…"); label.getStyleClass().add("media-tile-label");
        StackPane tile = new StackPane(label); tile.getStyleClass().add("media-tile"); tile.setPrefSize(TILE, TILE); tile.setMinSize(TILE, TILE); tile.setMaxSize(TILE, TILE);
        Tooltip.install(tile, new Tooltip(file.fileName()));
        if ("video".equals(file.kind())) {
            tile.setCursor(Cursor.HAND); tile.setOnMouseClicked(event -> owner.preview(message));
            return tile;
        }
        Runnable failed = () -> {
            label.setText("⚠"); tile.getChildren().setAll(label); tile.setCursor(Cursor.DEFAULT); tile.setOnMouseClicked(null);
            if (mediaTiles.remove(file.fileId(), tile)) retryTiles = true;
        };
        try {
            // Off the FX thread: the cache downloads on its own pool and answers when the file is complete.
            cache.get(client, file.fileId(), file.fileName()).whenComplete((path, failure) -> Platform.runLater(() -> {
                if (source != shownFiles || media != owner) return; // The list was rebuilt or the panel closed meanwhile.
                if (failure != null || path == null) { failed.run(); return; }
                String uri = path.toUri().toString();
                Image image = new Image(uri, TILE, TILE, true, true, true);
                image.errorProperty().addListener((observable, previous, error) -> failed.run()); // decoding is in the background
                ImageView view = new ImageView(image);
                view.setFitWidth(TILE); view.setFitHeight(TILE); view.setPreserveRatio(true);
                tile.getChildren().setAll(view); tile.setCursor(Cursor.HAND);
                tile.setOnMouseClicked(event -> owner.preview(new Image(uri, 0, 0, true, true, true), file.fileName()));
            }));
        } catch (RuntimeException invalid) { label.setText("⚠"); }
        return tile;
    }

    private Node fileRow(ChatState.SharedFile file) {
        Label icon = new Label("audio".equals(file.kind()) ? "🎵" : "📄"); icon.getStyleClass().add("file-icon");
        Label title = new Label(file.fileName()); title.getStyleClass().add("attachment-title"); title.setWrapText(true); title.setMaxWidth(320);
        String when = file.timestamp() > 0 ? " · " + WHEN.format(Instant.ofEpochMilli(file.timestamp()).atZone(ZoneId.systemDefault())) : "";
        Label meta = new Label(formatSize(file.size()) + " · " + state.displayName(file.uploader()) + when); meta.getStyleClass().add("muted"); meta.setWrapText(true); meta.setMaxWidth(320);
        VBox text = new VBox(4, title, meta, media.saveRow(asMessage(file))); HBox.setHgrow(text, Priority.ALWAYS); text.setMinWidth(0);
        HBox row = new HBox(10, icon, text); row.setAlignment(Pos.TOP_LEFT); row.getStyleClass().add("friend-row");
        return row;
    }
}
