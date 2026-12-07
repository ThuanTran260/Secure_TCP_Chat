package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.model.ConversationIds;
import java.io.File;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * One user's profile page: cover, avatar, relation buttons, personal information, shared groups and the photo
 * timeline; on my own page also editing the profile and posting or deleting photos. It follows
 * {@link ChatState} only while shown. Client calls run through {@code runner}, except posting a photo, which
 * runs on {@code work} like a chat attachment; none of them happens on the FX thread.
 */
public final class ProfileWindow {
    private static final int WIDTH = 480;
    private static final int HEIGHT = 640;
    private static final int COVER_HEIGHT = WIDTH / 3;
    private static final int AVATAR = 96;
    private static final int TILE = 136;
    private static final int MAX_CAPTION = 200;

    private final ChatClient client;
    private final ChatState state;
    private final AvatarImages avatars;
    private final MediaCache cache;
    private final String me;
    private final String username;
    private final Consumer<MainView.Work> runner;
    private final Executor work;
    private final Consumer<String> openDm;
    private final Consumer<String> confirmUnfriend;
    private final BiConsumer<Image, String> preview;

    private final Stage stage = new Stage();
    private final StackPane cover = new StackPane();
    private final StackPane avatar = new StackPane();
    private final Label name = new Label();
    private final Label handle = new Label();
    private final HBox actions = new HBox(10);
    private final VBox information = new VBox(10);
    private final VBox sharedGroups = new VBox();
    private final VBox photos = new VBox(10);
    /** Kept for the life of the window, so a new album list or a reopening shows as many photos as before. */
    private final TilePages pages = new TilePages();
    /** The posts of {@code shownPhotos} by file id, so "Xem thêm" does not decode the shown photos again. */
    private final Map<String, Node> tiles = new HashMap<>();
    /** A failed photo has left {@code tiles}, so the next render builds it again. */
    private boolean retryPhotos;
    /** Registered on the state and the avatar cache only while the window is shown. */
    private final Runnable listener = this::render;
    /** Shows the photo chooser (null result = cancelled); tests replace it, the native dialog cannot be driven. */
    Function<FileChooser, File> openDialog = chooser -> chooser.showOpenDialog(stage);

    // What is on screen, so that a state change which does not concern this page leaves it untouched.
    private ProfileModel shownModel;
    private String shownAvatar;
    private String shownCover;
    private List<ChatState.SharedFile> shownPhotos;
    /** The relation a stale profile was last requested for; null while the cached profile is up to date. */
    private String requestedFor;
    private boolean albumRequested;

