package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.client.ClientConfig;
import com.example.securechat.common.AccountRules;
import com.example.securechat.common.Protocol;
import com.example.securechat.common.TlsContexts;
import com.example.securechat.model.ChatMessage;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import javax.net.ssl.SSLException;
import java.security.GeneralSecurityException;

public final class LoginView extends HBox {
    private final TextField host = new TextField();
    private final TextField port = new TextField();
    private final TextField cert = new TextField();
    private final TextField username = new TextField();
    private final PasswordField password = new PasswordField();
    private final PasswordField confirm = new PasswordField();
    private final Label error = new Label();
    private final Button login = new Button("Đăng nhập");
    private final Hyperlink modeLink = new Hyperlink();
    private final Label welcome = new Label();
    private final VBox confirmField = field("Nhập lại mật khẩu", confirm);
    private boolean registerMode;
    private volatile ChatClient pending;
    private volatile boolean disposed;

    public LoginView(Executor work, ClientConfig config, BiConsumer<ChatClient, String> onLogin) {
        host.setText(config.host());
        port.setText(String.valueOf(config.port()));
        cert.setText(config.cert().toString());
        getStyleClass().add("login-root");
        VBox brand = new VBox(24);
        brand.getStyleClass().add("login-brand");
        brand.setAlignment(Pos.CENTER_LEFT); brand.setPadding(new Insets(54));
        brand.setPrefWidth(420);
        Label icon = new Label("S"); icon.getStyleClass().add("brand-icon");
        Label title = new Label("Gần nhau hơn,\nqua từng tin nhắn."); title.getStyleClass().add("brand-title");
        Label caption = new Label("Kết nối bạn bè. Chia sẻ khoảnh khắc.\nTrò chuyện an toàn trên kết nối TLS.");
        caption.getStyleClass().add("brand-caption"); caption.setWrapText(true);
        Region spacer = new Region(); VBox.setVgrow(spacer, Priority.ALWAYS);
        Label secure = new Label("●  TCP / TLS 1.2 & 1.3"); secure.getStyleClass().add("brand-caption");
        brand.getChildren().addAll(icon, title, caption, spacer, secure);
        VBox form = new VBox(12); form.setAlignment(Pos.CENTER_LEFT); form.setPadding(new Insets(38, 48, 38, 48));
        form.setMaxWidth(620); HBox.setHgrow(form, Priority.ALWAYS);
        Label heading = new Label("Secure Chat"); heading.getStyleClass().add("login-title");
        welcome.getStyleClass().add("muted");
        HBox address = new HBox(12, field("Máy chủ", host), field("Cổng", port));
        HBox.setHgrow(address.getChildren().get(0), Priority.ALWAYS); port.setPrefColumnCount(5);
        Button choose = new Button("Chọn…"); choose.getStyleClass().add("secondary-button");
        choose.setOnAction(event -> {
            FileChooser chooser = new FileChooser(); chooser.setTitle("Chọn chứng chỉ server");
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Chứng chỉ X.509", "*.crt", "*.pem", "*.cer"));
            java.io.File selected = chooser.showOpenDialog(getScene().getWindow());
            if (selected != null) cert.setText(selected.getAbsolutePath());
        });
        HBox certRow = new HBox(8, cert, choose); HBox.setHgrow(cert, Priority.ALWAYS);
        VBox certField = new VBox(6, new Label("Chứng chỉ server"), certRow);
        Label lockedServer = new Label("Máy chủ: " + config.host() + ":" + config.port() + " — chạy lại connect.bat để đổi");
        lockedServer.getStyleClass().add("muted"); lockedServer.setWrapText(true);
        if (config.locked()) {
            address.setVisible(false); address.setManaged(false);
            certField.setVisible(false); certField.setManaged(false);
        } else {
            lockedServer.setVisible(false); lockedServer.setManaged(false);
        }
        username.setPromptText("Nhập tên đăng nhập"); password.setPromptText("Nhập mật khẩu");
        confirm.setPromptText("Nhập lại mật khẩu");
        error.getStyleClass().add("error-text"); error.setWrapText(true); error.setMinHeight(32);
        if (config.warning() != null) error.setText(config.warning());
        login.setMaxWidth(Double.MAX_VALUE); login.getStyleClass().add("primary-button");
        login.setDefaultButton(true);
        modeLink.setOnAction(event -> { setRegisterMode(!registerMode); error.setText(""); });
        setRegisterMode(false);
        login.setOnAction(event -> {
            final int selectedPort;
            try { selectedPort = Integer.parseInt(port.getText().trim()); if (selectedPort < 1 || selectedPort > 65535) throw new NumberFormatException(); }
            catch (NumberFormatException e) { error.setText("Cổng phải nằm trong khoảng 1–65535"); return; }
            String selectedHost = host.getText().trim();
            String selectedName = username.getText().trim().toLowerCase(Locale.ROOT);
            if (selectedHost.isBlank() || selectedName.isBlank() || password.getText().isEmpty()) {
                error.setText("Vui lòng nhập máy chủ, tên đăng nhập và mật khẩu"); return;
            }
            boolean registering = registerMode;
            if (registering) {
                String problem = registerProblem(selectedName);
                if (problem != null) { error.setText(problem); return; }
            }
            String certPath = cert.getText().trim();
            char[] secret = password.getText().toCharArray(); password.clear(); confirm.clear();
            login.setDisable(true); modeLink.setDisable(true); login.setText("Đang kết nối…"); error.setText("");
            work.execute(() -> {
                ChatClient connected = null;
                try {
                    connected = new ChatClient(TlsContexts.client(Path.of(certPath))); pending = connected;
                    if (disposed) return;
                    connected.connect(selectedHost, selectedPort, Protocol.CONNECT_TIMEOUT_MS);
                    ChatMessage response = registering
                            ? connected.register(selectedName, secret)
                            : connected.login(selectedName, secret);
                    if (!Boolean.TRUE.equals(response.getSuccess())) throw new LoginFailure(response.getContent());
                    ChatClient ready = connected; connected = null;
                    if (disposed) { ready.close(); return; }
                    Platform.runLater(() -> {
                        if (disposed) { Thread cleanup = new Thread(ready::close, "login-close"); cleanup.setDaemon(true); cleanup.start(); return; }
                        pending = null; onLogin.accept(ready, selectedName);
                    });
                } catch (Exception failure) {
                    String message = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                    if (failure instanceof SSLException || failure instanceof GeneralSecurityException) {
                        message = "Chứng chỉ server không hợp lệ: " + message;
                    }
                    String shown = message;
                    Platform.runLater(() -> {
                        if (!disposed) { error.setText(shown); login.setDisable(false); modeLink.setDisable(false); login.setText(buttonText()); }
                    });
                } finally {
                    Arrays.fill(secret, '\0');
                    if (connected != null) connected.close();
                }
            });
        });
        form.getChildren().addAll(heading, welcome, new Separator(), address, certField, lockedServer,
                field("Tên đăng nhập", username), field("Mật khẩu", password), confirmField, error, login, modeLink);
        getChildren().addAll(brand, form);
    }

