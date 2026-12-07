package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import java.util.function.Consumer;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Window;

/** Search by exact ID (username) or by name and send friend requests; stays open while results arrive. */
public final class AddFriendDialog extends Dialog<Void> {
    private final ChatClient client;
    private final ChatState state;
    private final AvatarImages avatars;
    private final Consumer<MainView.Work> runner;
    private final Consumer<String> openProfile;
    private final TextField query = new TextField();
    private final VBox results = new VBox(8);
    /** Registered on the state and the avatar cache only while the dialog is shown. */
    private final Runnable listener = this::render;
    /** Results are hidden until the first search of each opening, so stale ones from earlier are not shown. */
    private boolean searched;

    public AddFriendDialog(Window owner, ChatClient client, ChatState state, AvatarImages avatars, Consumer<MainView.Work> runner,
                           Consumer<String> openProfile) {
        this.client = client; this.state = state; this.avatars = avatars; this.runner = runner; this.openProfile = openProfile;
        // Not modal, so the profile window opened from a result row can be used.
        initOwner(owner); initModality(Modality.NONE); setTitle("Thêm bạn"); setHeaderText("Thêm bạn");
        getDialogPane().getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        query.setPromptText("Tìm theo ID hoặc tên"); query.setOnAction(event -> search()); HBox.setHgrow(query, Priority.ALWAYS);
        Button find = new Button("Tìm"); find.getStyleClass().add("primary-button"); find.setOnAction(event -> search());
        HBox searchRow = new HBox(8, query, find); searchRow.setAlignment(Pos.CENTER_LEFT);
        ScrollPane scroll = new ScrollPane(results); scroll.setFitToWidth(true); scroll.setPrefViewportHeight(280);
        VBox content = new VBox(12, searchRow, scroll); content.setPadding(new Insets(8)); content.setPrefWidth(400);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().add(new ButtonType("Đóng", ButtonBar.ButtonData.CANCEL_CLOSE));
        setOnShowing(event -> { searched = false; query.clear(); results.getChildren().clear(); listen(); });
        setOnHidden(event -> unlisten());
    }

    private void listen() {
        unlisten(); // showing fires again for a dialog that is already open
        state.addListener(listener);
        // Result rows are built with letter avatars first; redraw them once a photo has downloaded.
        avatars.addLoadListener(listener);
    }

    private void unlisten() {
        state.removeListener(listener);
        avatars.removeLoadListener(listener);
    }

    /** Text of the result-row button for the relation between the viewer and that user. */
    static String actionLabel(String relation) {
        if (relation == null) return "Kết bạn";
        return switch (relation) {
            case "outgoing" -> "Đã gửi lời mời";
            case "friends" -> "Bạn bè";
            case "incoming" -> "Đồng ý";
            default -> "Kết bạn";
        };
    }

    private void search() {
        String text = query.getText().strip();
        if (text.isEmpty()) return;
        searched = true;
        // Rows of the previous query must not sit under the new query text while the reply is pending.
        state.clearSearchResults();
        runner.accept(() -> client.searchUsers(text));
    }

    private void render() {
        if (!isShowing() || !searched) return;
        results.getChildren().clear();
        for (ChatState.Person hit : state.searchResults()) results.getChildren().add(row(hit));
    }

    private Node row(ChatState.Person hit) {
        // The search snapshot can be stale, so prefer the relation the state knows now.
        ChatState.Person known = state.person(hit.username()).orElse(hit);
        String relation = known.relation();
        String name = known.displayName() == null || known.displayName().isBlank() ? hit.username() : known.displayName();
        Label title = new Label(name); title.getStyleClass().add("conversation-title");
        Label handle = new Label("@" + hit.username()); handle.getStyleClass().add("muted");
        VBox text = new VBox(3, title, handle); HBox.setHgrow(text, Priority.ALWAYS);
        Button action = new Button(actionLabel(relation)); action.getStyleClass().add("small-button");
        action.setDisable("outgoing".equals(relation) || "friends".equals(relation));
        action.setOnAction(event -> {
            action.setDisable(true);
            if ("incoming".equals(relation)) runner.accept(() -> client.respondFriendRequest(hit.username(), true));
            else runner.accept(() -> client.sendFriendRequest(hit.username()));
        });
        Node photo = avatars.avatar(hit.username(), name, known.avatarFileId(), 40);
        MainView.onClick(() -> openProfile.accept(hit.username()), photo, text);
        HBox row = new HBox(10, photo, text, action);
        row.setAlignment(Pos.CENTER_LEFT); row.getStyleClass().add("friend-row");
        return row;
    }
}
