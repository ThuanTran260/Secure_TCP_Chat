package com.example.securechat.gui;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.MessageType;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.*;
import javafx.scene.text.TextFlow;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

public final class MessageBubbles {
    private MessageBubbles() {}
    public static Node create(ChatState.Entry entry, boolean group, MediaBubbles media, ChatState state, AvatarImages avatars,
                              Consumer<String> openProfile) {
        ChatMessage message = entry.message();
        if (message.messageType().orElse(null) == MessageType.GROUP_NOTICE) return notice(message.getContent());
        VBox bubble = new VBox(7); bubble.getStyleClass().addAll("message-bubble", entry.mine() ? "message-mine" : "message-other");
        bubble.setMaxWidth(470);
        Label from = null;
        if (!entry.mine() && group) { from = new Label(state.displayName(message.getFrom())); from.getStyleClass().add("sender-name"); bubble.getChildren().add(from); }
        if (message.getKind() == null || "text".equals(message.getKind())) {
            TextFlow text = EmojiImages.flow(message.getContent(), 20, "message-text", "message-text-run"); text.setMaxWidth(430);
            bubble.getChildren().add(text);
        } else bubble.getChildren().add(media.create(message));
        if (message.getTimestamp() != null) {
            Label time = new Label(DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(message.getTimestamp()).atZone(ZoneId.systemDefault())));
            time.getStyleClass().add("message-time"); bubble.getChildren().add(time);
        }
        HBox row = new HBox(8); row.getStyleClass().add("message-row");
        row.setAlignment(entry.mine() ? Pos.TOP_RIGHT : Pos.TOP_LEFT);
        if (!entry.mine() && group) {
            // A holder of its own keeps the click handler when refreshSender swaps the avatar.
            StackPane sender = new StackPane(avatars.avatar(state, message.getFrom(), 32));
            sender.getStyleClass().add("bubble-sender"); sender.setMaxHeight(Region.USE_PREF_SIZE);
            MainView.onClick(() -> openProfile.accept(message.getFrom()), sender);
            row.getChildren().add(sender);
            row.getProperties().put(SENDER, message.getFrom()); row.getProperties().put(SENDER_LABEL, from);
            row.getProperties().put(SENDER_SIGNATURE, signature(state, avatars, message.getFrom()));
        }
        row.getChildren().add(bubble);
        return row;
    }

    private static final String SENDER = "securechat.sender";
    private static final String SENDER_LABEL = "securechat.senderLabel";
    private static final String SENDER_SIGNATURE = "securechat.senderSignature";

    private static String signature(ChatState state, AvatarImages avatars, String user) {
        String fileId = state.person(user).map(ChatState.Person::avatarFileId).orElse(null);
        return state.displayName(user) + "|" + fileId + "|" + (avatars.image(fileId) != null);
    }

    /** Re-reads the sender's display name and avatar on a cached bubble; no-op when nothing changed. */
    public static void refreshSender(Node row, ChatState state, AvatarImages avatars) {
        if (!(row instanceof HBox box) || !(row.getProperties().get(SENDER) instanceof String user)) return;
        String signature = signature(state, avatars, user);
        if (signature.equals(row.getProperties().get(SENDER_SIGNATURE))) return;
        row.getProperties().put(SENDER_SIGNATURE, signature);
        ((Label) row.getProperties().get(SENDER_LABEL)).setText(state.displayName(user));
        ((StackPane) box.getChildren().get(0)).getChildren().setAll(avatars.avatar(state, user, 32));
    }
    /** A group event such as "an đã rời nhóm": one centred muted line, no avatar or bubble. */
    static Node notice(String text) {
        Label label = new Label(text == null ? "" : text); label.getStyleClass().add("group-notice"); label.setWrapText(true); label.setMaxWidth(430);
        HBox row = new HBox(label); row.setAlignment(Pos.CENTER); row.getStyleClass().add("group-notice-row"); return row;
    }
    public static Node daySeparator(LocalDate day) {
        LocalDate today = LocalDate.now();
        String text = day.equals(today) ? "Hôm nay" : day.equals(today.minusDays(1)) ? "Hôm qua" : day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        Label label = new Label(text); label.getStyleClass().add("day-label");
        HBox row = new HBox(label); row.setAlignment(Pos.CENTER); row.getStyleClass().add("day-separator"); return row;
    }
}
