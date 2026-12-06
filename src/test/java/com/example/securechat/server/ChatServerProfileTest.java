package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.RawTlsClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatServerProfileTest extends ServerFeatureTestSupport {
    private static final int AVATAR_LIMIT = 256 * 1024;

    @Test void updateDisplayNameNotifiesOnlineFriends() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.profileUpdate("  Nguyễn An  ", null));
        ChatMessage own = await(an, m -> "profile".equals(m.getType()) && "an".equals(m.getUsername())
                && "Nguyễn An".equals(m.getDisplayName()));
        assertNull(own.getAvatarFileId());
        ChatMessage seen = await(binh, m -> "profile".equals(m.getType()) && "an".equals(m.getUsername()));
        assertEquals("Nguyễn An", seen.getDisplayName());
        // A non-friend learns nothing until they search again.
        assertNoMessage(chi, m -> "profile".equals(m.getType()) && "an".equals(m.getUsername()));
    }

    @Test void invalidDisplayNameRejected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        for (String bad : new String[] {"   ", "x".repeat(31), "tab\tname"}) {
            an.send(ChatMessage.profileUpdate(bad, null));
            error(an, "INVALID_PROFILE");
        }
        assertNoMessage(binh, m -> "profile".equals(m.getType()) && "an".equals(m.getUsername()));
        assertEquals("an", server.profiles().get("an").displayName());
        an.send(ChatMessage.message("vẫn dùng được"));
        message(an, "vẫn dùng được");
    }

    @Test void avatarUploadThenProfileUpdate() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        byte[] png = bytes(5000);
        String fileId = uploadAvatar(an, "an", png);
        // The uploader is told the file is ready, but it is never a chat message in history.
        await(an, m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));
        an.send(ChatMessage.profileUpdate(null, fileId));
        ChatMessage own = await(an, m -> "profile".equals(m.getType()) && fileId.equals(m.getAvatarFileId()));
        assertEquals("an", own.getUsername());
        assertEquals("an", own.getDisplayName());
        ChatMessage seen = await(binh, m -> "profile".equals(m.getType()) && "an".equals(m.getUsername()));
        assertEquals(fileId, seen.getAvatarFileId());
        assertNoMessage(binh, m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));
        // The history store refuses avatar ids outright, and nothing was written under its directory.
        assertThrows(IllegalArgumentException.class, () -> server.history().recent("avatar:an", 10));
        try (var paths = Files.list(dataDir.resolve("history"))) {
            assertEquals(0, paths.filter(p -> p.getFileName().toString().contains("avatar")).count());
        }
        assertEquals(fileId, server.profiles().get("an").avatarFileId());
    }

    @Test void avatarReadableByNonFriend() throws Exception {
        RawTlsClient an = loginReady("an"), chi = loginReady("chi");
        byte[] png = bytes(5000);
        String fileId = uploadAvatar(an, "an", png);
        await(an, m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));
        chi.send(ChatMessage.fileGet(fileId));
        assertArrayEquals(png, download(chi, fileId));
    }

    @Test void cannotUploadToSomeoneElsesAvatar() throws Exception {
        RawTlsClient an = loginReady("an"), chi = loginReady("chi");
        String id = UUID.randomUUID().toString();
        chi.send(ChatMessage.fileStart(id, "avatar:an", "a.png", "image/png", 100, "avatar"));
        assertEquals(id, error(chi, "NOT_MEMBER").getFileId());
        assertFalse(server.files().meta(id).isPresent());
        an.send(ChatMessage.message("không bị ảnh hưởng"));
        message(an, "không bị ảnh hưởng");
    }

    @Test void avatarKindAndConversationMustMatch() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "avatar:an", "a.png", "image/png", 100, "image"));
        error(an, "FILE_INVALID");
        an.send(ChatMessage.fileStart(UUID.randomUUID().toString(), "lobby", "a.png", "image/png", 100, "avatar"));
        error(an, "FILE_INVALID");
    }

    @Test void avatarOver256KbRejected() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "avatar:an", "big.png", "image/png", AVATAR_LIMIT + 1L, "avatar"));
        assertEquals(id, error(an, "AVATAR_TOO_LARGE").getFileId());
        // Exactly the limit is accepted.
        String ok = uploadAvatar(an, "an", bytes(AVATAR_LIMIT));
        await(an, m -> "message".equals(m.getType()) && ok.equals(m.getFileId()));
    }

    @Test void profileUpdateWithForeignFileRejected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String binhAvatar = uploadAvatar(binh, "binh", bytes(3000));
        await(binh, m -> "message".equals(m.getType()) && binhAvatar.equals(m.getFileId()));
        an.send(ChatMessage.profileUpdate(null, binhAvatar));
        error(an, "INVALID_PROFILE");
        an.send(ChatMessage.profileUpdate(null, UUID.randomUUID().toString()));
        error(an, "INVALID_PROFILE");
        // A completed file the sender owns but that is not an avatar is rejected too.
        String lobbyFile = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(lobbyFile, "lobby", "x.bin", "application/octet-stream", 10, "file"));
        an.send(ChatMessage.fileChunk(lobbyFile, 0, Base64.getEncoder().encodeToString(bytes(10))));
        an.send(ChatMessage.fileEnd(lobbyFile));
        await(an, m -> "message".equals(m.getType()) && lobbyFile.equals(m.getFileId()));
        an.send(ChatMessage.profileUpdate(null, lobbyFile));
        error(an, "INVALID_PROFILE");
        assertNull(server.profiles().get("an").avatarFileId());
    }

    private String uploadAvatar(RawTlsClient client, String owner, byte[] data) throws Exception {
        String id = UUID.randomUUID().toString();
        client.send(ChatMessage.fileStart(id, "avatar:" + owner, "avatar.png", "image/png", data.length, "avatar"));
        for (int offset = 0, index = 0; offset < data.length; offset += 2048, index++) {
            byte[] chunk = Arrays.copyOfRange(data, offset, Math.min(data.length, offset + 2048));
            client.send(ChatMessage.fileChunk(id, index, Base64.getEncoder().encodeToString(chunk)));
        }
        client.send(ChatMessage.fileEnd(id));
        return id;
    }

    private byte[] download(RawTlsClient client, String id) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            ChatMessage m = await(client, next -> id.equals(next.getFileId())
                    && ("file_chunk".equals(next.getType()) || "file_end".equals(next.getType())));
            if ("file_end".equals(m.getType())) return out.toByteArray();
            out.writeBytes(Base64.getDecoder().decode(m.getData()));
        }
    }

    private byte[] bytes(int length) {
        byte[] data = new byte[length];
        new Random(84).nextBytes(data);
        return data;
    }
}
