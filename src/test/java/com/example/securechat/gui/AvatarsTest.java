package com.example.securechat.gui;

import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AvatarsTest {
    @BeforeAll static void startToolkit() {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
    }
    @Test void withoutPhotoUsesLetterOfDisplayName() {
        StackPane avatar = Avatars.of("binh", "Zed", null, 40);
        Label letter = (Label) avatar.getChildren().get(1);
        assertEquals("Z", letter.getText());
    }
    @Test void withoutPhotoOrDisplayNameFallsBackToUsername() {
        StackPane avatar = Avatars.of("binh", null, null, 40);
        assertEquals("B", ((Label) avatar.getChildren().get(1)).getText());
    }
    @Test void withPhotoShowsImage() {
        StackPane avatar = Avatars.of("binh", "Bình", new WritableImage(4, 4), 40);
        assertEquals(1, avatar.getChildren().size());
        assertInstanceOf(ImageView.class, avatar.getChildren().get(0));
        assertEquals(40, avatar.getMaxWidth());
    }
}
