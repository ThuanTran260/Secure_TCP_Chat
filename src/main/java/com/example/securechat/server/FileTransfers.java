package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.model.JsonCodec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Handles attachment control messages without blocking a session reader on downloads. */
public final class FileTransfers {
    private static final Set<String> KINDS = Set.of("file", "image", "video", "audio");
    static final String AVATAR_KIND = "avatar";
    static final long MAX_AVATAR_BYTES = 256 * 1024;
    static final int MAX_AVATAR_PIXELS = 128;
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final int IHDR_TYPE = 0x49484452; // "IHDR"
    private static final int PNG_HEADER_BYTES = 24; // signature, chunk length, chunk type, width, height
    private static final Duration BULK_WAIT = Duration.ofSeconds(30);
    private final ChatServer server;
    private final Map<Integer, FileStore.Upload> uploads = new ConcurrentHashMap<>();
    private final Set<String> downloads = ConcurrentHashMap.newKeySet();
    private final ExecutorService senders;
    private boolean stopped;

    FileTransfers(ChatServer server) {
        this.server = server;
        AtomicInteger counter = new AtomicInteger();
        senders = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32), runnable -> {
            Thread thread = new Thread(runnable, "file-sender-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Never take the friends or groups monitor (access checks, sends) while holding this object's monitor:
     * a thread holding one of those may drop a slow client, which ends in {@link #sessionClosed}.
     */
    public void onStart(ClientSession session, ChatMessage message) {
        String to = message.getTo() == null ? ConversationIds.LOBBY : message.getTo();
        if (uploads.containsKey(session.id())) { error(session, "FILE_INVALID", message, to); return; }
        boolean avatar = ConversationIds.isAvatar(to);
        if (avatar) {
            // Avatars are public to read but only their owner may write; this is the only upload path
            // that treats an avatar conversation as known, so it cannot leak into DMs or groups.
            if (!ConversationIds.avatarOwner(to).equals(session.username())) { error(session, "NOT_MEMBER", message, to); return; }
            if (!AVATAR_KIND.equals(message.getKind())) { error(session, "FILE_INVALID", message, to); return; }
            if (message.getSize() != null && message.getSize() > MAX_AVATAR_BYTES) {
                error(session, "AVATAR_TOO_LARGE", message, to); return;
            }
        } else {
            // Uploading into a direct conversation counts as sending, so it needs friendship too.
            String acl = server.sendError(session.username(), to);
            if (acl != null) { error(session, acl, message, to); return; }
            if (message.getSize() != null && message.getSize() > Protocol.MAX_FILE_BYTES) {
                error(session, "FILE_TOO_LARGE", message, to); return;
            }
        }
        if (!ConversationIds.isValidFileId(message.getFileId()) || message.getSize() == null
                || message.getSize() <= 0 || !(avatar || KINDS.contains(message.getKind() == null ? "" : message.getKind()))
                || message.getFileName() == null || message.getMime() == null || message.getMime().length() > 128) {
            error(session, "FILE_INVALID", message, to); return;
        }
        FileStore.FileMeta meta = new FileStore.FileMeta(message.getFileId(), to, session.username(),
                FileStore.sanitizeName(message.getFileName()), message.getMime(), message.getSize(), message.getKind());
        // Reject metadata whose server enrichment would make the final attachment announcement invalid.
        ChatMessage announced = attachment(session, meta);
        announced.setHistory(true);
        if (!Protocol.fitsLine(JsonCodec.encode(announced))) { error(session, "FILE_INVALID", message, to); return; }
        try {
            synchronized (this) {
                // Checked together with the insert, so sessionClosed cannot run in between and leak the upload.
                if (stopped || server.registry().sessionOf(session.username()).filter(s -> s.id() == session.id()).isEmpty()) return;
                FileStore.Upload upload = server.files().begin(meta);
                if (uploads.putIfAbsent(session.id(), upload) == null) return;
                upload.abort();
            }
        } catch (IllegalArgumentException | IOException e) {
            // Reported below, like a duplicate start.
        }
        error(session, "FILE_INVALID", message, to);
    }

    public void onChunk(ClientSession session, ChatMessage message) {
        FileStore.Upload upload = uploads.get(session.id());
        try {
            if (upload == null || !upload.metadata().fileId().equals(message.getFileId())
                    || message.getIndex() == null || message.getData() == null) throw new IllegalStateException();
            byte[] decoded = Base64.getDecoder().decode(message.getData());
            upload.write(message.getIndex(), decoded);
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            abort(session.id());
            error(session, "FILE_INVALID", message, upload == null ? null : upload.metadata().conversationId());
        }
    }

    public void onEnd(ClientSession session, ChatMessage message) {
        FileStore.Upload upload = uploads.get(session.id());
        try {
            if (upload == null || !upload.metadata().fileId().equals(message.getFileId())) throw new IllegalStateException();
            boolean avatarUpload = ConversationIds.isAvatar(upload.metadata().conversationId());
            if (!avatarUpload) {
                // The sender may have been removed from the group (or left it) since onStart. Check again before
                // anything is stored or published. This takes no GroupCommands lock, so lock order is unchanged.
                String acl = server.sendError(session.username(), upload.metadata().conversationId());
                if (acl != null) {
                    abort(session.id());
                    error(session, acl, message, upload.metadata().conversationId());
                    return;
                }
            }
            FileStore.FileMeta meta = avatarUpload ? upload.complete(FileTransfers::requireSmallPng) : upload.complete();
            uploads.remove(session.id(), upload);
            if (ConversationIds.isAvatar(meta.conversationId())) {
                // An avatar is not a chat message: no history, no broadcast. Only the uploader gets the
                // usual completion notice so the client knows the fileId is ready for profile_update.
                String line = JsonCodec.encode(attachment(session, meta));
                if (!Protocol.fitsLine(line)) throw new IllegalStateException();
                if (!session.enqueue(line)) server.removeClient(session.id(), ChatServer.REASON_SEND_QUEUE_FULL);
            } else if (!server.publish(attachment(session, meta))) throw new IllegalStateException();
            ChatServer.LOG.info("[INFO] File " + meta.fileId() + " uploaded by client " + session.id() + " (" + meta.size() + " bytes)");
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            abort(session.id());
            error(session, "FILE_INVALID", message, upload == null ? null : upload.metadata().conversationId());
        }
    }

    /**
     * Accepts only a PNG whose IHDR declares at most {@link #MAX_AVATAR_PIXELS} in each direction. Every
     * client decodes avatars on its UI thread, so a file claiming huge dimensions must never be stored.
     * Throws {@link IllegalStateException} for anything else.
     */
    static void requireSmallPng(Path file) throws IOException {
        byte[] head = new byte[PNG_HEADER_BYTES];
        try (InputStream in = Files.newInputStream(file)) {
            if (in.readNBytes(head, 0, head.length) < head.length) throw new IllegalStateException("Avatar is not a PNG");
        }
        ByteBuffer buffer = ByteBuffer.wrap(head);
        for (byte expected : PNG_SIGNATURE) {
            if (buffer.get() != expected) throw new IllegalStateException("Avatar is not a PNG");
        }
        buffer.getInt(); // IHDR length; the type that follows is what identifies the chunk
        if (buffer.getInt() != IHDR_TYPE) throw new IllegalStateException("Avatar is not a PNG");
        int width = buffer.getInt();
        int height = buffer.getInt();
        if (width < 1 || height < 1 || width > MAX_AVATAR_PIXELS || height > MAX_AVATAR_PIXELS) {
            throw new IllegalStateException("Avatar dimensions out of range");
        }
    }

    public void onGet(ClientSession session, ChatMessage message) {
        FileStore.FileMeta meta;
        try {
            meta = server.files().meta(message.getFileId()).orElse(null);
        } catch (IOException e) {
            error(session, "FILE_NOT_FOUND", message, null); return;
        }
        if (meta == null) { error(session, "FILE_NOT_FOUND", message, null); return; }
        if (!server.canAccess(session.username(), meta.conversationId())) {
            error(session, "NOT_MEMBER", message, meta.conversationId()); return;
        }
        String key = session.id() + ":" + meta.fileId();
        if (!downloads.add(key)) { downloadError(session, message, meta.conversationId()); return; }
        try {
            senders.execute(() -> {
                try (InputStream in = server.files().open(meta.fileId())) {
                    byte[] buffer = new byte[Protocol.FILE_CHUNK_BYTES];
                    int index = 0;
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        String data = Base64.getEncoder().encodeToString(n == buffer.length ? buffer : Arrays.copyOf(buffer, n));
                        if (!session.enqueueBulk(JsonCodec.encode(ChatMessage.fileChunk(meta.fileId(), index++, data)), BULK_WAIT)) {
                            downloadError(session, message, meta.conversationId());
                            return;
                        }
                    }
                    if (!session.enqueueBulk(JsonCodec.encode(ChatMessage.fileEnd(meta.fileId())), BULK_WAIT)) {
                        downloadError(session, message, meta.conversationId());
                    }
                } catch (IOException e) {
                    downloadError(session, message, meta.conversationId());
                } finally { downloads.remove(key); }
            });
        } catch (RejectedExecutionException e) {
            downloads.remove(key);
            downloadError(session, message, meta.conversationId());
        }
    }

    private ChatMessage attachment(ClientSession session, FileStore.FileMeta meta) {
        ChatMessage result = ChatMessage.chatIn(meta.conversationId(), session.id(), session.username(), meta.fileName(), server.clock().millis());
        result.setKind(meta.kind());
        result.setFileId(meta.fileId());
        result.setFileName(meta.fileName());
        result.setMime(meta.mime());
        result.setSize(meta.size());
        return result;
    }

    private void error(ClientSession session, String code, ChatMessage request, String to) {
        ChatMessage reply = ChatMessage.error(code, request.getFileId(), to);
        String line = JsonCodec.encode(reply);
        if (!Protocol.fitsLine(line)) line = JsonCodec.encode(ChatMessage.error(code));
        if (!session.enqueue(line)) server.removeClient(session.id(), ChatServer.REASON_SEND_QUEUE_FULL);
    }

    private static void downloadError(ClientSession session, ChatMessage request, String to) {
        // Bulk traffic leaves room for this control frame. A download failure must not eject a
        // slow reader, and a closing session will fail pending client downloads via onClosed.
        session.send(ChatMessage.error("FILE_INVALID", request.getFileId(), to));
    }

    private void abort(int id) {
        FileStore.Upload upload = uploads.remove(id);
        if (upload != null) upload.abort();
    }

    public synchronized void sessionClosed(int sessionId) { abort(sessionId); }

    public void shutdown() {
        synchronized (this) {
            stopped = true;
            uploads.keySet().forEach(this::abort);
        }
        senders.shutdownNow();
        try { senders.awaitTermination(2, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
