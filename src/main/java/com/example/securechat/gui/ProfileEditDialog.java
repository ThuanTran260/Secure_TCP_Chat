package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import javafx.util.StringConverter;

/** Edit the viewer's own name, personal details, avatar and cover. The result holds only what was changed. */
public final class ProfileEditDialog extends Dialog<ProfileEditDialog.Result> {
    /** A null field keeps the current value; "" clears a detail. */
    public record Result(String displayName, String birthDate, String gender, String bio,
                         byte[] avatarPng, byte[] coverPng) {}
    /**
     * The text fields in the form the server takes them: ISO birth date and gender code, "" when blank.
     * {@code birthDate} is null while the typed date is not acceptable.
     */
    record Form(String displayName, String birthDate, String gender, String bio) {}

    private static final long MAX_SOURCE_BYTES = 15L * 1024 * 1024;
    private static final int MAX_NAME = 30;
    private static final int MAX_BIO = 100;
    private static final LocalDate EARLIEST_BIRTH_DATE = LocalDate.of(1900, 1, 1);
    private static final DateTimeFormatter TYPED_DATE =
            DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT);

    private byte[] avatarPng;
    private byte[] coverPng;
    private final Executor work;
    private final Consumer<Path> avatarPick;
    private final Consumer<Path> coverPick;
    private final Button changeAvatar = new Button("Đổi ảnh đại diện");
    private final Button changeCover = new Button("Đổi ảnh bìa");
    private final Label problem = errorLabel();
    private final Runnable validate;
    /** A picked file is being read; nothing can be saved or picked until it is done. */
    private boolean converting;

    public ProfileEditDialog(Window owner, ChatState state, AvatarImages avatars, String me, Executor work) {
        this.work = work;
        initOwner(owner); setTitle("Chỉnh sửa"); setHeaderText("Thông tin cá nhân");
        getDialogPane().getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        ChatState.ProfileInfo info = state.profileInfo(me).orElse(null);
        String current = info == null || info.displayName() == null || info.displayName().isBlank()
                ? state.displayName(me) : info.displayName();
        String avatarFileId = info != null ? info.avatarFileId()
                : state.person(me).map(ChatState.Person::avatarFileId).orElse(null);

        StackPane avatarPreview = new StackPane(avatars.avatar(me, current, avatarFileId, 96));
        avatarPreview.setAlignment(Pos.CENTER);
        ImageView coverPreview = new ImageView();
        coverPreview.setFitWidth(240); coverPreview.setFitHeight(80); coverPreview.setPreserveRatio(true);
        show(coverPreview, false);
        changeAvatar.getStyleClass().add("secondary-button"); changeCover.getStyleClass().add("secondary-button");
        HBox pickers = new HBox(10, changeAvatar, changeCover); pickers.setAlignment(Pos.CENTER);

        TextField name = new TextField(current); name.setPromptText("Tên hiển thị");
        DatePicker birthDate = birthDatePicker(info == null ? null : info.birthDate());
        Button clearBirthDate = new Button("✕"); clearBirthDate.getStyleClass().add("small-button");
        clearBirthDate.setOnAction(event -> { birthDate.setValue(null); birthDate.getEditor().clear(); });
        HBox birthRow = new HBox(8, birthDate, clearBirthDate); birthRow.setAlignment(Pos.CENTER_LEFT);
        Label birthProblem = errorLabel(); birthProblem.setText("Ngày sinh không hợp lệ");
        ComboBox<String> gender = new ComboBox<>();
        gender.getItems().addAll("", "Nam", "Nữ", "Khác");
        gender.setValue(genderLabel(info == null ? null : info.gender()));
        TextField bio = new TextField(); bio.setPromptText("Giới thiệu");
        bio.setTextFormatter(new TextFormatter<String>(
                change -> validText(change.getControlNewText(), MAX_BIO) ? change : null));
        bio.setText(info == null || info.bio() == null ? "" : info.bio());
        Label handle = new Label("@" + me); handle.getStyleClass().add("muted");

        VBox content = new VBox(8, avatarPreview, coverPreview, pickers, problem, new Label("Tên hiển thị"), name, handle,
                new Label("Ngày sinh"), birthRow, birthProblem, new Label("Giới tính"), gender, new Label("Giới thiệu"), bio);
        content.setPadding(new Insets(8)); content.setPrefWidth(340);
        getDialogPane().setContent(content);
        ButtonType save = new ButtonType("Lưu", ButtonBar.ButtonData.OK_DONE);
        getDialogPane().getButtonTypes().addAll(save, new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE));

        Supplier<Form> form = () -> new Form(name.getText().strip(),
                birthDateCode(birthDate.getEditor().getText(), LocalDate.now()),
                genderCode(gender.getValue()), bio.getText().strip());
        Form before = form.get();
        javafx.scene.Node confirm = getDialogPane().lookupButton(save);
        validate = () -> {
            Form after = form.get();
            show(birthProblem, after.birthDate() == null);
            boolean changed = !after.equals(before) || avatarPng != null || coverPng != null;
            confirm.setDisable(converting || !validName(after.displayName()) || after.birthDate() == null || !changed);
        };
        name.textProperty().addListener((observable, previous, value) -> validate.run());
        birthDate.getEditor().textProperty().addListener((observable, previous, value) -> validate.run());
        gender.valueProperty().addListener((observable, previous, value) -> validate.run());
        bio.textProperty().addListener((observable, previous, value) -> validate.run());
        validate.run();

        avatarPick = file -> convert(() -> {
            if (Files.size(file) > MAX_SOURCE_BYTES) throw new IOException("Ảnh quá lớn (tối đa 15 MB)");
            return AvatarImages.toAvatarPng(Files.readAllBytes(file));
        }, png -> {
            avatarPng = png;
            avatarPreview.getChildren().setAll(Avatars.of(me, name.getText(), image(png), 96));
        });
        coverPick = file -> convert(() -> coverFrom(file), png -> {
            coverPng = png;
            coverPreview.setImage(image(png));
            show(coverPreview, true);
            getDialogPane().getScene().getWindow().sizeToScene();
        });
        changeAvatar.setOnAction(event -> {
            File file = chooseImage("Đổi ảnh đại diện");
            if (file != null) pickAvatar(file.toPath());
        });
        changeCover.setOnAction(event -> {
            File file = chooseImage("Đổi ảnh bìa");
            if (file != null) pickCover(file.toPath());
        });
        setResultConverter(button -> button == save ? changes(before, form.get(), avatarPng, coverPng) : null);
    }

    /** What the pickers do with the chosen file. */
    void pickAvatar(Path file) { avatarPick.accept(file); }

    void pickCover(Path file) { coverPick.accept(file); }

    /** Runs {@code conversion} on {@code work} and hands its PNG to {@code apply} on the FX thread. */
    private void convert(Callable<byte[]> conversion, Consumer<byte[]> apply) {
        converting(true);
        work.execute(() -> {
            byte[] png = null;
            String error = "Không thể đọc ảnh";
            try {
                png = conversion.call();
            } catch (Exception failure) {
                if (failure.getMessage() != null) error = failure.getMessage();
            } finally {
                // Also after an Error such as running out of memory, so the pickers do not stay disabled.
                byte[] result = png;
                String message = error;
                Platform.runLater(() -> converted(result, message, apply));
            }
        });
    }

    private void converted(byte[] png, String error, Consumer<byte[]> apply) {
        if (!isShowing()) return;
        converting(false);
        if (png == null) problem.setText(error); else apply.accept(png);
        show(problem, png == null);
        validate.run(); // again, now that a new picture counts as a change
    }

    private void converting(boolean busy) {
        converting = busy;
        changeAvatar.setDisable(busy); changeCover.setDisable(busy);
        validate.run();
    }

    private File chooseImage(String title) {
        FileChooser chooser = new FileChooser(); chooser.setTitle(title);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Ảnh", "*.png", "*.jpg", "*.jpeg", "*.gif", "*.bmp"));
        return chooser.showOpenDialog(getDialogPane().getScene().getWindow());
    }

    private static DatePicker birthDatePicker(String iso) {
        LocalDate stored = null;
        try {
            if (iso != null) stored = LocalDate.parse(iso);
        } catch (DateTimeParseException malformed) {
            // Malformed remote state is shown as no date.
        }
        DatePicker picker = new DatePicker(stored);
        picker.setPromptText("dd/MM/yyyy");
        picker.setConverter(new StringConverter<LocalDate>() {
            @Override public String toString(LocalDate date) { return date == null ? "" : PhotoDays.DATE.format(date); }
            @Override public LocalDate fromString(String text) {
                String code = birthDateCode(text, LocalDate.now());
                // Throwing makes the picker keep its previous date.
                if (code == null) throw new IllegalArgumentException(text);
                return code.isEmpty() ? null : LocalDate.parse(code);
            }
        });
        picker.setDayCellFactory(view -> new DateCell() {
            @Override public void updateItem(LocalDate date, boolean empty) {
                super.updateItem(date, empty);
                setDisable(empty || date.isBefore(EARLIEST_BIRTH_DATE) || date.isAfter(LocalDate.now()));
            }
        });
        // The editor is filled by the skin only once shown, and its text is what the form reads.
        picker.getEditor().setText(picker.getConverter().toString(stored));
        return picker;
    }

    private static Label errorLabel() {
        Label label = new Label(); label.getStyleClass().add("error-text"); label.setWrapText(true);
        show(label, false);
        return label;
    }

    private static void show(javafx.scene.Node node, boolean visible) {
        node.setManaged(visible); node.setVisible(visible);
    }

    private static Image image(byte[] png) { return new Image(new ByteArrayInputStream(png)); }

    static String genderCode(String label) {
        if (label == null) return "";
        return switch (label) {
            case "Nam" -> "male";
            case "Nữ" -> "female";
            case "Khác" -> "other";
            default -> "";
        };
    }

    static String genderLabel(String code) {
        if (code == null) return "";
        return switch (code) {
            case "male" -> "Nam";
            case "female" -> "Nữ";
            case "other" -> "Khác";
            default -> "";
        };
    }

    /** The ISO form of a typed {@code dd/MM/yyyy} date, "" when blank, null when the server would refuse it. */
    static String birthDateCode(String text, LocalDate today) {
        String value = text == null ? "" : text.strip();
        if (value.isEmpty()) return "";
        try {
            LocalDate date = LocalDate.parse(value, TYPED_DATE);
            return date.isBefore(EARLIEST_BIRTH_DATE) || date.isAfter(today) ? null : date.toString();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Text rule shared with the server: at most {@code max} characters after trim, no control characters. */
    static boolean validText(String text, int max) {
        String value = text == null ? "" : text.strip();
        return value.codePointCount(0, value.length()) <= max && value.codePoints().noneMatch(Character::isISOControl);
    }

    /** Display name rule shared with the server: a valid text of 1-30 characters. */
    static boolean validName(String text) {
        return text != null && !text.isBlank() && validText(text, MAX_NAME);
    }

    static Result changes(Form before, Form after, byte[] avatarPng, byte[] coverPng) {
        return new Result(changed(before.displayName(), after.displayName()), changed(before.birthDate(), after.birthDate()),
                changed(before.gender(), after.gender()), changed(before.bio(), after.bio()), avatarPng, coverPng);
    }

    private static String changed(String before, String after) { return Objects.equals(before, after) ? null : after; }

    /** The cover PNG for a picked file; every failure carries the same message for the user. */
    static byte[] coverFrom(Path file) {
        try {
            if (Files.size(file) > MAX_SOURCE_BYTES) throw new IllegalArgumentException(AvatarImages.COVER_ERROR);
            return AvatarImages.toCoverPng(Files.readAllBytes(file));
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException(AvatarImages.COVER_ERROR, failure);
        }
    }

    /** Uploads the new pictures (if any) and then publishes the changes in one update; call off the FX thread. */
    static void apply(ChatClient client, Result result) throws IOException {
        String avatarFileId = upload(result.avatarPng(), client::uploadAvatar);
        String coverFileId = upload(result.coverPng(), client::uploadCover);
        if (Stream.of(result.displayName(), result.birthDate(), result.gender(), result.bio(), avatarFileId, coverFileId)
                .allMatch(Objects::isNull)) return;
        client.updateProfile(result.displayName(), avatarFileId, result.birthDate(), result.gender(), result.bio(),
                coverFileId);
    }

    @FunctionalInterface private interface Upload { String send(Path png) throws IOException; }

    private static String upload(byte[] png, Upload upload) throws IOException {
        if (png == null) return null;
        Path temp = Files.createTempFile("securechat-profile-", ".png");
        try {
            Files.write(temp, png);
            return upload.send(temp);
        } finally { Files.deleteIfExists(temp); }
    }
}