    private void setRegisterMode(boolean register) {
        registerMode = register;
        welcome.setText(register ? "Tạo tài khoản mới" : "Đăng nhập để bắt đầu cuộc trò chuyện");
        modeLink.setText(register ? "Đã có tài khoản? Đăng nhập" : "Chưa có tài khoản? Đăng ký");
        login.setText(buttonText());
        confirmField.setVisible(register); confirmField.setManaged(register);
        if (!register) confirm.clear();
    }

    private String buttonText() { return registerMode ? "Đăng ký" : "Đăng nhập"; }

    /** Client-side registration checks so obviously bad input never reaches the server; null when valid. */
    private String registerProblem(String normalizedName) {
        if (!AccountRules.validUsername(normalizedName)) return AccountRules.INVALID_USERNAME_MESSAGE;
        char[] first = password.getText().toCharArray();
        char[] second = confirm.getText().toCharArray();
        try {
            if (!AccountRules.validPassword(first)) return AccountRules.WEAK_PASSWORD_MESSAGE;
            if (!Arrays.equals(first, second)) return "Mật khẩu nhập lại không khớp";
            return null;
        } finally {
            Arrays.fill(first, '\0'); Arrays.fill(second, '\0');
        }
    }

    private static VBox field(String label, Control control) { return new VBox(6, new Label(label), control); }
    public void dispose() {
        disposed = true;
        ChatClient connecting = pending;
        if (connecting != null) { Thread thread = new Thread(connecting::close, "login-close"); thread.setDaemon(true); thread.start(); }
    }
    private static final class LoginFailure extends Exception { LoginFailure(String message) { super(message); } }
}
