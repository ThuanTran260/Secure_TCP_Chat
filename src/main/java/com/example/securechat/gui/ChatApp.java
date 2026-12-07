package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.client.ClientConfig;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class ChatApp extends Application {
    private final ExecutorService work = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "chat-ui-worker"); thread.setDaemon(true); return thread;
    });
    private final SessionGuard sessions = new SessionGuard();
    private ChatClient client;
    private MainView mainView;
    private LoginView loginView;
    private boolean stopped;

    @Override public void start(Stage stage) {
        VideoPlayer.preload();
        stage.setTitle("Secure Chat");
        showLogin(stage, ClientConfig.fromArgs(getParameters().getRaw()));
        stage.show();
    }

    private void showLogin(Stage stage, ClientConfig config) {
        loginView = new LoginView(work, config, (connected, username) -> showChat(stage, config, connected, username));
        show(stage, loginView, 1060, 720);
        stage.setMinWidth(780); stage.setMinHeight(640);
    }

    private void showChat(Stage stage, ClientConfig config, ChatClient connected, String username) {
        if (stopped) { closeInBackground(connected); return; }
        client = connected;
        MainView view = new MainView(connected, username, work, () -> logout(stage, config));
        mainView = view;
        show(stage, view, 1160, 780);
        stage.setMinWidth(840); stage.setMinHeight(600);
        Consumer<Runnable> whileCurrent = sessions.begin();
        connected.startReceiving(
                message -> Platform.runLater(() -> whileCurrent.accept(() -> view.onMessage(message))),
                reason -> Platform.runLater(() -> whileCurrent.accept(view::connectionLost)));
    }

    private void logout(Stage stage, ClientConfig config) {
        sessions.end();
        mainView.dispose(); mainView = null;
        closeInBackground(client); client = null;
        showLogin(stage, config);
    }

    private void show(Stage stage, javafx.scene.Parent root, double width, double height) {
        Scene scene = new Scene(root, width, height);
        scene.getStylesheets().add(ChatApp.class.getResource("zalo.css").toExternalForm());
        stage.setScene(scene);
    }

    @Override public void stop() {
        stopped = true;
        sessions.end();
        if (loginView != null) loginView.dispose();
        if (mainView != null) mainView.dispose();
        if (client != null) {
            closeInBackground(client);
        }
        work.shutdownNow();
    }

    private static void closeInBackground(ChatClient client) {
        Thread cleanup = new Thread(client::close, "chat-ui-close");
        cleanup.setDaemon(true); cleanup.start();
    }

    public static void main(String[] args) { launch(args); }
}
