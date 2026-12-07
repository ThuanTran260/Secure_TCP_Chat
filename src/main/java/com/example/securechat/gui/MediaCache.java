package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.model.ConversationIds;
import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Coalesces downloads and exposes only complete files, never partial media. */
public final class MediaCache {
    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "media-cache"); thread.setDaemon(true); return thread;
    });
    /** One thread, so that transfers are requested in the order the files were asked for. */
    private static final ExecutorService ORDER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "media-cache-queue"); thread.setDaemon(true); return thread;
    });
    /** The server sends only a few files at once and refuses the overflow, so the rest wait here. */
    private static final int MAX_IN_FLIGHT = 4;
    private final Path root;
    private final Queue<Runnable> waiting = new ArrayDeque<>(); // guarded by this, like inFlight
    private int inFlight;
    private final ConcurrentHashMap<String, CompletableFuture<Path>> downloads = new ConcurrentHashMap<>();

    /** Told the id of every file asked for; tests count the requests with it. */
    Consumer<String> onRequest = fileId -> { };

    public MediaCache(Path root) { this.root = Objects.requireNonNull(root).toAbsolutePath().normalize(); }

    public Path pathFor(String fileId, String fileName) {
        if (!ConversationIds.isValidFileId(fileId)) throw new IllegalArgumentException("File không hợp lệ");
        String name = fileName == null ? "attachment" : fileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", "_");
        if (name.isBlank() || name.equals(".") || name.equals("..")) name = "attachment";
        if (name.length() > 120) name = name.substring(0, 120);
        Path result = root.resolve(fileId + "_" + name).normalize();
        if (!result.startsWith(root)) throw new IllegalArgumentException("File không hợp lệ");
        return result;
    }

    public CompletableFuture<Path> get(ChatClient client, String fileId, String fileName) {
        Path target = pathFor(fileId, fileName);
        onRequest.accept(fileId);
        CompletableFuture<Path> result = downloads.computeIfAbsent(fileId, unused -> {
            CompletableFuture<Path> file = new CompletableFuture<>();
            ORDER.execute(() -> {
                try {
                    Files.createDirectories(root);
                    // A file already on disk needs no transfer slot.
                    if (Files.isRegularFile(target)) file.complete(target);
                    else enqueue(() -> download(client, fileId, target).whenComplete((path, error) -> {
                        transferFinished();
                        if (error != null) file.completeExceptionally(error); else file.complete(path);
                    }));
                } catch (IOException | RuntimeException e) { file.completeExceptionally(e); }
            });
            return file;
        });
        result.whenComplete((path, error) -> { if (error != null) downloads.remove(fileId, result); });
        return result;
    }

    private synchronized void enqueue(Runnable transfer) {
        if (inFlight == MAX_IN_FLIGHT) waiting.add(transfer);
        else { inFlight++; ORDER.execute(transfer); }
    }

    /** Hands the slot to the longest waiting transfer. */
    private synchronized void transferFinished() {
        Runnable next = waiting.poll();
        if (next == null) inFlight--; else ORDER.execute(next);
    }

    private static CompletableFuture<Path> download(ChatClient client, String fileId, Path target) {
        Path part = target.resolveSibling(target.getFileName() + "." + java.util.UUID.randomUUID() + ".part");
        return client.download(fileId, part).thenApplyAsync(downloaded -> {
            try {
                try { Files.move(downloaded, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException e) { Files.move(downloaded, target, StandardCopyOption.REPLACE_EXISTING); }
                return target;
            } catch (IOException e) { throw new CompletionException(e); }
        }, IO).whenCompleteAsync((path, error) -> {
            if (error != null) try { Files.deleteIfExists(part); } catch (IOException ignored) { }
        }, IO);
    }
}
