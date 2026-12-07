package com.example.securechat.gui;

import java.nio.file.Path;
import javafx.application.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.example.securechat.gui.VideoPlayerTest.*;
import static org.junit.jupiter.api.Assertions.*;

class AddFriendDialogTest {
    @Test void actionLabelFollowsRelation() {
        assertEquals("Kết bạn", AddFriendDialog.actionLabel("none"));
        assertEquals("Đã gửi lời mời", AddFriendDialog.actionLabel("outgoing"));
        assertEquals("Bạn bè", AddFriendDialog.actionLabel("friends"));
        assertEquals("Đồng ý", AddFriendDialog.actionLabel("incoming"));
    }

    @Test void listensOnlyWhileShown(@TempDir Path dir) {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        runFx(() -> {
            Platform.setImplicitExit(false);
            ChatState state = new ChatState("an");
            AvatarImages avatars = new AvatarImages(null, new MediaCache(dir), () -> { });
            AddFriendDialog dialog = new AddFriendDialog(null, null, state, avatars, action -> { }, user -> { });
            assertListeners(state, avatars, 0);
            for (int opening = 0; opening < 2; opening++) {
                dialog.show();
                dialog.show(); // fires the showing event again, which must not register twice
                assertListeners(state, avatars, 1);
                dialog.hide();
                assertListeners(state, avatars, 0);
            }
        });
    }

    /** The avatar cache always keeps the listener it was built with. */
    private static void assertListeners(ChatState state, AvatarImages avatars, int windows) {
        assertEquals(windows, state.listenerCount(), "state listeners");
        assertEquals(windows + 1, avatars.loadListenerCount(), "avatar load listeners");
    }

    @Test void unknownRelationFallsBackToAddFriend() {
        assertEquals("Kết bạn", AddFriendDialog.actionLabel(null));
        assertEquals("Kết bạn", AddFriendDialog.actionLabel("weird"));
    }
}
