package com.example.securechat.gui;

import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import java.time.*;
import java.time.format.DateTimeFormatter;

public final class ConversationCell extends ListCell<ChatState.Conversation> {
    private final ChatState state;
    private final AvatarImages avatars;
    private final String me;
    public ConversationCell(ChatState state, AvatarImages avatars, String me) {
        this.state = state; this.avatars = avatars; this.me = me.trim().toLowerCase(java.util.Locale.ROOT);
    }
    /** Username of the other member of a direct conversation; null for groups. */
    static String peer(ChatState.Conversation conversation, String me) {
        return conversation.group() ? null : conversation.members().stream().filter(member -> !member.equals(me)).findFirst().orElse(null);
    }
    @Override protected void updateItem(ChatState.Conversation conversation, boolean empty) {
        super.updateItem(conversation, empty); setText(null);
        if (empty || conversation == null) { setGraphic(null); return; }
        String peer = peer(conversation, me);
        StackPane avatar = peer == null ? Avatars.circle(conversation.title(), 46) : avatars.avatar(state, peer, 46);
        if (peer != null) {
            Circle dot = new Circle(5, Color.web(state.isOnline(peer) ? "#2DC26B" : "#AEB7C2"));
            dot.setStroke(Color.WHITE); dot.setStrokeWidth(2);
            avatar.getChildren().add(dot); StackPane.setAlignment(dot, Pos.BOTTOM_RIGHT);
        }
        Label title = new Label(conversation.title()); title.getStyleClass().add("conversation-title");
        title.setMaxWidth(175); title.setTextOverrun(OverrunStyle.ELLIPSIS);
        String preview = state.last(conversation.id()).map(entry -> {
            String content = entry.message().getContent();
            String prefix = entry.mine() ? "Bạn: " : conversation.group() ? state.displayName(entry.message().getFrom()) + ": " : "";
            return prefix + (content == null ? "Tệp đính kèm" : content.replace('\n', ' '));
        }).orElse(conversation.group() ? "Bắt đầu trò chuyện cùng mọi người" : "Gửi lời chào đầu tiên");
        Label snippet = new Label(preview); snippet.getStyleClass().add("conversation-preview");
        snippet.setMaxWidth(175); snippet.setTextOverrun(OverrunStyle.ELLIPSIS);
        VBox labels = new VBox(6, title, snippet); HBox.setHgrow(labels, Priority.ALWAYS);
        String time = state.last(conversation.id()).map(entry -> entry.message().getTimestamp())
                .map(timestamp -> DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))).orElse("");
        Label clock = new Label(time); clock.getStyleClass().add("conversation-clock");
        VBox details = new VBox(8, clock); details.setAlignment(Pos.TOP_RIGHT);
        int unread = state.unread(conversation.id());
        if (unread > 0) { Label badge = new Label(unread > 99 ? "99+" : String.valueOf(unread)); badge.getStyleClass().add("unread-badge"); details.getChildren().add(badge); }
        HBox row = new HBox(12, avatar, labels, details); row.setAlignment(Pos.CENTER_LEFT);
        setGraphic(row);
    }
}
