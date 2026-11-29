# Attachment Save Buttons Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every attachment bubble (image, video, audio/voice, file) offers a working "Lưu về máy" button in every state (loading, playable, failed), and "Thử tải lại" really retries the download.

**Architecture:** All changes live in `MediaBubbles`. A small `SaveTarget` seam replaces the direct `FileChooser` call so saving is testable headless. One `saveRow(message)` factory builds the button plus a status label and is used by every bubble state; the load step moves into a reusable `load(box, message)` so retry can re-run it. `MediaCache` already evicts failed downloads (`MediaCache.java:52`), so a retry fetches again.

**Tech Stack:** Java 17+, JavaFX, JUnit 5, Maven.

**Spec:** user request 2026-11-29 ("thêm nút download cho video, và các file nói chung khi gửi phải download được"); review findings I5/B and M7 in the 2026-11-28 media review; `docs/superpowers/specs/2026-11-21-zalo-style-chat-design.md` File criterion ("send/receive any file, click to save").

## Current state (verified at `07f0920`)

- Save button exists only for: `file` kind (`MediaBubbles.java:37,47`), images (`:69`), and the error card (`:122`).
- Playable video/audio (`:84-108`) and the loading state (`:38`, `:74`) have no save button.
- "Thử tải lại" (`:43`) calls `save()`, i.e. opens a save dialog; it does not reload the bubble.
- `save()` (`:133-142`) gives no success feedback; failures go to `errors` (MainView `showError`).
- An MP4/MP3 sent via "File" becomes a player bubble (`AttachmentKinds.kindFor`, `MainView.java:184`), so it currently cannot be saved.

## Global Constraints

- UI strings in Vietnamese, exactly: button `Lưu về máy`; retry button `Thử tải lại`; success status `Đã lưu: <file name>`; in-progress status `Đang lưu…`.
- File copy stays off the FX thread (`work` executor); UI updates via `Platform.runLater`, skipped when `disposed`.
- Keep the existing `MediaBubbles(ChatClient, MediaCache, Executor, Window, Consumer<Throwable>)` constructor used by `MainView.java:129`.
- Code comments and commit messages in English. `mvn -q test` green after each task.

## Review Focus

- Save pressed while the download is still running: must wait for the coalesced download, not start a second one, and save the complete file.
- Vietnamese / Unicode file names and names with `\ / : * ? " < > |`: suggested name sanitised, saved file name matches what the user picked.
- Copy failure (read-only folder, file locked by another program): error shown through `errors`, status label not left at `Đang lưu…`.
- Bubble disposed (conversation switched) mid-save: copy finishes, no UI update, no exception.
- Exactly one save button per bubble in every state: no duplicate after load → error transitions.

---

### Task 1: Save seam and save button on every loaded bubble

**Files:**
- Modify: `src/main/java/com/example/securechat/gui/MediaBubbles.java`
- Test: `src/test/java/com/example/securechat/gui/MediaBubblesPlaybackTest.java` (or a new `MediaBubblesSaveTest.java` reusing the same fixtures/helpers)

**Interfaces:**
- Produces:
  - `@FunctionalInterface interface SaveTarget { Optional<Path> choose(String suggestedName); }` (nested, package-private).
  - Package-private constructor `MediaBubbles(MediaCache cache, Executor work, Window owner, Consumer<Throwable> errors, SaveTarget target, Function<ChatMessage, CompletableFuture<Path>> loader)`; the public constructor delegates with a `FileChooser`-backed `SaveTarget` (title `Lưu tệp về máy`, owner window) and `loader = m -> cache.get(client, m.getFileId(), m.getFileName())`. Every place that today calls `cache.get(...)` (`:40`, `:138`) uses `loader` instead, so saving during a download coalesces through `MediaCache`. `MediaCache` is final, which is why the loader is a function rather than a subclass.
  - `static String suggestedName(String fileName)`: last path segment, `[<>:"|?*\p{Cntrl}]` → `_`, blank → `attachment` (moves the logic now at `:135-136`).
  - `private Node saveRow(ChatMessage message)`: `VBox`/`HBox` with a `Button` (`Lưu về máy`, style `media-action`, user data `"save"`) and a status `Label` (style `muted`, initially empty).

