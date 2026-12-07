package com.example.securechat.gui;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GroupInfoDialogTest {
    private static ChatState.SharedFile file(String id, String kind) {
        return new ChatState.SharedFile(id, id + ".bin", "application/octet-stream", 1, kind, "an", 1L, null);
    }

    @Test void mediaKeepsImagesAndVideosInOrder() {
        List<ChatState.SharedFile> all = List.of(file("a", "image"), file("b", "file"), file("c", "video"), file("d", "audio"));
        assertEquals(List.of("a", "c"), GroupInfoDialog.media(all).stream().map(ChatState.SharedFile::fileId).toList());
    }

    @Test void documentsKeepFilesAndAudioInOrder() {
        List<ChatState.SharedFile> all = List.of(file("a", "image"), file("b", "file"), file("c", "video"), file("d", "audio"));
        assertEquals(List.of("b", "d"), GroupInfoDialog.documents(all).stream().map(ChatState.SharedFile::fileId).toList());
    }

    @Test void unknownKindsBelongToNeitherTab() {
        List<ChatState.SharedFile> all = List.of(file("a", "weird"), file("b", null));
        assertTrue(GroupInfoDialog.media(all).isEmpty());
        assertTrue(GroupInfoDialog.documents(all).isEmpty());
    }

    @Test void emptyListGivesEmptyTabs() {
        assertTrue(GroupInfoDialog.media(List.of()).isEmpty());
        assertTrue(GroupInfoDialog.documents(List.of()).isEmpty());
    }

    @Test void formatSizeUsesBinaryUnits() {
        assertEquals("0 B", GroupInfoDialog.formatSize(0));
        assertEquals("512 B", GroupInfoDialog.formatSize(512));
        assertEquals("1023 B", GroupInfoDialog.formatSize(1023));
        assertEquals("1.0 KB", GroupInfoDialog.formatSize(1024));
        assertEquals("1.5 KB", GroupInfoDialog.formatSize(1536));
        assertEquals("2.0 MB", GroupInfoDialog.formatSize(2L * 1024 * 1024));
        assertEquals("25.0 MB", GroupInfoDialog.formatSize(25L * 1024 * 1024));
    }

    @Test void formatSizeIgnoresNegativeValues() {
        assertEquals("0 B", GroupInfoDialog.formatSize(-5));
    }
}
