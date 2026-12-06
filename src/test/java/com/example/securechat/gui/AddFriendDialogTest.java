package com.example.securechat.gui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AddFriendDialogTest {
    @Test void actionLabelFollowsRelation() {
        assertEquals("Kết bạn", AddFriendDialog.actionLabel("none"));
        assertEquals("Đã gửi lời mời", AddFriendDialog.actionLabel("outgoing"));
        assertEquals("Bạn bè", AddFriendDialog.actionLabel("friends"));
        assertEquals("Đồng ý", AddFriendDialog.actionLabel("incoming"));
    }

    @Test void unknownRelationFallsBackToAddFriend() {
        assertEquals("Kết bạn", AddFriendDialog.actionLabel(null));
        assertEquals("Kết bạn", AddFriendDialog.actionLabel("weird"));
    }
}
