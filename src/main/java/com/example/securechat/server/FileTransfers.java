package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.model.JsonCodec;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.logging.Level;

/** Handles attachment control messages without blocking a session reader on downloads. */
public final class FileTransfers {
    private static final Set<String> KINDS = Set.of("file", "image", "video", "audio");
    static final String AVATAR_KIND = "avatar";
    static final long MAX_AVATAR_BYTES = 256 * 1024;
    static final int MAX_AVATAR_PIXELS = 128;
    static final String COVER_KIND = "cover";
    static final long MAX_COVER_BYTES = 512 * 1024;
    static final int MAX_COVER_WIDTH = 960;
    static final int MAX_COVER_HEIGHT = 320;
    static final long MAX_ALBUM_BYTES = 10 * 1024 * 1024;
    static final int MAX_CAPTION_CODE_POINTS = 200;
    /** Keeps 48/50 MP phone photos and refuses decompression bombs such as 16000 x 16000. */
    static final long MAX_IMAGE_PIXELS = 64_000_000;
    private static final Duration BULK_WAIT = Duration.ofSeconds(30);
    private final ChatServer server;
    private final Map<Integer, FileStore.Upload> uploads = new ConcurrentHashMap<>();
    private final Set<String> downloads = ConcurrentHashMap.newKeySet();
    /**
     * Per session, the fileId of the upload last refused or aborted. The client streams without waiting for an
     * answer, so the rest of that stream is ignored instead of drawing one error per line.
     */
    private final Map<Integer, String> rejected = new ConcurrentHashMap<>();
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
        if (uploads.containsKey(session.id())) { reject(session, "FILE_INVALID", message, to); return; }
        boolean avatar = ConversationIds.isAvatar(to);
        String caption = null;
        if (avatar) {
            // Avatars and covers are public to read but only their owner may write; this is the only upload
            // path that treats an avatar conversation as known, so it cannot leak into DMs or groups.
            if (!ConversationIds.avatarOwner(to).equals(session.username())) { reject(session, "NOT_MEMBER", message, to); return; }
            boolean cover = COVER_KIND.equals(message.getKind());
            if (!cover && !AVATAR_KIND.equals(message.getKind())) { reject(session, "FILE_INVALID", message, to); return; }
            if (message.getSize() != null && message.getSize() > (cover ? MAX_COVER_BYTES : MAX_AVATAR_BYTES)) {
                reject(session, cover ? "FILE_TOO_LARGE" : "AVATAR_TOO_LARGE", message, to); return;
            }
        } else if (ConversationIds.isAlbum(to)) {
            // Only the owner posts into an album; friends get read access in ChatServer.canAccess.
            if (!ConversationIds.albumOwner(to).equals(session.username())) { reject(session, "NOT_MEMBER", message, to); return; }
            if (!"image".equals(message.getKind())) { reject(session, "FILE_INVALID", message, to); return; }
            if (message.getSize() != null && message.getSize() > MAX_ALBUM_BYTES) {
                reject(session, "FILE_TOO_LARGE", message, to); return;
            }
            // strip(), not trim(): trim() would silently drop control characters that must be refused.
            String text = message.getCaption() == null ? "" : message.getCaption().strip();
            if (text.codePointCount(0, text.length()) > MAX_CAPTION_CODE_POINTS
                    || text.codePoints().anyMatch(Character::isISOControl)) {
                reject(session, "FILE_INVALID", message, to); return;
            }
            if (!text.isEmpty()) caption = text;
        } else {
            // Uploading into a direct conversation counts as sending, so it needs friendship too.
            String acl = server.sendError(session.username(), to);
            if (acl != null) { reject(session, acl, message, to); return; }
            if (message.getSize() != null && message.getSize() > Protocol.MAX_FILE_BYTES) {
                reject(session, "FILE_TOO_LARGE", message, to); return;
            }
        }
        if (!ConversationIds.isValidFileId(message.getFileId()) || message.getSize() == null
                || message.getSize() <= 0 || !(avatar || KINDS.contains(message.getKind() == null ? "" : message.getKind()))
                || message.getFileName() == null || message.getMime() == null || message.getMime().length() > 128) {
            reject(session, "FILE_INVALID", message, to); return;
        }
        FileStore.FileMeta meta = new FileStore.FileMeta(message.getFileId(), to, session.username(),
                FileStore.sanitizeName(message.getFileName()), message.getMime(), message.getSize(), message.getKind(),
                caption);
        // Reject metadata whose server enrichment would make the final attachment announcement or the
        // later file-list entry invalid.
        ChatMessage announced = attachment(session, meta);
        announced.setHistory(true);
        ChatMessage listed = ChatMessage.fileInfo(to, meta.fileId(), meta.fileName(), meta.mime(), meta.size(),
                meta.kind(), meta.uploader(), server.clock().millis(), meta.caption());
        if (!Protocol.fitsLine(JsonCodec.encode(announced)) || !Protocol.fitsLine(JsonCodec.encode(listed))) {
            reject(session, "FILE_INVALID", message, to); return;
        }
        try {
            synchronized (this) {
                // Checked together with the insert, so sessionClosed cannot run in between and leak the upload.
                if (stopped || server.registry().sessionOf(session.username()).filter(s -> s.id() == session.id()).isEmpty()) return;
                FileStore.Upload upload = server.files().begin(meta);
                if (uploads.putIfAbsent(session.id(), upload) == null) { rejected.remove(session.id()); return; }
                upload.abort();
            }
        } catch (IllegalArgumentException | IOException e) {
            // Reported below, like a duplicate start.
            logFailure("File upload start", e);
        }
        reject(session, "FILE_INVALID", message, to);
    }

    public void onChunk(ClientSession session, ChatMessage message) {
        if (isRejected(session, message)) return;
        FileStore.Upload upload = uploads.get(session.id());
        try {
            if (upload == null || !upload.metadata().fileId().equals(message.getFileId())
                    || message.getIndex() == null || message.getData() == null) throw new IllegalStateException();
            byte[] decoded = Base64.getDecoder().decode(message.getData());
            upload.write(message.getIndex(), decoded);
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            logFailure("File chunk", e);
            abort(session.id());
            if (upload != null) ignoreRestOf(session, upload.metadata().fileId());
            error(session, "FILE_INVALID", message, upload == null ? null : upload.metadata().conversationId());
        }
    }

    public void onEnd(ClientSession session, ChatMessage message) {
        // The end of a rejected stream: nothing more is coming, so forget it.
        if (isRejected(session, message)) { rejected.remove(session.id()); return; }
        FileStore.Upload upload = uploads.get(session.id());
        try {
            if (upload == null || !upload.metadata().fileId().equals(message.getFileId())) throw new IllegalStateException();
            boolean avatarUpload = ConversationIds.isAvatar(upload.metadata().conversationId());
            // Avatars, covers and album photos are not chat messages. Only their owner can start them, and
            // that never changes, so there is no send permission to check again.
            boolean privateUpload = avatarUpload || ConversationIds.isAlbum(upload.metadata().conversationId());
            if (!privateUpload) {
                // The sender may have been removed from the group (or left it) since onStart. Check again before
                // anything is stored or published. This takes no GroupCommands lock, so lock order is unchanged.
                String acl = server.sendError(session.username(), upload.metadata().conversationId());
                if (acl != null) {
                    abort(session.id());
                    error(session, acl, message, upload.metadata().conversationId());
                    return;
                }
            }
            FileStore.FileMeta meta = upload.complete(contentCheck(upload.metadata()));
            uploads.remove(session.id(), upload);
            if (privateUpload) {
                // No history, no broadcast. Only the uploader gets the usual completion notice, so the
                // client knows the fileId is ready (for profile_update or the photo timeline).
                String line = JsonCodec.encode(attachment(session, meta));
                if (!Protocol.fitsLine(line)) throw new IllegalStateException();
                if (!session.enqueue(line)) server.removeClient(session.id(), ChatServer.REASON_SEND_QUEUE_FULL);
            } else {
                boolean published;
                try {
                    published = server.publish(attachment(session, meta));
                } catch (UnconfirmedWriteException e) {
                    // The message may be stored, so the file it names has to stay.
                    ChatServer.LOG.warning("[WARN] File " + meta.fileId() + " kept: its message may be stored");
                    throw e;
                } catch (IOException e) {
                    // The message was not stored, so the file must not stay listed.
                    discard(meta.fileId());
                    throw e;
                }
                if (!published) throw new IllegalStateException();
            }
            ChatServer.LOG.info("[INFO] File " + meta.fileId() + " uploaded by client " + session.id() + " (" + meta.size() + " bytes)");
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            logFailure("File upload", e);
            abort(session.id());
            // An end naming another file cuts off an upload whose own chunks may still be on the way.
            if (upload != null && !upload.metadata().fileId().equals(message.getFileId())) {
                ignoreRestOf(session, upload.metadata().fileId());
            }
            error(session, "FILE_INVALID", message, upload == null ? null : upload.metadata().conversationId());
        }
    }

    /** Storage fails with {@link IOException}; the other types refuse what the client sent. */
    private static void logFailure(String what, Exception e) {
        ChatServer.LOG.log(e instanceof IOException ? Level.WARNING : Level.FINE,
                what + " failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
    }

    /** Removes a stored upload that will not be announced; a failure to do so is only logged. */
    private void discard(String fileId) {
        try {
            server.files().delete(fileId);
        } catch (IOException e) {
            ChatServer.LOG.warning("Unpublished file " + fileId + " not removed: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** What a completed upload must pass before it is stored. */
    private static FileStore.PartCheck contentCheck(FileStore.FileMeta meta) {
        if (ConversationIds.isAvatar(meta.conversationId())) {
            boolean cover = COVER_KIND.equals(meta.kind());
            return part -> requirePng(part,
                    cover ? MAX_COVER_WIDTH : MAX_AVATAR_PIXELS, cover ? MAX_COVER_HEIGHT : MAX_AVATAR_PIXELS);
        }
        return "image".equals(meta.kind()) ? FileTransfers::requireViewableSize : part -> { };
    }

    /**
     * Refuses an image declaring more than {@link #MAX_IMAGE_PIXELS} pixels over all its frames, or none: every
     * viewer's client decodes it in full. Other content passes, because those clients cannot decode it at all.
     * Throws {@link IllegalStateException} to refuse.
     */
    private static void requireViewableSize(Path file) throws IOException {
        ImageHeaders.read(file).ifPresent(size -> {
            if (size.width() < 1 || size.height() < 1 || (long) size.width() * size.height() * size.frames() > MAX_IMAGE_PIXELS) {
                throw new IllegalStateException("Image dimensions out of range");
            }
        });
    }

    /**
     * Accepts only a PNG whose IHDR declares at most {@code maxWidth} x {@code maxHeight}. Every client
     * decodes avatars and covers on its UI thread, so a file claiming huge dimensions must never be stored.
     * Throws {@link IllegalStateException} for anything else.
     */
    static void requirePng(Path file, int maxWidth, int maxHeight) throws IOException {
        ImageHeaders.Size size = ImageHeaders.png(file);
        int width = size.width();
        int height = size.height();
        if (width < 1 || height < 1 || width > maxWidth || height > maxHeight) {
            throw new IllegalStateException("Image dimensions out of range");
        }
    }

    public void onGet(ClientSession session, ChatMessage message) {
        FileStore.FileMeta meta;
        try {
            meta = server.files().meta(message.getFileId()).orElse(null);
        } catch (IOException e) {
            logFailure("File lookup", e);
            error(session, "FILE_NOT_FOUND", message, null); return;
        }
        if (meta == null) { error(session, "FILE_NOT_FOUND", message, null); return; }
        if (!server.canAccess(session.username(), meta.conversationId())) {
            String code = ConversationIds.isAlbum(meta.conversationId()) ? "NOT_FRIENDS" : "NOT_MEMBER";
            error(session, code, message, meta.conversationId()); return;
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
                    logFailure("File download", e);
                    downloadError(session, message, meta.conversationId());
                } finally { downloads.remove(key); }
            });
        } catch (RejectedExecutionException e) {
            downloads.remove(key);
            downloadError(session, message, meta.conversationId());
        }
    }

    /** Deletes one photo of the sender's own album; no other stored file can be deleted. */
    public void onDelete(ClientSession session, ChatMessage message) {
        String conversation = null;
        try {
            FileStore.FileMeta meta = server.files().meta(message.getFileId()).orElse(null);
            if (meta == null || !ConversationIds.isAlbum(meta.conversationId())) {
                error(session, "FILE_INVALID", message, null); return;
            }
            conversation = meta.conversationId();
            if (!ConversationIds.albumOwner(conversation).equals(session.username())) {
                error(session, "NOT_MEMBER", message, conversation); return;
            }
            if (!server.files().delete(meta.fileId())) { error(session, "FILE_INVALID", message, conversation); return; }
            if (!session.enqueue(JsonCodec.encode(ChatMessage.fileDeleted(meta.fileId())))) {
                server.removeClient(session.id(), ChatServer.REASON_SEND_QUEUE_FULL);
            }
            ChatServer.LOG.info("[INFO] File " + meta.fileId() + " deleted by client " + session.id());
        } catch (IOException e) {
            ChatServer.LOG.warning("File delete failed: " + e.getClass().getSimpleName());
            error(session, "FILE_INVALID", message, conversation);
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

    /** Refuses a {@code file_start}: one error now, silence for the chunks and end that follow it. */
    private void reject(ClientSession session, String code, ChatMessage request, String to) {
        String fileId = request.getFileId();
        FileStore.Upload active = uploads.get(session.id());
        // A repeated start of the running upload must not silence that upload.
        if (fileId != null && (active == null || !active.metadata().fileId().equals(fileId))) ignoreRestOf(session, fileId);
        error(session, code, request, to);
    }

    /** Call before sending the error: a full queue drops the session, which then clears the entry. */
    private void ignoreRestOf(ClientSession session, String fileId) {
        rejected.put(session.id(), fileId);
        // Another thread may have removed the session already; sessionClosed would not run again for it.
        if (server.registry().sessionOf(session.username()).filter(s -> s.id() == session.id()).isEmpty()) {
            rejected.remove(session.id());
        }
    }

    private boolean isRejected(ClientSession session, ChatMessage message) {
        String fileId = rejected.get(session.id());
        return fileId != null && fileId.equals(message.getFileId());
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

    public synchronized void sessionClosed(int sessionId) {
        abort(sessionId);
        rejected.remove(sessionId);
    }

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