    public ProfileWindow(Window owner, ChatClient client, ChatState state, AvatarImages avatars, MediaCache cache,
                         String me, String username, Consumer<MainView.Work> runner, Executor work, Consumer<String> openDm,
                         Consumer<String> confirmUnfriend, BiConsumer<Image, String> preview) {
        this.client = client; this.state = state; this.avatars = avatars; this.cache = cache;
        this.me = me; this.username = username; this.runner = runner; this.work = work;
        this.openDm = openDm; this.confirmUnfriend = confirmUnfriend; this.preview = preview;

        cover.getStyleClass().add("profile-cover");
        cover.setMinSize(0, COVER_HEIGHT); cover.setPrefSize(WIDTH, COVER_HEIGHT); cover.setMaxHeight(COVER_HEIGHT);
        avatar.getStyleClass().add("profile-avatar-ring"); avatar.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        name.getStyleClass().add("chat-title"); name.setWrapText(true); handle.getStyleClass().add("muted");
        actions.setAlignment(Pos.CENTER); actions.setPadding(new Insets(8, 0, 4, 0));
        VBox identity = new VBox(4, avatar, name, handle, actions); identity.setAlignment(Pos.CENTER);
        identity.setPadding(new Insets(0, 20, 8, 20));
        VBox.setMargin(identity, new Insets(-AVATAR / 2.0, 0, 0, 0)); // the avatar overlaps the cover
        for (VBox section : List.of(information, sharedGroups, photos)) section.getStyleClass().add("profile-section");
        VBox page = new VBox(cover, identity, information, sharedGroups, photos);

        ScrollPane scroll = new ScrollPane(page); scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER); scroll.getStyleClass().add("profile-window");
        Scene scene = new Scene(scroll, WIDTH, HEIGHT);
        scene.getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        stage.initOwner(owner); stage.setTitle("Thông tin tài khoản"); stage.setScene(scene);
        stage.setOnHidden(event -> { state.removeListener(listener); avatars.removeLoadListener(listener); });
    }

    /** Opens the window; one that is already open is brought to the front and fetched again. */
    public void show() {
        if (stage.isShowing()) {
            stage.setIconified(false); stage.toFront(); stage.requestFocus();
            requestProfile();
            albumRequested = false;
            render(); // asks for the album again when its photos are mine to see
            return;
        }
        shownModel = null; shownAvatar = null; shownCover = null; shownPhotos = null; albumRequested = false;
        cover.getChildren().clear(); photos.getChildren().clear();
        requestedFor = state.profileStale(username) ? relation() : null;
        requestProfile();
        state.addListener(listener);
        // The avatar is a letter circle until the photo has downloaded.
        avatars.addLoadListener(listener);
        render();
        stage.show();
    }

    public void close() { stage.close(); }

    private String relation() { return state.person(username).map(ChatState.Person::relation).orElse(null); }

    private void requestProfile() { runner.accept(() -> client.requestProfile(username)); }

    private void render() {
        // The state stays stale until the answer arrives, so ask only once for each relation it changes to.
        if (!state.profileStale(username)) requestedFor = null;
        else if (!Objects.equals(relation(), requestedFor)) { requestedFor = relation(); requestProfile(); }
        ProfileModel model = ProfileModel.of(state, me, username);
        if (!model.showDetails()) albumRequested = false;
        else if (!albumRequested) {
            albumRequested = true;
            runner.accept(() -> client.requestFileList(ConversationIds.album(username)));
        }
        ChatState.ProfileInfo info = state.profileInfo(username).orElse(null);
        renderCover(info == null ? null : info.coverFileId());
        renderAvatar(model.displayName(), info != null ? info.avatarFileId()
                : state.person(username).map(ChatState.Person::avatarFileId).orElse(null));
        if (!model.equals(shownModel)) { shownModel = model; renderModel(model); }
        List<ChatState.SharedFile> files = model.showDetails() ? state.sharedFiles(ConversationIds.album(username)) : null;
        if (!Objects.equals(files, shownPhotos)) { shownPhotos = files; tiles.clear(); renderPhotos(files); }
        else if (retryPhotos) renderPhotos(shownPhotos);
    }

    private void renderAvatar(String displayName, String fileId) {
        String signature = displayName + "|" + fileId + "|" + (avatars.image(fileId) != null);
        if (signature.equals(shownAvatar)) return;
        shownAvatar = signature;
        avatar.getChildren().setAll(avatars.avatar(username, displayName, fileId, AVATAR));
    }

    /** A user without a cover keeps the plain colour block of the style sheet. */
    private void renderCover(String fileId) {
        if (Objects.equals(fileId, shownCover)) return;
        shownCover = fileId;
        cover.getChildren().clear();
        if (fileId == null) return;
        load(fileId, "cover.png", uri -> {
            if (!fileId.equals(shownCover)) return;
            ImageView view = new ImageView(new Image(uri, true));
            view.fitWidthProperty().bind(cover.widthProperty()); view.setFitHeight(COVER_HEIGHT); view.setPreserveRatio(true);
            cover.getChildren().setAll(view);
        }, () -> { });
    }

    /** Downloads through the cache and answers on the FX thread. */
    private void load(String fileId, String fileName, Consumer<String> loaded, Runnable failed) {
        try {
            cache.get(client, fileId, fileName).whenComplete((path, failure) -> Platform.runLater(() -> {
                if (failure != null || path == null) failed.run(); else loaded.accept(path.toUri().toString());
            }));
        } catch (RuntimeException invalidId) { failed.run(); }
    }

    private void renderModel(ProfileModel model) {
        name.setText(model.displayName()); handle.setText(model.handle());
        actions.getChildren().setAll(buttons(model));
        if (model.showDetails()) {
            information.getChildren().setAll(heading("Thông tin cá nhân"), row("Giới tính", model.genderText()),
                    row("Ngày sinh", model.birthDateText()), row("Giới thiệu", model.bioText()));
        } else {
            Label locked = new Label("Kết bạn để xem thông tin và hình ảnh"); locked.getStyleClass().add("muted"); locked.setWrapText(true);
            information.getChildren().setAll(locked);
        }
        boolean groups = model.sharedGroupsText() != null;
        sharedGroups.setManaged(groups); sharedGroups.setVisible(groups);
        if (groups) sharedGroups.getChildren().setAll(heading(model.sharedGroupsText())); else sharedGroups.getChildren().clear();
        photos.setManaged(model.showDetails()); photos.setVisible(model.showDetails());
    }

    private List<Node> buttons(ProfileModel model) {
        if (model.self()) {
            Button edit = new Button("Chỉnh sửa"); edit.getStyleClass().add("secondary-button");
            edit.setOnAction(event -> editProfile());
            Button post = new Button("Đăng ảnh"); post.getStyleClass().add("primary-button");
            post.setOnAction(event -> postPhoto());
            return List.of(edit, post);
        }
        Button relation = new Button(model.relationButton()); relation.getStyleClass().add("secondary-button");
        relation.setDisable(!model.relationEnabled());
        relation.setOnAction(event -> {
            switch (model.relationButton()) {
                case "Hủy kết bạn" -> confirmUnfriend.accept(username);
                case "Đồng ý" -> { relation.setDisable(true); runner.accept(() -> client.respondFriendRequest(username, true)); }
                default -> { relation.setDisable(true); runner.accept(() -> client.sendFriendRequest(username)); }
            }
        });
        if (!model.showMessageButton()) return List.of(relation);
        Button message = new Button("Nhắn tin"); message.getStyleClass().add("primary-button");
        message.setOnAction(event -> { openDm.accept(username); close(); });
        return List.of(message, relation);
    }

    /** A logout while a dialog is open closes this window, and then nothing must be sent. */
    private void runIfShowing(MainView.Work work) {
        if (stage.isShowing()) runner.accept(work);
    }

    private void editProfile() {
        new ProfileEditDialog(stage, state, avatars, me, work).showAndWait().ifPresent(result -> runIfShowing(() -> {
            ProfileEditDialog.apply(client, result);
            // The profile broadcast carries no birth date, gender or bio.
            client.requestProfile(me);
        }));
    }

    private void postPhoto() {
        FileChooser chooser = new FileChooser(); chooser.setTitle("Đăng ảnh");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Ảnh", "*.png", "*.jpg", "*.jpeg", "*.gif"));
        File file = openDialog.apply(chooser);
        if (file == null || !stage.isShowing()) return;
        askCaption(file).ifPresent(caption -> {
            if (stage.isShowing()) upload(file, caption.isEmpty() ? null : caption);
        });
    }

    /** Off the command thread: a large photo must not hold back the text sends queued there. */
    private void upload(File file, String caption) {
        work.execute(() -> {
            try {
                client.uploadAlbumPhoto(file.toPath(), caption);
                client.requestFileList(ConversationIds.album(me));
            } catch (Exception failure) {
                // The runner owns the error popup.
                Platform.runLater(() -> runner.accept(() -> { throw failure; }));
            }
        });
    }

    /** Shows the picked photo and asks for its caption; empty when cancelled. */
    private Optional<String> askCaption(File file) {
        Dialog<String> dialog = new Dialog<>();
        dialog.initOwner(stage); dialog.setTitle("Đăng ảnh");
        dialog.getDialogPane().getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        ImageView picture = new ImageView(new Image(file.toURI().toString(), 320, 320, true, true));
        TextField caption = new TextField(); caption.setPromptText("Chú thích");
        caption.setTextFormatter(new TextFormatter<String>(
                change -> ProfileEditDialog.validText(change.getControlNewText(), MAX_CAPTION) ? change : null));
        VBox content = new VBox(8, picture, new Label("Chú thích"), caption);
        content.setPadding(new Insets(8)); content.setPrefWidth(340);
        dialog.getDialogPane().setContent(content);
        ButtonType post = new ButtonType("Đăng ảnh", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(post, new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE));
        dialog.setResultConverter(button -> button == post ? caption.getText().strip() : null);
        return dialog.showAndWait();
    }

    private void confirmDelete(String fileId) {
        ButtonType yes = new ButtonType("Xóa ảnh", ButtonBar.ButtonData.OK_DONE);
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, "Bạn có chắc muốn xóa ảnh này?",
                yes, new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE));
        confirm.initOwner(stage); confirm.setTitle("Xóa ảnh"); confirm.setHeaderText(null);
        confirm.showAndWait().filter(button -> button == yes)
                .ifPresent(button -> runIfShowing(() -> client.deletePhoto(fileId)));
    }

    private static Label heading(String text) {
        Label label = new Label(text); label.getStyleClass().add("profile-heading");
        return label;
    }

    private static Node row(String key, String value) {
        Label title = new Label(key); title.getStyleClass().add("muted"); title.setMinWidth(90);
        Label text = new Label(value); text.setWrapText(true); text.setMinWidth(0); HBox.setHgrow(text, Priority.ALWAYS);
        HBox row = new HBox(12, title, text); row.setAlignment(Pos.TOP_LEFT);
        return row;
    }

    /** Null means the photos are not mine to see. */
    private void renderPhotos(List<ChatState.SharedFile> files) {
        retryPhotos = false;
        photos.getChildren().clear();
        if (files == null) return;
        photos.getChildren().add(heading("Hình ảnh"));
        if (files.isEmpty()) {
            Label empty = new Label("Chưa có ảnh nào"); empty.getStyleClass().add("muted");
            photos.getChildren().add(empty);
        }
        int left = pages.shown(files.size());
        for (PhotoDays.Day day : PhotoDays.group(files, LocalDate.now(), ZoneId.systemDefault())) {
            if (left == 0) break;
            List<ChatState.SharedFile> visible = day.files().subList(0, Math.min(left, day.files().size()));
            left -= visible.size();
            Label date = new Label(day.label()); date.getStyleClass().add("muted");
            FlowPane grid = new FlowPane(8, 8);
            for (ChatState.SharedFile file : visible) grid.getChildren().add(tiles.computeIfAbsent(file.fileId(), id -> photo(file, files)));
            photos.getChildren().addAll(date, grid);
        }
        if (pages.hasMore(files.size())) {
            Button more = new Button("Xem thêm"); more.getStyleClass().add("small-button");
            more.setOnAction(event -> { pages.more(); renderPhotos(files); });
            photos.getChildren().add(more);
        }
    }

    private Node photo(ChatState.SharedFile file, List<ChatState.SharedFile> source) {
        Label placeholder = new Label("…"); placeholder.getStyleClass().add("media-tile-label");
        StackPane tile = new StackPane(placeholder); tile.getStyleClass().add("media-tile");
        tile.setMinSize(TILE, TILE); tile.setPrefSize(TILE, TILE); tile.setMaxSize(TILE, TILE);
        VBox post = new VBox(4, tile);
        Runnable failed = () -> {
            placeholder.setText("⚠"); tile.getChildren().setAll(placeholder); tile.setCursor(Cursor.DEFAULT); tile.setOnMouseClicked(null);
            if (tiles.remove(file.fileId(), post)) retryPhotos = true;
        };
        load(file.fileId(), file.fileName(), uri -> {
            if (source != shownPhotos) return; // The timeline was rebuilt meanwhile.
            Image image = new Image(uri, TILE, TILE, true, true, true);
            image.errorProperty().addListener((observable, previous, error) -> failed.run()); // decoding is in the background
            ImageView view = new ImageView(image);
            view.setFitWidth(TILE); view.setFitHeight(TILE); view.setPreserveRatio(true);
            tile.getChildren().setAll(view); tile.setCursor(Cursor.HAND);
            tile.setOnMouseClicked(event -> preview.accept(new Image(uri, 0, 0, true, true, true), file.fileName()));
        }, failed);
        if (file.caption() != null && !file.caption().isBlank()) {
            Label caption = new Label(file.caption()); caption.setWrapText(true); caption.setMaxWidth(TILE);
            post.getChildren().add(caption);
        }
        if (username.equals(me)) {
            Button delete = new Button("Xóa ảnh"); delete.getStyleClass().add("small-button");
            delete.setOnAction(event -> confirmDelete(file.fileId()));
            post.getChildren().add(delete);
        }
        return post;
    }
}
