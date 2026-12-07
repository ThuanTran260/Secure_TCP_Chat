# Profile Page and Photo Timeline Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Zalo-like "Thông tin tài khoản" window for any user (cover, avatar, details, shared groups, a day-grouped photo timeline, a visible Hủy kết bạn button), owner editing and photo posting, and no "TLS" text in the GUI.

**Architecture:** Server: profile details live in `ProfileStore` and travel only in a new per-request `profile_info` reply (friends and owner get the private fields). Photos are ordinary uploads into a new per-user conversation `album:<user>` (no history, no broadcast), listed with the existing `file_list_request`, read-gated to the owner and friends, deletable with a new `file_delete`. The cover is a second PNG kind (`cover`) in the existing `avatar:<user>` conversation. Client: `ChatClient` gets thin request methods, `ChatState` keeps the replies, two JavaFX-free helpers (`ProfileModel`, `PhotoDays`) decide what the window shows, and the JavaFX `ProfileWindow` only renders them.

**Tech Stack:** Java 17, JavaFX 21, Jackson JSON lines over TLS, Maven, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-12-07-profile-page-design.md` (read it; this plan does not repeat its goals).

## Global Constraints

- Work only in `E:\luyentaphe\LapTrinhMang\Chuong16-zalo-social` on `feat/zalo-social`; never commit to `main`; do not push; never commit `docs/Huong_dan_bao_cao_Lap_trinh_mang_1.docx`.
- Every JSON line ≤ `Protocol.MAX_LINE_BYTES` (4096); size-check any line whose content a user controls before storing anything.
- Error codes (all existing, exact): `INVALID_PROFILE`, `USER_NOT_FOUND`, `NOT_FRIENDS`, `NOT_MEMBER`, `FILE_INVALID`, `FILE_TOO_LARGE`, `FILE_NOT_FOUND`, `AVATAR_TOO_LARGE`. No new error codes.
- Wire names (exact): `profile_request`, `profile_info`, `file_delete`, `file_deleted`; JSON fields `birthDate`, `gender`, `bio`, `coverFileId`, `caption`; gender values `male` | `female` | `other`; relation values `none` | `outgoing` | `incoming` | `friends` | `self` (`self` only in `profile_info` for the requester's own profile).
- Limits (exact): bio ≤ 100 code points after trim; caption ≤ 200 code points after trim; birth date ISO `yyyy-MM-dd` from `1900-01-01` to today (server clock); cover PNG IHDR ≤ 960×320 and ≤ 512 KB (`512 * 1024`); album photo ≤ 10 MB (`10 * 1024 * 1024`), kind `image`; timeline ≤ 200 newest (existing `FILE_LIST_LIMIT`).
- UI strings (exact): `Thông tin tài khoản`, `Nhắn tin`, `Hủy kết bạn`, `Kết bạn`, `Đã gửi lời mời`, `Đồng ý`, `Chỉnh sửa`, `Đăng ảnh`, `Thông tin cá nhân`, `Giới tính`, `Ngày sinh`, `Giới thiệu`, `Nam`, `Nữ`, `Khác`, `Chưa cập nhật`, `Nhóm chung (N)` (N = the number), `Hình ảnh`, `Chưa có ảnh nào`, `Hôm nay`, `Hôm qua`, `Chú thích`, `Xóa ảnh`, `Bạn có chắc muốn xóa ảnh này?`, `Đổi ảnh bìa`, `Kết bạn để xem thông tin và hình ảnh`, `Không thể dùng ảnh này làm ảnh bìa`, `Bạn có chắc muốn hủy kết bạn với {name}?`; client-side size message `Ảnh vượt quá 10 MB`; dates shown as `dd/MM/yyyy`.
- Persistence through `JsonFiles.writeAtomically` with in-memory rollback on `IOException`; old `profiles.json` and old file `.json` metadata without the new fields must load (new fields read as null).
- Lock order unchanged: GroupCommands lock → history → groups; GroupCommands lock → friends monitor; never take the friends monitor while holding the `FileTransfers` monitor (album read checks call `friends.areFriends` outside `synchronized (this)`).
- No new dependencies; JavaFX only in `gui`; `ChatClient` stays GUI-free and is called off the FX thread (`MainView.run`); English code comments and commit messages; `mvn -q test` green after every task.

## Review Focus

- A stranger or an ex-friend crafts `file_list_request album:<user>`, `file_get <albumFileId>` or `profile_request` → no photo list, no bytes, no birth date/gender/bio (Task 1 `unfriendHidesAlbum`, `strangerCannotListOrDownloadAlbum`; Task 2 `unfriendHidesDetails`).
- A 200-character Vietnamese or emoji caption, a 100-character emoji bio → accepted and every resulting line ≤ 4096 bytes (Task 1 `longestCaptionFitsEveryLine`; Task 2 `longestBioFitsProfileInfo`).
- The owner deletes a photo while a friend's profile window lists it → the friend's next list has no entry and `file_get` gives `FILE_NOT_FOUND` (Task 1 `ownerDeletesAlbumPhoto`).
- An existing data directory (old `profiles.json`, old file metadata, existing avatars) → loads, avatars still show, avatar upload and `profile_update` with only name/avatar behave as before (Task 1 `oldMetaWithoutCaptionLoads`; Task 2 `oldProfilesFileLoads`, `nameOnlyUpdateKeepsDetails`).
- Unfriending from the profile window while that DM is open → window shows the stranger view, DM closes as with the context menu, no exception (Task 3 `relationChangeMarksProfileStale`, `strangerModelHidesDetails`; manual check M3).

---

### Task 1: Server — cover kind, album conversation, captions, photo delete

**Files:**
- Modify: `model/ConversationIds.java`, `model/MessageType.java`, `model/ChatMessage.java`, `server/FileStore.java`, `server/FileTransfers.java`, `server/ChatServer.java`, `server/ClientHandler.java`
- Test: `ConversationIdsTest`, `ChatMessageExtTest`, `FileStoreTest`, new `server/ChatServerAlbumTest` (extends `ServerFeatureTestSupport`)

**Interfaces:**
- Produces:
  - `ConversationIds.album(String username)` → `"album:<normalized>"` (throws `IllegalArgumentException` for an invalid name), `isAlbum(String id)`, `albumOwner(String id)` — same rules as the `avatar` trio.
  - `MessageType.FILE_DELETE("file_delete")`, `FILE_DELETED("file_deleted")`.
  - `ChatMessage`: field `caption` (getter/setter, copied by `copy()`); `fileStart(String fileId, String to, String fileName, String mime, long size, String kind, String caption)` (the 6-arg one stays, caption null); `fileInfo(..., String uploader, long timestamp, String caption)` (the 8-arg one stays); `fileDelete(String fileId)`; `fileDeleted(String fileId)`.
  - `FileStore.FileMeta` gains an 8th component `String caption` (nullable); `FileStore.begin` keeps it; `public synchronized boolean delete(String fileId) throws IOException` (true when a completed file was removed; removes `.json` first, then `.bin`, so a half-failed delete is already unlisted and undownloadable).
  - `FileTransfers`: `static final String COVER_KIND = "cover"`, `MAX_COVER_BYTES = 512 * 1024`, `MAX_COVER_WIDTH = 960`, `MAX_COVER_HEIGHT = 320`, `MAX_ALBUM_BYTES = 10 * 1024 * 1024`, `MAX_CAPTION_CODE_POINTS = 200`; `static void requirePng(Path file, int maxWidth, int maxHeight)` (the avatar check becomes `requirePng(file, 128, 128)`); `public void onDelete(ClientSession session, ChatMessage message)`.
  - `ChatServer.canAccess`: `album:<owner>` readable by the owner and the owner's friends.

- [ ] **Step 1: Write failing tests**
  - `ConversationIdsTest.albumIds`: `album(" An ")` = `"album:an"`; `isAlbum("album:an")` true; `isAlbum("album:")`, `isAlbum("album:AN")`, `isAlbum(null)` false; `albumOwner("album:an")` = `"an"`; `album("")` throws.
  - `ChatMessageExtTest.captionAndDeleteRoundTrip`: encode/decode `fileStart(..., "Đà Lạt")`, `fileInfo(..., "Đà Lạt")`, `fileDelete(id)`, `fileDeleted(id)` keep type, `fileId`, `caption`.
  - `FileStoreTest.captionPersists`, `oldMetaWithoutCaptionLoads` (write a `.json` + `.bin` pair whose JSON has no `caption` → `meta(id)` present with `caption()` null), `deleteRemovesFileAndMeta` (after `delete` → `meta` empty, `list` empty, `open` fails), `deleteUnknownReturnsFalse`.
  - `ChatServerAlbumTest` (an, binh friends; chi stranger):
    - `ownerUploadsAlbumPhotoWithCaption`: an uploads `image` to `album:an` with caption `"Đà Lạt"` → an gets the completion `message` line; binh gets no `message` line; `history_request album:an` → `UNKNOWN_CONVERSATION`; binh `file_list_request album:an` → one `file_info` (`caption` `"Đà Lạt"`, `from` `"an"`) then `file_list_end`.
    - `friendDownloadsAlbumPhoto`: binh `file_get` → the bytes.
    - `strangerCannotListOrDownloadAlbum`: chi list → error `NOT_FRIENDS`, no `file_info`; chi `file_get` → `NOT_FRIENDS`, no `file_chunk`.
    - `unfriendHidesAlbum`: after `friend_remove`, binh list and `file_get` → `NOT_FRIENDS`.
    - `nonOwnerCannotUploadToAlbum` → `NOT_MEMBER`, nothing stored.
    - `albumAcceptsOnlyImages`: kind `file` → `FILE_INVALID`.
    - `albumRejectsOverTenMegabytes`: size `10 * 1024 * 1024 + 1` → `FILE_TOO_LARGE`.
    - `captionRules`: `"😀".repeat(201)` → `FILE_INVALID`; `"a\u0007"` → `FILE_INVALID`; `"  hi  "` stored as `"hi"`; `"   "` stored as null.
    - `longestCaptionFitsEveryLine`: caption `"😀".repeat(200)` with a 120-char file name → accepted; every line binh and an receive is ≤ 4096 bytes.
    - `ownerDeletesAlbumPhoto`: an `file_delete` → `file_deleted` with that `fileId`; binh list → only `file_list_end`; binh `file_get` → `FILE_NOT_FOUND`.
    - `deleteRules`: binh deletes an's photo → `NOT_MEMBER` and it is still listed; deleting a DM file or an unknown id → `FILE_INVALID`.
    - `coverUpload`: an uploads a 960×320 PNG with kind `cover` to `avatar:an` → completion notice to an only; chi can `file_get` it; a 961×320 PNG → `FILE_INVALID`; declared size `512 * 1024 + 1` → `FILE_TOO_LARGE`; binh uploading to `avatar:an` → `NOT_MEMBER`.
- [ ] **Step 2:** run `mvn -q test -Dtest=ConversationIdsTest,ChatMessageExtTest,FileStoreTest,ChatServerAlbumTest`; expect compile failures / failures for the missing behaviour.
- [ ] **Step 3: Implement.**
  - `onStart`: an `avatar:` conversation accepts kind `avatar` (≤ 256 KB, `AVATAR_TOO_LARGE`) or `cover` (≤ 512 KB, else `FILE_TOO_LARGE`); an `album:` conversation needs owner (`NOT_MEMBER`), kind `image` (`FILE_INVALID`), ≤ 10 MB (`FILE_TOO_LARGE`), a valid caption (`FILE_INVALID`); captions are trimmed, blank → null, and ignored (stored null) outside albums. Size-check the would-be `file_info` line (with caption) next to the existing announcement check.
  - `onEnd`: covers complete with `requirePng(file, 960, 320)`; album uploads skip the send re-check and, like avatars, only notify the uploader (no history, no publish).
  - Read gate: album list in `handleFileList` and download in `onGet` answer `NOT_FRIENDS` when `canAccess` is false; other conversations keep their codes.
  - `onDelete`: unknown id or a meta outside any `album:` → `FILE_INVALID`; album of another user → `NOT_MEMBER`; else `files().delete` then `file_deleted` to the requester. Dispatch `FILE_DELETE` from `ClientHandler`.
- [ ] **Step 4:** focused tests green, then `mvn -q test` green (existing avatar, upload, TC tests unchanged).
- [ ] **Step 5:** commit `feat: add photo albums, covers and photo delete on the server`.

### Task 2: Server — profile details and profile_request

**Files:**
- Modify: `server/ProfileStore.java`, `model/MessageType.java`, `model/ChatMessage.java`, `server/ClientHandler.java`
- Test: `ProfileStoreTest`, `ChatServerProfileTest`, `ChatMessageExtTest`

**Interfaces:**
- Consumes: Task 1 `COVER_KIND`, cover uploads into `avatar:<user>`.
- Produces:
  - `ProfileStore.Profile(String username, String displayName, String avatarFileId, String birthDate, String gender, String bio, String coverFileId)`.
  - `ProfileStore.Change(String displayName, String avatarFileId, String birthDate, String gender, String bio, String coverFileId)` — null = keep; `""` = clear (birthDate, gender, bio only).
  - `public synchronized Profile update(String username, Change change) throws IOException` (the 3-arg `update` stays and delegates).
  - Static normalizers, each throwing `IllegalArgumentException` when invalid and returning `""` for a clear: `normalizeBirthDate(String value, LocalDate today)`, `normalizeGender(String value)`, `normalizeBio(String value)` (trim; blank → `""`).
  - `MessageType.PROFILE_REQUEST("profile_request")`, `PROFILE_INFO("profile_info")`.
  - `ChatMessage`: fields `birthDate`, `gender`, `bio`, `coverFileId` (getters/setters, copied by `copy()`); `profileUpdate(String displayName, String avatarFileId, String birthDate, String gender, String bio, String coverFileId)`; `profile(String username, String displayName, String avatarFileId, String coverFileId)`; `profileRequest(String username)` (`to` = username); `profileInfo(String username, String displayName, String avatarFileId, String coverFileId, String relation, String birthDate, String gender, String bio)`.

- [ ] **Step 1: Write failing tests**
  - `ProfileStoreTest`: `storesDetails` (birthDate `"2004-05-17"`, gender `"female"`, bio `"Xin chào"`, survive a reload), `emptyStringClears`, `nullKeepsValue`, `oldProfilesFileLoads` (a file with only username/displayName/avatarFileId → new fields null), `detailsRollBackOnWriteFailure` (follow the existing rollback test), `birthDateRules` (`"1900-01-01"` and today valid; `"1899-12-31"`, tomorrow, `"2004-02-30"`, `"17/05/2004"` invalid), `genderRules` (trimmed, then exact: `male`/`female`/`other` and `" male "` → `"male"` valid; `"MALE"`, `"Nam"` invalid), `bioRules` (`"😀".repeat(100)` valid, 101 invalid, `"a\u0007"` invalid, `"  hi  "` → `"hi"`).
  - `ChatServerProfileTest` (an, binh friends; chi stranger; an has set details):
    - `friendSeesDetails`: binh `profile_request an` → `profile_info` with the three details, relation `friends`.
    - `strangerSeesOnlyPublicFields`: chi → displayName, avatarFileId, coverFileId, relation `none`; `getBirthDate()`, `getGender()`, `getBio()` null and the raw line does not contain the bio text.
    - `ownerSeesOwnDetails`: relation `self`, details present.
    - `pendingRequesterSeesNoDetails`: relation `outgoing`, no details.
    - `unfriendHidesDetails`: after `friend_remove`, binh's request has no details.
    - `unknownUserRequest` → `USER_NOT_FOUND`.
    - `broadcastNeverCarriesDetails`: the `profile` line binh receives after an's update carries `coverFileId` and none of the detail values.
    - `invalidDetailsRejected`: gender `"x"` → `INVALID_PROFILE`, nothing stored, no `profile` broadcast.
    - `coverFileIdMustBeOwnCover`: an avatar file id, another user's cover, or an unknown id → `INVALID_PROFILE`; an's own cover → accepted and broadcast.
    - `nameOnlyUpdateKeepsDetails`: the old 2-field `profile_update` keeps birthDate/gender/bio/cover.
    - `longestBioFitsProfileInfo`: bio `"😀".repeat(100)` and a 40-char display name → `profile_info` ≤ 4096 bytes and received.
  - `ChatMessageExtTest.profileInfoRoundTrip`.
- [ ] **Step 2:** run them; expect failures.
- [ ] **Step 3: Implement.** Validate in `handleProfileUpdate` with `LocalDate.now(server.clock())` before taking the friends monitor; a cover id must be a completed upload by the requester into `avatar:<requester>` with kind `cover`. `handleProfileRequest`: normalize `to`; unknown user → `USER_NOT_FOUND`; relation `self` for the requester, else from `friends().relation`; include details only for `self` or `friends`; size-check the line.
- [ ] **Step 4:** focused tests green, then `mvn -q test` green.
- [ ] **Step 5:** commit `feat: add profile details and profile requests on the server`.

### Task 3: Client API, state and JavaFX-free helpers

**Files:**
- Modify: `client/ChatClient.java`, `gui/ChatState.java`, `gui/AvatarImages.java`
- Create: `gui/PhotoDays.java`, `gui/ProfileModel.java`
- Test: `ChatClientExtTest`, `ChatStateTest`, `AvatarImagesTest`, new `PhotoDaysTest`, new `ProfileModelTest`

**Interfaces:**
- Consumes: Task 1 and Task 2 `ChatMessage` factories and wire behaviour.
- Produces:
  - `ChatClient`: `COVER_KIND = "cover"`, `MAX_COVER_BYTES = 512 * 1024`, `MAX_ALBUM_BYTES = 10 * 1024 * 1024`; `requestProfile(String username)`; `updateProfile(String displayName, String avatarFileId, String birthDate, String gender, String bio, String coverFileId)`; `String uploadCover(Path png)`; `String uploadAlbumPhoto(Path image, String caption)` (over 10 MB → `IllegalArgumentException("Ảnh vượt quá 10 MB")`, kind `image`, into `album:<me>`); `deletePhoto(String fileId)`; `uploadFile` accepts kind `cover` only for an avatar conversation. All `throws IOException`.
  - `ChatState`:
    - `record ProfileInfo(String username, String displayName, String avatarFileId, String coverFileId, String relation, String birthDate, String gender, String bio)`; `Optional<ProfileInfo> profileInfo(String username)` (filled by `profile_info`, notifies listeners).
    - `SharedFile` gains a last component `String caption`.
    - `file_deleted` removes that file id from every shared-file list and notifies.
    - A `message` line to an `album:` conversation is ignored, like `avatar:`.
    - `removeListener(Runnable)`.
    - `int sharedGroupCount(String username)`: my groups whose members contain that user.
    - `boolean profileStale(String username)`: a cached `ProfileInfo` exists, the user is in `people`, and their relation differs from the cached one.
  - `AvatarImages.toCoverPng(byte[] data)` → PNG bytes: centre-crop to 3:1, scale to 960×320, then 840×280, 720×240, 600×200, 480×160 until ≤ 512 KB; undecodable data or no fit → `IllegalArgumentException("Không thể dùng ảnh này làm ảnh bìa")`.
  - `PhotoDays.Day(String label, List<ChatState.SharedFile> files)`; `static List<Day> group(List<ChatState.SharedFile> files, LocalDate today, ZoneId zone)`: newest first, labels `Hôm nay`, `Hôm qua`, else `dd/MM/yyyy`.
  - `ProfileModel` (record) built by `static ProfileModel of(ChatState state, String me, String username)` with: `boolean self`, `String displayName`, `String handle` (`@username`), `boolean showDetails` (self or friends), `String genderText` (`Nam`/`Nữ`/`Khác`/`Chưa cập nhật`), `String birthDateText` (`dd/MM/yyyy` or `Chưa cập nhật`), `String bioText` (or `Chưa cập nhật`), `String relationButton` (`Hủy kết bạn` / `Kết bạn` / `Đã gửi lời mời` / `Đồng ý`, null for self), `boolean relationEnabled` (false only for `Đã gửi lời mời`), `boolean showMessageButton` (friends only), `String sharedGroupsText` (`Nhóm chung (N)`, null for self). Relation comes from `state.person(username)` when known, else from the cached `ProfileInfo`, else `none`.

- [ ] **Step 1: Write failing tests**
  - `ChatClientExtTest` (real server): `profileRequestRoundTrip` (after `updateProfile` with details, a friend's `requestProfile` receives `profile_info` carrying them), `albumPhotoUploadListAndDelete` (upload with caption → `requestFileList(album:me)` returns it → `deletePhoto` → `file_deleted`), `coverUploadAndProfileUpdate` (`uploadCover` then `updateProfile(null, null, null, null, null, coverId)` → friend gets `profile` with that `coverFileId`), `albumPhotoOverTenMegabytesRejectedLocally` (no line sent).
  - `ChatStateTest`: `profileInfoStored`, `fileDeletedRemovesSharedFile`, `albumMessageIgnored` (no conversation, no unread), `captionKeptInSharedFile`, `sharedGroupCountCountsMyGroupsWithThatMember`, `relationChangeMarksProfileStale` (cached info relation `friends`, then `friend` line relation `none` → `profileStale` true; after a new `profile_info` → false), `removedListenerNotCalled`.
  - `AvatarImagesTest`: `coverIsThreeToOne` (a 4000×1000 JPEG → 960×320 PNG), `coverStepsDownWhenTooLarge` (random-noise 3000×1000 → width < 960, width = 3 × height, bytes ≤ `512 * 1024`), `coverRejectsNonImage` (message `Không thể dùng ảnh này làm ảnh bìa`).
  - `PhotoDaysTest` (zone `Asia/Ho_Chi_Minh`, today 2026-12-07): `labelsTodayYesterdayAndDates` (`Hôm nay`, `Hôm qua`, `05/12/2026`), `newestFirstAcrossAndWithinDays`, `midnightBoundary` (00:01 today vs 23:59 yesterday land in different days), `emptyGivesNoDays`.
  - `ProfileModelTest`: `friendModel` (showDetails, `Hủy kết bạn`, message button, `Nhóm chung (2)`), `strangerModelHidesDetails` (showDetails false, `Kết bạn`, no message button), `outgoingDisabled` (`Đã gửi lời mời`, disabled), `incomingAccept` (`Đồng ý`), `selfModel` (no relation button, no shared-groups row), `unsetFieldsShowChuaCapNhat`, `genderAndDateText` (`female` → `Nữ`, `2004-05-17` → `17/05/2004`).
- [ ] **Step 2:** run them; expect failures.
- [ ] **Step 3: Implement** the interfaces above; `ProfileModel` and `PhotoDays` import no JavaFX.
- [ ] **Step 4:** focused tests green, then `mvn -q test` green.
- [ ] **Step 5:** commit `feat: add client profile, album and cover support`.

### Task 4: Profile window, entry points, no TLS text

**Files:**
- Create: `gui/ProfileWindow.java`
- Modify: `gui/MainView.java`, `gui/LoginView.java`, `gui/GroupInfoDialog.java`, `gui/AddFriendDialog.java`, `gui/MessageBubbles.java` (only to make the sender avatar clickable through a callback), `src/main/resources/com/example/securechat/gui/zalo.css` (styles; drop the unused `.tls-badge` and `.sidebar-footer` rules)
- Test: `ProfileModelTest` (Task 3) covers the logic; add `MainViewTest.noTlsTextInViews` (walk the scene graph of a shown `MainView` and a `LoginView`: no `Labeled` text contains `TLS`)

**Interfaces:**
- Consumes: Task 3 `ProfileModel.of`, `PhotoDays.group`, `ChatState.profileInfo/profileStale/sharedGroupCount/removeListener`, `ChatClient.requestProfile/requestFileList/removeFriend/sendFriendRequest/respondFriendRequest`.
- Produces: `ProfileWindow(Window owner, ChatClient client, ChatState state, AvatarImages avatars, MediaCache cache, String me, String username, Consumer<MainView.Work> runner, Consumer<String> openDm, Consumer<String> confirmUnfriend)` with `show()`; `MainView.openProfile(String username)` (package-private) used by every entry point; Task 5 adds owner actions to this window. Until Task 5, my own profile shows one `Chỉnh sửa` button that opens the old `ProfileDialog`, so editing never disappears between commits.

- [ ] **Step 1:** write `MainViewTest.noTlsTextInViews`; run it; it fails on the four TLS texts.
- [ ] **Step 2: Build `ProfileWindow`** (a non-modal `Stage` titled `Thông tin tài khoản`, one per user — opening it again focuses the existing one): cover image or a colour block; avatar overlapping the cover; name and `@username`; buttons row from `ProfileModel` (`Nhắn tin` → `openDm`, closes the window; `Hủy kết bạn` → `confirmUnfriend` (the existing confirm text); `Kết bạn` / `Đồng ý` → the client calls through `runner`); `Thông tin cá nhân` rows; `Nhóm chung (N)`; `Hình ảnh` timeline from `PhotoDays` (thumbnails via `MediaCache`, caption under each, click → large preview like the group media tab, `Chưa có ảnh nào` when empty); a stranger sees `Kết bạn để xem thông tin và hình ảnh` instead of info and photos. On open: `requestProfile`, and `requestFileList(album:user)` when `showDetails`. Listens to `ChatState` while shown (removes the listener on close); when `profileStale` becomes true it requests the profile again (and the album when the user is now a friend).
- [ ] **Step 3: Entry points** all call `MainView.openProfile(username)`: own avatar/name in the sidebar (replaces the old `ProfileDialog` call), the DM header avatar and title, member rows in `GroupInfoDialog`, result rows in `AddFriendDialog`, sender avatars in group bubbles. Group header click keeps opening the group info.
- [ ] **Step 4: Remove TLS text:** `LoginView` caption keeps only `Kết nối bạn bè. Chia sẻ khoảnh khắc.`, the `● TCP / TLS 1.2 & 1.3` label goes; `MainView` loses the sidebar footer `◈  Kết nối được bảo vệ bằng TLS` and the `TLS` header badge (drop their now-unused CSS rules; `.brand-caption` stays, the caption still uses it).
- [ ] **Step 5:** `mvn -q test` and `mvn -q -DskipTests package` green; run the jar against a local server and open a friend's, a stranger's and your own profile once (report what you saw; screenshots are not required).
- [ ] **Step 6:** commit `feat: add the profile window and remove TLS labels`.

### Task 5: Owner actions — edit dialog, post photo, delete photo

**Files:**
- Create: `gui/ProfileEditDialog.java` (replaces `gui/ProfileDialog.java`, which is deleted along with its now-unused code)
- Modify: `gui/ProfileWindow.java`
- Test: new `ProfileEditDialogTest` (JavaFX-free statics only)

**Interfaces:**
- Consumes: Task 3 `ChatClient.updateProfile(6 args)/uploadAvatar/uploadCover/uploadAlbumPhoto/deletePhoto`, `AvatarImages.toAvatarPng/toCoverPng`, `ChatState.profileInfo`.
- Produces: `ProfileEditDialog.Result(String displayName, String birthDate, String gender, String bio, byte[] avatarPng, byte[] coverPng)`; `static void apply(ChatClient client, Result result) throws IOException` (uploads avatar/cover first, then one `updateProfile`, sending `""` for a cleared field and null for an unchanged one); `static String genderCode(String label)` / `static String genderLabel(String code)` (`Nam`↔`male`, `Nữ`↔`female`, `Khác`↔`other`, blank ↔ `""`).

- [ ] **Step 1: Write failing tests** `ProfileEditDialogTest`: `genderMapping`, `unchangedFieldsSendNull` and `clearedFieldsSendEmpty` (build `Result`s against a fake/recording client or a real local server, whichever the existing client tests make simpler).
- [ ] **Step 2:** run; expect failures.
- [ ] **Step 3: Implement.** On my own profile the buttons row is `Chỉnh sửa` and `Đăng ảnh`. `Chỉnh sửa` opens the dialog: display name, `Ngày sinh` (DatePicker, can be cleared, no future dates), `Giới tính` (ComboBox: blank, `Nam`, `Nữ`, `Khác`), `Giới thiệu` (≤ 100 characters), avatar picker (existing behaviour), `Đổi ảnh bìa` picker (uses `toCoverPng`; its error shows `Không thể dùng ảnh này làm ảnh bìa`). `Đăng ảnh`: file chooser (png, jpg, jpeg, gif), then a small dialog with the preview and a `Chú thích` field (≤ 200 characters), then `uploadAlbumPhoto` and `requestFileList(album:me)`. Each photo of my own timeline has a `Xóa ảnh` action → confirm `Bạn có chắc muốn xóa ảnh này?` → `deletePhoto`. All client calls go through `runner`; errors use the existing error popup.
- [ ] **Step 4:** focused tests green, `mvn -q test` and `mvn -q -DskipTests package` green; run the jar: edit all fields, change cover, post a photo with a caption, delete it (report what you saw).
- [ ] **Step 5:** commit `feat: edit the profile and post photos from the profile window`.

### Task 6: Docs

**Files:**
- Modify: `README.md`, `docs/acceptance-zalo.md`
- [ ] **Step 1:** README: GUI section (profile window, how to open it, edit, post/delete photos, no TLS labels in the UI while the transport stays TLS); protocol section (`profile_request` → `profile_info` with the field list and the friends-only rule, `profile_update` new optional fields and the empty-string clear, `profile` now carries `coverFileId`, `file_start.caption`, `file_info.caption`, `album:<user>` access rules, cover kind and limits, `file_delete` → `file_deleted` and its errors); test count from a fresh `mvn -q clean test` (sum of `tests` in `target/surefire-reports/*.xml`).
- [ ] **Step 2:** `docs/acceptance-zalo.md`: rows Profile view (friend / stranger / self), Edit profile, Cover, Album post + delete, Unfriend button, No TLS text — each with GUI status `Chờ kiểm tra thủ công` and the exact steps, written so each row can be done in the GUI in the stated order.
- [ ] **Step 3:** commit `docs: document the profile page and photo albums`.

---

## Manual checks after Task 5 (for the final report)

- M1: Friend's profile shows info, `Nhóm chung (N)`, photos grouped `Hôm nay`/`Hôm qua`/date; click a photo → large view.
- M2: Stranger's profile shows name, avatar, cover, `Kết bạn`, `Nhóm chung (N)` and `Kết bạn để xem thông tin và hình ảnh`.
- M3: `Hủy kết bạn` from the profile window while the DM is open → confirm → DM closes, window switches to the stranger view.
- M4: My profile: `Chỉnh sửa` all fields + cover, `Đăng ảnh` with caption, `Xóa ảnh` with confirm.
- M5: No "TLS" text on the login screen or the main window.

## Out of scope

Everything under the spec's Non-goals.
