package com.example.securechat.gui;

import com.example.securechat.model.ChatMessage;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProfileModelTest {
    private static ChatState stateWith(String relation) {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, relation));
        return state;
    }

    private static ProfileModel binh(ChatState state) {
        return ProfileModel.of(state, "an", "binh");
    }

    @Test void friendModel() {
        ChatState state = stateWith("friends");
        state.apply(ChatMessage.groupInfo("group:00000000-0000-0000-0000-000000000001", "A", List.of("an", "binh"), "an"));
        state.apply(ChatMessage.groupInfo("group:00000000-0000-0000-0000-000000000002", "B", List.of("an", "binh"), "an"));
        ProfileModel model = binh(state);
        assertFalse(model.self());
        assertEquals("Bình", model.displayName());
        assertEquals("@binh", model.handle());
        assertTrue(model.showDetails());
        assertEquals("Hủy kết bạn", model.relationButton());
        assertTrue(model.relationEnabled());
        assertTrue(model.showMessageButton());
        assertEquals("Nhóm chung (2)", model.sharedGroupsText());
    }

    @Test void strangerModelHidesDetails() {
        ChatState state = new ChatState("an");
        // Details cached while we were friends must not show once the live relation is none.
        state.apply(ChatMessage.profileInfo("binh", "Bình", null, null, "friends", "2004-05-17", "male", "Chào"));
        state.apply(ChatMessage.friend("binh", "Bình", null, "none"));
        ProfileModel model = binh(state);
        assertFalse(model.showDetails());
        assertEquals("Kết bạn", model.relationButton());
        assertTrue(model.relationEnabled());
        assertFalse(model.showMessageButton());
        assertEquals("Nhóm chung (0)", model.sharedGroupsText());
    }

    @Test void outgoingDisabled() {
        ProfileModel model = binh(stateWith("outgoing"));
        assertEquals("Đã gửi lời mời", model.relationButton());
        assertFalse(model.relationEnabled());
        assertFalse(model.showDetails());
        assertFalse(model.showMessageButton());
    }

    @Test void incomingAccept() {
        ProfileModel model = binh(stateWith("incoming"));
        assertEquals("Đồng ý", model.relationButton());
        assertTrue(model.relationEnabled());
        assertFalse(model.showDetails());
        assertFalse(model.showMessageButton());
    }

    @Test void selfModel() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.profile("an", "An Nguyễn", null));
        ProfileModel model = ProfileModel.of(state, "an", "an");
        assertTrue(model.self());
        assertEquals("An Nguyễn", model.displayName());
        assertTrue(model.showDetails());
        assertNull(model.relationButton());
        assertFalse(model.showMessageButton());
        assertNull(model.sharedGroupsText());
    }

    @Test void unsetFieldsShowChuaCapNhat() {
        ProfileModel model = binh(stateWith("friends"));
        assertEquals("Chưa cập nhật", model.genderText());
        assertEquals("Chưa cập nhật", model.birthDateText());
        assertEquals("Chưa cập nhật", model.bioText());
    }

    @Test void genderAndDateText() {
        ChatState state = stateWith("friends");
        state.apply(ChatMessage.profileInfo("binh", "Bình", null, null, "friends", "2004-05-17", "female", "Chào"));
        ProfileModel model = binh(state);
        assertEquals("Nữ", model.genderText());
        assertEquals("17/05/2004", model.birthDateText());
        assertEquals("Chào", model.bioText());
        state.apply(ChatMessage.profileInfo("binh", "Bình", null, null, "friends", null, "male", null));
        assertEquals("Nam", binh(state).genderText());
        state.apply(ChatMessage.profileInfo("binh", "Bình", null, null, "friends", null, "other", null));
        assertEquals("Khác", binh(state).genderText());
    }

    @Test void renameAfterProfileInfoShowsTheNewName() {
        ChatState state = stateWith("friends");
        state.apply(ChatMessage.profileInfo("binh", "Bình", null, null, "friends", null, null, null));
        state.apply(ChatMessage.profile("binh", "Bình Mới", null, null));
        assertEquals("Bình Mới", binh(state).displayName());
    }

    @Test void cachedInfoNamesAndRelatesAnUnknownPerson() {
        ChatState state = new ChatState("an");
        ProfileModel unknown = binh(state);
        assertEquals("binh", unknown.displayName());
        assertEquals("Kết bạn", unknown.relationButton());
        state.apply(ChatMessage.profileInfo("binh", "Bình", null, null, "incoming", null, null, null));
        ProfileModel cached = binh(state);
        assertEquals("Bình", cached.displayName());
        assertEquals("Đồng ý", cached.relationButton());
    }
}