- [ ] **Step 1: Write failing tests**
  - `videoBubbleHasSaveButton`, `audioBubbleHasSaveButton`, `imageBubbleHasOneSaveButton`, `fileBubbleHasSaveButton`: after load, exactly one button with text `Lưu về máy` (file kind keeps one button; its text becomes `Lưu về máy`).
  - `saveCopiesCachedFileToChosenPath`: `SaveTarget` returns `dir/out/clip.mp4`; fire the button; wait; `Files.mismatch(source, target) == -1`; status label text `Đã lưu: clip.mp4`.
  - `saveCancelledDoesNothing`: `SaveTarget` returns `Optional.empty()`; no file written, status stays empty.
  - `saveFailureReportsError`: `SaveTarget` returns a path inside a non-existent read-only/invalid location (e.g. a path whose parent is an existing *file*); `errors` consumer receives one throwable; status not `Đang lưu…`.
  - `suggestedNameSanitises`: `"a/b\\c:d?.mp4"` → `"c_d_.mp4"`; `"Video Tết.mp4"` unchanged; `null`/`""` → `"attachment"`.
- [ ] **Step 2: Run** `mvn -q test -Dtest=MediaBubblesPlaybackTest` (or the new class) → new tests FAIL.
- [ ] **Step 3: Implement** the seam and `saveRow`; add `saveRow` to `image` (replace `:69`), `controls` (after the controls `HBox`, `:107`), and `fileCard` (replace the download button, `:129`). `save()` sets status `Đang lưu…` on the FX thread, copies on `work`, then `Đã lưu: <chosen file name>`; on failure clears status and calls `errors`.
- [ ] **Step 4: Run** the test class, then `mvn -q test` → all PASS.
- [ ] **Step 5: Commit** `feat: add save button to every loaded attachment bubble`.

### Task 2: Save while loading, and a real retry

**Files:**
- Modify: `src/main/java/com/example/securechat/gui/MediaBubbles.java`
- Test: same test class as Task 1

**Interfaces:**
- Consumes: `saveRow(ChatMessage)`, `SaveTarget`, `loader` and the package-private constructor (Task 1).
- Produces: `private void load(VBox box, ChatMessage message)` containing today's body of `create` after the `file` early-return (`:38-49`); `create` and the retry button both call it.

- [ ] **Step 1: Write failing tests**
  - `loadingBubbleHasSaveButton`: loader returns a never-completed future; the bubble shows `Đang tải <name>…` and exactly one `Lưu về máy` button.
  - `retryReloadsBubble`: loader fails the first call, succeeds (returns the fixture path) the second; after failure the bubble shows `Không tải được tệp này`, `Thử tải lại` and `Lưu về máy`; firing `Thử tải lại` leads to player controls (`media-play` button) and loader call count `2`.
  - `saveDuringLoadWaitsForDownload`: start save while the loader future is incomplete, complete it, then assert the target file matches.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement**
  - Loading state = loading label + `saveRow`. The inner `player()` loading label (`:74`) is removed in favour of the outer one staying until the player opens.
  - Failure state = `Không tải được tệp này` + `Thử tải lại` (clears box, calls `load`) + `saveRow`.
  - `playbackFailed` keeps its message and uses `saveRow` (no second button).
- [ ] **Step 4: Run** test class, then `mvn -q test` → PASS.
- [ ] **Step 5: Commit** `fix: make retry reload attachments and allow saving while loading`.

### Task 3: Docs and manual acceptance

**Files:**
- Modify: `README.md:154`, `docs/acceptance-zalo.md` (rows for File, Video, Audio/voice; also fix the stale "JavaFX codecs" wording at lines ~45, 54), `docs/superpowers/specs/2026-11-28-in-app-video-player-design.md` (note: save button on playable media)
- Modify: `run-gui.bat` — rebuild when any file under `src` or `pom.xml` is newer than `target\secure-tcp-chat.jar` (PowerShell one-liner comparing `LastWriteTime`), so testers never run a stale jar again.

- [ ] **Step 1:** Update docs: every attachment bubble has `Lưu về máy`; `Thử tải lại` reloads.
- [ ] **Step 2:** Update `run-gui.bat`; verify by touching a source file and running it (prints the build message), then running again (no rebuild).
- [ ] **Step 3: Manual GUI check** (two accounts, `run-server.bat` + 2× `run-gui.bat`): send PDF via File, MP4 via Video, MP4 via File, PNG via Ảnh, a voice message; on the receiver press `Lưu về máy` on each (including once while "Đang tải…"); compare with `certutil -hashfile <file> SHA256` on both sides. Record results in `docs/acceptance-zalo.md`.
- [ ] **Step 4: Commit** `docs: document save buttons and rebuild stale GUI jar`.

---

## Out of scope (separate plan)

- Audio-starvation clock deadlock in `VideoPlayer.clock()` (`VideoPlayer.java:334-344`), black fade-in posters, non-zero start timestamps, no-audio-line pacing, dedicated media executor — see `target/diag-video/REPORT.md` from the 2026-11-28 diagnosis.
- Opening a saved file / "show in folder" after saving.
