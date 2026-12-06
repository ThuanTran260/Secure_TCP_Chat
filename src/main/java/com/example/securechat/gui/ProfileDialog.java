package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Window;

/** Edit the viewer's own display name and avatar. A null result field means "keep the current value". */
public final class ProfileDialog extends Dialog<ProfileDialog.Result> {
    public record Result(String displayName, byte[] avatarPng) {}
    private static final long MAX_SOURCE_BYTES = 15L * 1024 * 1024;
    private static final int MAX_NAME = 30;
    private byte[] pickedPng;

    public ProfileDialog(Window owner, ChatState state, AvatarImages avatars, String me) {
        initOwner(owner); setTitle("Hồ sơ của tôi"); setHeaderText("Hồ sơ của tôi");
        getDialogPane().getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        String current = state.displayName(me);
        String currentFileId = state.person(me).map(ChatState.Person::avatarFileId).orElse(null);
        StackPane preview = new StackPane(avatars.avatar(me, current, currentFileId, 96)); preview.setAlignment(Pos.CENTER);
        Button change = new Button("Đổi ảnh đại diện"); change.getStyleClass().add("secondary-button"); change.setMaxWidth(Double.MAX_VALUE);
        Label problem = new Label(); problem.getStyleClass().add("error-text"); problem.setWrapText(true);
        problem.setManaged(false); problem.setVisible(false);
        TextField name = new TextField(current); name.setPromptText("Tên hiển thị");
        Label handle = new Label("@" + me); handle.getStyleClass().add("muted");
        VBox content = new VBox(12, preview, change, problem, new Label("Tên hiển thị"), name, handle);
        content.setAlignment(Pos.CENTER_LEFT); content.setPadding(new Insets(8)); content.setPrefWidth(340);
        getDialogPane().setContent(content);
        ButtonType save = new ButtonType("Lưu", ButtonBar.ButtonData.OK_DONE);
        getDialogPane().getButtonTypes().addAll(save, new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE));
        javafx.scene.Node confirm = getDialogPane().lookupButton(save);
        confirm.setDisable(true);
        Runnable validate = () -> {
            boolean changed = !name.getText().strip().equals(current) || pickedPng != null;
            confirm.setDisable(!validName(name.getText()) || !changed);
        };
        name.textProperty().addListener((observable, previous, value) -> validate.run());
        change.setOnAction(event -> {
            FileChooser chooser = new FileChooser(); chooser.setTitle("Đổi ảnh đại diện");
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Ảnh", "*.png", "*.jpg", "*.jpeg", "*.gif", "*.bmp"));
            File file = chooser.showOpenDialog(getDialogPane().getScene().getWindow());
            if (file == null) return;
            try {
                if (file.length() > MAX_SOURCE_BYTES) throw new IOException("Ảnh quá lớn (tối đa 15 MB)");
                byte[] png = AvatarImages.toAvatarPng(Files.readAllBytes(file.toPath()));
                pickedPng = png;
                preview.getChildren().setAll(Avatars.of(me, name.getText(), new Image(new ByteArrayInputStream(png)), 96));
                problem.setManaged(false); problem.setVisible(false);
                validate.run();
            } catch (IOException | RuntimeException failure) {
                problem.setText(failure.getMessage() == null ? "Không thể đọc ảnh" : failure.getMessage());
                problem.setManaged(true); problem.setVisible(true);
            }
        });
        setResultConverter(button -> {
            if (button != save) return null;
            String value = name.getText().strip();
            return new Result(value.equals(current) ? null : value, pickedPng);
        });
    }

    /** Display name rule shared with the server: 1-30 characters after trim, no control characters. */
    static boolean validName(String text) {
        String value = text == null ? "" : text.strip();
        return !value.isEmpty() && value.codePointCount(0, value.length()) <= MAX_NAME
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    /** Uploads the new avatar (if any) and then publishes the profile change; call off the FX thread. */
    static void apply(ChatClient client, Result result) throws IOException {
        String fileId = null;
        if (result.avatarPng() != null) {
            Path temp = Files.createTempFile("securechat-avatar-", ".png");
            try {
                Files.write(temp, result.avatarPng());
                fileId = client.uploadAvatar(temp);
            } finally { Files.deleteIfExists(temp); }
        }
        if (result.displayName() != null || fileId != null) client.updateProfile(result.displayName(), fileId);
    }
}
