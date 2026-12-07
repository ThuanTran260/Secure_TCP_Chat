package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.model.MessageType;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.*;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import java.io.File;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

public final class MainView extends BorderPane {
    private final ChatClient client;
    private final String me;
    private final Executor work;
    private final Runnable onLogout;
    private final ExecutorService commands = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "chat-ui-send"); thread.setDaemon(true); return thread;
    });
    private final ChatState state;
    private final ListView<ChatState.Conversation> conversations = new ListView<>();
    private final VBox timeline = new VBox(10);
    private final ScrollPane scroll = new ScrollPane(timeline);
    private final Label title = new Label();
    private final Label subtitle = new Label();
    private final Label banner = new Label();
    private final TextField composer = new TextField();
    private final Button send = new Button("Gửi");
    private final Button emoji = new Button();
    private final Button info = new Button("ⓘ");
    private final Button attach = new Button("＋");
    private final Button mic = new Button("●");
    private final Label recordClock = new Label();
    private final Label notice = new Label("Hai bạn chưa là bạn bè");
    private final Label profileName = new Label();
    private final Label profileHandle = new Label();
    private final StackPane profileAvatar = new StackPane();
    private final StackPane headerAvatar = new StackPane();
    private final VBox requestRows = new VBox(8);
    private final Label requestTitle = new Label();
    private final VBox requests = new VBox(requestTitle, requestRows);
    private final AvatarImages avatars;
    private final String meKey;
    private AddFriendDialog addFriend;
    private final Map<String, GroupInfoDialog> groupInfos = new HashMap<>();
    final Map<String, ProfileWindow> profileWindows = new HashMap<>();
    /** Owns the large-photo windows of the profile pages, so switching conversation leaves them open. */
    private MediaBubbles profileMedia;
    /** The other user of the open DM; null for a group or when nothing is open. */
    private String headerPeer;
    private boolean strangerDm;
    private final VoiceRecorder recorder = new VoiceRecorder();
    private final Set<String> requestedHistory = new HashSet<>();
    /** Requesters whose accept/decline is in flight; their buttons stay disabled across refreshes. FX thread only. */
    private final Set<String> responding = new HashSet<>();
    private final Map<ChatMessage, Node> bubbles = new IdentityHashMap<>();
    private final Map<String, String> pendingUploads = new LinkedHashMap<>();
    private final ErrorPopups errorPopups = new ErrorPopups();
    private final MediaCache cache;
    private final Timeline recordTimer;
    private MediaBubbles media;
    /** Shows the attachment chooser (null result = cancelled); tests replace it, the native dialog cannot be driven. */
    Function<FileChooser, File> openDialog = chooser -> chooser.showOpenDialog(getScene().getWindow());
    /** The conversation shown, or null when none is open. */
    private String opened;
    private boolean refreshing;
    private boolean recordingUi;
    private boolean recordingBusy;
    private boolean disconnected;
    private boolean disposed;
    private long recordStarted;
    private String recordConversation;

    public MainView(ChatClient client, String me, Executor work, Runnable onLogout) {
        this.client = client; this.me = me; this.work = work; this.onLogout = onLogout; state = new ChatState(me);
        meKey = me.trim().toLowerCase(Locale.ROOT);
        String cacheName = me.replaceAll("[^\\p{L}\\p{N}_-]", "_");
        cache = new MediaCache(Path.of(System.getProperty("java.io.tmpdir"), "securechat-cache", cacheName.isBlank() ? "user" : cacheName));
        avatars = new AvatarImages(client, cache, this::refresh);
        getStyleClass().add("main-root");
        VBox sidebar = new VBox(); sidebar.getStyleClass().add("sidebar"); sidebar.setPrefWidth(320); sidebar.setMinWidth(300); sidebar.setMaxWidth(320);
        profileName.getStyleClass().add("profile-name"); profileName.setMaxWidth(Double.MAX_VALUE);
        profileHandle.getStyleClass().add("profile-status");
        VBox profileText = new VBox(4, profileName, profileHandle); HBox.setHgrow(profileText, Priority.ALWAYS); profileText.setMinWidth(0);
        onClick(() -> openProfile(me), profileAvatar, profileText);
        Tooltip.install(profileText, new Tooltip("Thông tin tài khoản"));
        Button addFriendButton = new Button("Thêm bạn"); addFriendButton.getStyleClass().add("small-button"); addFriendButton.setOnAction(event -> openAddFriend());
        Button group = new Button("＋"); group.getStyleClass().add("round-button"); group.setTooltip(new Tooltip("Tạo nhóm")); group.setAccessibleText("Tạo nhóm");
        group.setOnAction(event -> new CreateGroupDialog(getScene().getWindow(), state.friends()).showAndWait()
                .ifPresent(result -> run(() -> client.createGroup(result.name(), result.members()))));
        HBox profile = new HBox(10, profileAvatar, profileText, addFriendButton, group); profile.setAlignment(Pos.CENTER_LEFT); profile.getStyleClass().add("profile");
        requestTitle.getStyleClass().add("sidebar-section");
        ScrollPane requestScroll = new ScrollPane(requestRows); requestScroll.setFitToWidth(true); requestScroll.setMaxHeight(190);
        requestScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER); requestScroll.getStyleClass().add("request-scroll");
        requests.getChildren().setAll(requestTitle, requestScroll); requests.setManaged(false); requests.setVisible(false);
        Label section = new Label("TIN NHẮN"); section.getStyleClass().add("sidebar-section");
        conversations.getStyleClass().add("conversation-list"); conversations.setCellFactory(list -> new ConversationCell(state, avatars, me, this::confirmUnfriend)); VBox.setVgrow(conversations, Priority.ALWAYS);
        conversations.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> {
            if (!refreshing && selected != null && !selected.id().equals(opened)) open(selected.id());
        });
        Button logout = new Button("Đăng xuất"); logout.getStyleClass().add("small-button"); logout.setOnAction(event -> confirmLogout());
        VBox.setMargin(logout, new Insets(12, 20, 16, 20));
        sidebar.getChildren().addAll(profile, requests, section, conversations, logout); setLeft(sidebar);
        title.getStyleClass().add("chat-title"); subtitle.getStyleClass().add("muted");
        VBox heading = new VBox(5, title, subtitle); HBox.setHgrow(heading, Priority.ALWAYS);
        info.getStyleClass().add("header-info-button"); info.setTooltip(new Tooltip("Thông tin nhóm")); info.setAccessibleText("Thông tin nhóm");
        info.setOnAction(event -> openGroupInfo()); info.setManaged(false); info.setVisible(false);
        onClick(this::openHeader, headerAvatar, title);
        HBox header = new HBox(14, headerAvatar, heading, info); header.setAlignment(Pos.CENTER_LEFT); header.getStyleClass().add("chat-header");
        banner.getStyleClass().add("connection-banner"); banner.setWrapText(true); banner.setMaxWidth(Double.MAX_VALUE); banner.setManaged(false); banner.setVisible(false);
        VBox top = new VBox(header, banner);
        BorderPane conversationPane = new BorderPane(); conversationPane.setTop(top);
        timeline.getStyleClass().add("message-timeline"); timeline.setFillWidth(true);
        scroll.setFitToWidth(true); scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER); scroll.getStyleClass().add("message-scroll");
        conversationPane.setCenter(scroll);
        composer.setPromptText("Nhập tin nhắn…"); composer.getStyleClass().add("composer-input"); composer.setOnAction(event -> sendText()); HBox.setHgrow(composer, Priority.ALWAYS);
        send.getStyleClass().add("primary-button"); send.setOnAction(event -> sendText());
        emoji.getStyleClass().add("toolbar-button");
        javafx.scene.image.ImageView smile = EmojiImages.view("😊", 20); if (smile != null) emoji.setGraphic(smile); else emoji.setText("😊"); emoji.setTooltip(new Tooltip("Chọn emoji"));
        EmojiPicker picker = new EmojiPicker(composer); emoji.setOnAction(event -> picker.showAbove(emoji));
        attach.getStyleClass().add("toolbar-button"); attach.setTooltip(new Tooltip("Đính kèm")); attach.setAccessibleText("Đính kèm");
        ContextMenu attachments = new ContextMenu();
        for (String label : List.of("Ảnh", "Video", "File")) { MenuItem item = new MenuItem(label); item.setOnAction(event -> chooseAttachment(label)); attachments.getItems().add(item); }
        attach.setOnAction(event -> attachments.show(attach, javafx.geometry.Side.TOP, 0, 0));
        mic.getStyleClass().add("toolbar-button"); mic.setTooltip(new Tooltip("Ghi âm tin nhắn thoại")); mic.setAccessibleText("Ghi âm");
        mic.setOnAction(event -> toggleRecording()); recordClock.getStyleClass().add("record-clock");
        recordClock.setManaged(false); recordClock.setVisible(false);
        HBox input = new HBox(10, emoji, attach, mic, recordClock, composer, send); input.setAlignment(Pos.CENTER_LEFT); input.getStyleClass().add("composer");
        notice.getStyleClass().add("chat-notice"); notice.setMaxWidth(Double.MAX_VALUE); notice.setManaged(false); notice.setVisible(false);
        conversationPane.setBottom(new VBox(notice, input)); setCenter(conversationPane);
        state.addListener(this::refresh);
        recordTimer = new Timeline(new KeyFrame(Duration.seconds(1), event -> {
            long seconds = Math.min(60, Math.max(0, (System.nanoTime() - recordStarted) / 1_000_000_000));
            recordClock.setText(seconds / 60 + ":" + String.format(Locale.ROOT, "%02d", seconds % 60));
            if (seconds >= 60 || !recorder.isRecording()) stopRecording();
        })); recordTimer.setCycleCount(Animation.INDEFINITE);
        sceneProperty().addListener((observable, previous, scene) -> {
            if (scene != null) { createMedia(); refresh(); }
        });
        refresh();
    }

    public void onMessage(ChatMessage message) {
        if (disposed) return;
        MessageType type = message.messageType().orElse(null);
        if (type == MessageType.ERROR) {
            if ("INVALID_QUERY".equals(message.getContent())) state.apply(message); // clears stale search rows
            showError(new IllegalArgumentException(errorText(message.getContent())));
            return;
        }
        // A friend line is the server's answer to a response, so that requester's buttons may unlock again.
        if (type == MessageType.FRIEND && message.getUsername() != null) responding.remove(message.getUsername().trim().toLowerCase(Locale.ROOT));
        state.apply(message);
    }

    private void open(String id) {
        opened = id;
        if (media != null) media.dispose();
        bubbles.clear(); createMedia(); state.open(id); requestHistory(id); composer.requestFocus();
        Platform.runLater(() -> scroll.setVvalue(1));
    }

    private void createMedia() {
        if (getScene() != null) media = new MediaBubbles(client, cache, work, getScene().getWindow(), failure -> { if (!disposed) showError(failure); });
    }

    private void requestHistory(String id) {
        if (!requestedHistory.add(id)) return;
        run(() -> { try { client.requestHistory(id); } catch (Exception e) { Platform.runLater(() -> requestedHistory.remove(id)); throw e; } });
    }

    private void refresh() {
        if (disposed) return;
        refreshing = true;
        try {
            List<ChatState.Conversation> available = state.conversations();
            HistoryRequests.prune(requestedHistory, available);
            conversations.setItems(FXCollections.observableArrayList(available));
            profileName.setText(state.displayName(me));
            profileHandle.setText("@" + me + " · Đang hoạt động");
            profileAvatar.getChildren().setAll(avatars.avatar(state, me, 44));
            renderRequests();
            // A group I left or a DM with an ex-friend disappears from the list, which closes it here too.
            ChatState.Conversation selected = available.stream().filter(conversation -> conversation.id().equals(opened)).findFirst().orElse(null);
            if (selected == null) { showNothingOpen(); return; }
            conversations.getSelectionModel().select(selected);
            String peer = ConversationCell.peer(selected, meKey);
            headerPeer = peer;
            title.setText(selected.title());
            subtitle.setText(selected.group() ? selected.members().size() + " thành viên" : state.isOnline(peer) ? "Đang hoạt động" : "Không hoạt động");
            headerAvatar.getChildren().setAll(peer == null ? Avatars.circle(selected.title(), 42) : avatars.avatar(state, peer, 42));
            info.setManaged(selected.group()); info.setVisible(selected.group());
            strangerDm = peer != null && state.person(peer).map(person -> !"friends".equals(person.relation())).orElse(true);
            updateComposerAccess();
            List<Node> nodes = new ArrayList<>(); LocalDate previous = null;
            boolean atBottom = scroll.getVvalue() >= .96 || timeline.getChildren().isEmpty();
            for (ChatState.Entry entry : state.messages(opened)) {
                Long timestamp = entry.message().getTimestamp();
                LocalDate day = timestamp == null ? LocalDate.now() : Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDate();
                if (!day.equals(previous)) { nodes.add(MessageBubbles.daySeparator(day)); previous = day; }
                if (media != null) {
                    Node bubble = bubbles.computeIfAbsent(entry.message(), unused -> MessageBubbles.create(entry, selected.group(), media, state, avatars, this::openProfile));
                    MessageBubbles.refreshSender(bubble, state, avatars);
                    nodes.add(bubble);
                }
            }
            if (nodes.isEmpty()) {
                VBox empty = new VBox(12, new Label("Bắt đầu một cuộc trò chuyện"), new Label("Gửi lời chào, chia sẻ ảnh hoặc một tin nhắn thoại."));
                empty.getStyleClass().add("empty-chat"); empty.setAlignment(Pos.CENTER); nodes.add(empty);
            }
            pendingUploads.forEach((name, conversation) -> {
                if (conversation.equals(opened)) { Label uploading = new Label("Đang gửi " + name + "…"); uploading.getStyleClass().add("upload-pending"); HBox row = new HBox(uploading); row.setAlignment(Pos.CENTER_RIGHT); nodes.add(row); }
            });
            timeline.getChildren().setAll(nodes);
            if (atBottom) Platform.runLater(() -> { if (!disposed) scroll.setVvalue(1); });
        } finally { refreshing = false; }
    }

    /** Empty state: no conversation is selected, so nothing can be sent anywhere. */
    private void showNothingOpen() {
        // The bubbles are about to be replaced, so their players and preview windows would be unreachable.
        if (opened != null && media != null) { media.dispose(); bubbles.clear(); createMedia(); }
        opened = null; strangerDm = false; headerPeer = null;
        conversations.getSelectionModel().clearSelection();
        title.setText(""); subtitle.setText(""); headerAvatar.getChildren().clear(); info.setManaged(false); info.setVisible(false);
        VBox placeholder = new VBox(new Label("Chọn một cuộc trò chuyện để bắt đầu"));
        placeholder.getStyleClass().add("empty-chat"); placeholder.setAlignment(Pos.CENTER);
        timeline.getChildren().setAll(placeholder);
        updateComposerAccess();
    }

    private void sendText() {
        String text = composer.getText(); if (opened == null || text.isBlank() || disconnected || strangerDm) return;
        String conversation = opened; composer.clear();
        commands.execute(() -> {
            try { client.sendTo(conversation, text); }
            catch (Exception failure) { Platform.runLater(() -> {
                if (!disposed) { if (composer.getText().isEmpty() && conversation.equals(opened)) composer.setText(text); showError(failure); }
            }); }
        });
    }

    void chooseAttachment(String category) {
        if (opened == null || disconnected || strangerDm) return;
        // Taken before the dialog: its nested event loop may close this conversation, and null means the lobby.
        String conversation = opened;
        FileChooser chooser = new FileChooser(); chooser.setTitle("Chọn " + category.toLowerCase(Locale.ROOT));
        if (category.equals("Ảnh")) chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Ảnh", "*.png", "*.jpg", "*.jpeg", "*.gif", "*.bmp"));
        if (category.equals("Video")) chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Video (MP4, MOV)", "*.mp4", "*.m4v", "*.mov"));
        File file = openDialog.apply(chooser);
        if (file != null) upload(conversation, file.toPath(), AttachmentKinds.kindFor(file.getName()), false);
    }

    private void upload(String conversation, Path path, String kind, boolean deleteAfter) {
        String name = path.getFileName().toString(); String pendingKey = name;
        while (pendingUploads.containsKey(pendingKey)) pendingKey += " ";
        String key = pendingKey; pendingUploads.put(key, conversation); refresh();
        work.execute(() -> {
            try { client.uploadFile(conversation, path, kind); }
            catch (Exception failure) { Platform.runLater(() -> { if (!disposed) showError(failure); }); }
            finally {
                if (deleteAfter) try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                Platform.runLater(() -> { pendingUploads.remove(key); refresh(); });
            }
        });
    }

    private void toggleRecording() {
        if (recordingBusy || disconnected) return;
        if (recordingUi) { stopRecording(); return; }
        if (strangerDm || opened == null) return;
        recordConversation = opened;
        recordingBusy = true; mic.setDisable(true);
        work.execute(() -> {
            try {
                recorder.start();
                Platform.runLater(() -> {
                    recordingBusy = false;
                    if (disposed || disconnected) { mic.setDisable(true); closeRecorder(); return; }
                    recordingUi = true; recordStarted = System.nanoTime(); mic.setDisable(false); mic.getStyleClass().add("recording"); mic.setText("■");
                    recordClock.setText("0:00"); recordClock.setManaged(true); recordClock.setVisible(true); recordTimer.playFromStart();
                });
            } catch (Exception failure) {
                Platform.runLater(() -> { recordingBusy = false; mic.setDisable(disconnected || strangerDm); if (!disposed && !disconnected) showError(new IllegalStateException("Không tìm thấy micro")); });
            }
        });
    }

    private void stopRecording() {
        if (!recordingUi || recordingBusy) return;
        recordingUi = false; recordingBusy = true; recordTimer.stop();
        mic.setDisable(true); mic.getStyleClass().remove("recording"); mic.setText("●"); recordClock.setVisible(false); recordClock.setManaged(false);
        String conversation = recordConversation;
        work.execute(() -> {
            try {
                Path voice = recorder.stop();
                Platform.runLater(() -> {
                    recordingBusy = false; mic.setDisable(disconnected || strangerDm);
                    if (disposed) { Thread cleanup = new Thread(() -> { try { Files.deleteIfExists(voice); } catch (Exception ignored) { } }, "voice-cleanup"); cleanup.setDaemon(true); cleanup.start(); return; }
                    upload(conversation, voice, "audio", true);
                });
            } catch (Exception failure) { Platform.runLater(() -> { recordingBusy = false; mic.setDisable(disconnected || strangerDm); if (!disposed) showError(failure); }); }
        });
    }

    public void connectionLost() {
        disconnected = true; banner.setText("Mất kết nối tới server"); banner.setManaged(true); banner.setVisible(true);
        updateComposerAccess(); mic.setDisable(true);
        recordTimer.stop(); recordingUi = false; closeRecorder();
    }

    /** Disables sending while disconnected, with nothing open, or in a DM with someone who is not a friend (and says why). */
    private void updateComposerAccess() {
        boolean off = disconnected || strangerDm || opened == null;
        composer.setDisable(off); send.setDisable(off); attach.setDisable(off); emoji.setDisable(off);
        if (!recordingUi && !recordingBusy) mic.setDisable(off);
        notice.setManaged(strangerDm); notice.setVisible(strangerDm);
    }

    private void renderRequests() {
        List<ChatState.Person> incoming = state.incomingRequests();
        responding.retainAll(incoming.stream().map(ChatState.Person::username).toList()); // a vanished row is settled
        requests.setManaged(!incoming.isEmpty()); requests.setVisible(!incoming.isEmpty());
        requestTitle.setText("Lời mời kết bạn".toUpperCase(Locale.ROOT) + " (" + incoming.size() + ")");
        List<Node> rows = new ArrayList<>();
        for (ChatState.Person person : incoming) {
            String name = state.displayName(person.username());
            Label who = new Label(name); who.getStyleClass().add("conversation-title"); who.setMaxWidth(110); who.setTextOverrun(OverrunStyle.ELLIPSIS);
            Label handle = new Label("@" + person.username()); handle.getStyleClass().add("muted"); handle.setMaxWidth(110); handle.setTextOverrun(OverrunStyle.ELLIPSIS);
            VBox text = new VBox(2, who, handle); HBox.setHgrow(text, Priority.ALWAYS); text.setMinWidth(0);
            Button accept = new Button("Đồng ý"); accept.getStyleClass().addAll("small-button", "accept-button");
            Button decline = new Button("Từ chối"); decline.getStyleClass().addAll("small-button", "decline-button");
            boolean pending = responding.contains(person.username());
            accept.setDisable(pending); decline.setDisable(pending);
            accept.setOnAction(event -> {
                accept.setDisable(true); decline.setDisable(true); responding.add(person.username());
                run(() -> respond(person.username(), true));
            });
            decline.setOnAction(event -> {
                accept.setDisable(true); decline.setDisable(true); responding.add(person.username());
                // The server does not notify the decliner, so drop the request locally once the send went out.
                run(() -> { respond(person.username(), false); Platform.runLater(() -> { if (!disposed) state.declined(person.username()); }); });
            });
            HBox row = new HBox(8, avatars.avatar(person.username(), name, person.avatarFileId(), 36), text, accept, decline);
            row.setAlignment(Pos.CENTER_LEFT); row.getStyleClass().add("request-row"); rows.add(row);
        }
        requestRows.getChildren().setAll(rows);
    }

    /** Sends the response off the FX thread; on failure the row is unlocked again so the user can retry. */
    private void respond(String requester, boolean accept) throws Exception {
        try {
            client.respondFriendRequest(requester, accept);
        } catch (Exception failure) {
            Platform.runLater(() -> { if (!disposed) { responding.remove(requester); renderRequests(); } });
            throw failure;
        }
    }

    private void confirmUnfriend(String peer) {
        ButtonType yes = new ButtonType("Hủy kết bạn", ButtonBar.ButtonData.OK_DONE);
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, "Bạn có chắc muốn hủy kết bạn với " + state.displayName(peer) + "?",
                yes, new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE));
        confirm.initOwner(getScene().getWindow()); confirm.setTitle("Hủy kết bạn"); confirm.setHeaderText(null);
        confirm.showAndWait().filter(button -> button == yes).ifPresent(button -> run(() -> client.removeFriend(peer)));
    }

    private void confirmLogout() {
        ButtonType yes = new ButtonType("Đăng xuất", ButtonBar.ButtonData.OK_DONE);
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, "Bạn có chắc muốn đăng xuất?",
                yes, new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE));
        confirm.initOwner(getScene().getWindow()); confirm.setTitle("Đăng xuất"); confirm.setHeaderText(null);
        confirm.showAndWait().filter(button -> button == yes).ifPresent(button -> onLogout.run());
    }

    /** The profile page of one user; there is at most one window per user. */
    void openProfile(String username) {
        if (disposed || username == null) return;
        profileWindows.computeIfAbsent(username.trim().toLowerCase(Locale.ROOT), user -> new ProfileWindow(
                getScene().getWindow(), client, state, avatars, cache, meKey, user, this::run, work,
                peer -> open(ConversationIds.dm(meKey, peer)), this::confirmUnfriend, this::previewPhoto)).show();
    }

    private void previewPhoto(Image image, String title) {
        if (profileMedia == null) profileMedia = new MediaBubbles(client, cache, work, getScene().getWindow(),
                failure -> { if (!disposed) showError(failure); });
        profileMedia.preview(image, title);
    }

    private void openHeader() {
        if (headerPeer != null) openProfile(headerPeer); else openGroupInfo();
    }

    /** Makes plain nodes behave as links. */
    static void onClick(Runnable action, Node... nodes) {
        for (Node node : nodes) { node.setOnMouseClicked(event -> action.run()); node.setCursor(Cursor.HAND); }
    }

    private void openAddFriend() {
        if (addFriend == null) addFriend = new AddFriendDialog(getScene().getWindow(), client, state, avatars, this::run, this::openProfile);
        if (addFriend.isShowing()) addFriend.getDialogPane().getScene().getWindow().requestFocus(); else addFriend.show();
    }
    private void openGroupInfo() {
        if (opened == null || !ConversationIds.isGroup(opened)) return;
        GroupInfoDialog dialog = groupInfos.computeIfAbsent(opened, id -> new GroupInfoDialog(getScene().getWindow(), client, state, avatars, cache, id,
                this::run, work, failure -> { if (!disposed) showError(failure); }, this::openProfile));
        if (dialog.isShowing()) dialog.getDialogPane().getScene().getWindow().requestFocus(); else dialog.show();
    }

    void run(Work action) { if (disposed) return; commands.execute(() -> { try { action.run(); } catch (Exception failure) { Platform.runLater(() -> { if (!disposed) showError(failure); }); } }); }
    private void showError(Throwable error) {
        while (error.getCause() != null && (error instanceof java.util.concurrent.CompletionException || error instanceof java.util.concurrent.ExecutionException)) error = error.getCause();
        String text = error.getMessage() == null ? "Vui lòng thử lại" : error.getMessage();
        if (!errorPopups.tryOpen(text)) return;
        Alert alert = new Alert(Alert.AlertType.ERROR); if (getScene() != null) alert.initOwner(getScene().getWindow());
        alert.setOnHidden(event -> errorPopups.closed(text));
        alert.setTitle("Secure Chat"); alert.setHeaderText("Không thể hoàn tất thao tác"); alert.setContentText(text); alert.show();
    }
    private static String errorText(String code) {
        if (code == null) return "Thao tác không thành công";
        return switch (code) {
            case "NOT_MEMBER" -> "Bạn không thuộc hội thoại này";
            case "UNKNOWN_CONVERSATION" -> "Không tìm thấy hội thoại";
            case "INVALID_GROUP" -> "Tên nhóm hoặc thành viên không hợp lệ";
            case "FILE_TOO_LARGE" -> "File vượt quá 25 MB";
            case "FILE_INVALID" -> "Tệp không hợp lệ hoặc quá trình gửi bị gián đoạn";
            case "FILE_NOT_FOUND" -> "Không tìm thấy tệp";
            case "MESSAGE_TOO_LARGE" -> "Tin nhắn quá dài";
            case "NOT_OWNER" -> "Chỉ trưởng nhóm mới làm được việc này";
            case "NOT_FRIENDS" -> "Hai bạn chưa là bạn bè";
            case "USER_NOT_FOUND" -> "Không tìm thấy người dùng";
            case "INVALID_PROFILE" -> "Thông tin hồ sơ không hợp lệ";
            case "INVALID_QUERY" -> "Từ khóa tìm kiếm không hợp lệ";
            case "AVATAR_TOO_LARGE" -> "Ảnh đại diện vượt quá 256 KB";
            default -> code;
        };
    }
    private void closeRecorder() { Thread close = new Thread(recorder::close, "recorder-close"); close.setDaemon(true); close.start(); }
    public void dispose() {
        disposed = true; groupInfos.values().forEach(Dialog::hide); profileWindows.values().forEach(ProfileWindow::close); if (addFriend != null) addFriend.hide();
        commands.shutdownNow(); recordTimer.stop(); if (media != null) media.dispose(); if (profileMedia != null) profileMedia.dispose(); closeRecorder();
    }
    @FunctionalInterface interface Work { void run() throws Exception; }
}
