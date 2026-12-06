# Zalo-style Friends and Profiles Implementation Plan (experiment)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** On branch `feat/zalo-social` only, turn the chat into a "normal chat app": users find each other by ID (username) or by display name, send/accept friend requests, chat privately only with friends, and set a profile (display name + avatar image).

**Architecture:** Two new server stores (`ProfileStore`, `FriendStore`) persisted as JSON under `data/` like `GroupStore`. New protocol messages for search, friend requests and profiles; friendship becomes the access rule for direct messages and group membership. Avatars reuse the existing TLS chunked file transfer with a new `avatar:<username>` conversation id that every signed-in user may read and only the owner may write. The GUI stops creating a DM for every account and instead lists friends, incoming requests, an "Add friend" dialog and a profile dialog.

**Tech Stack:** Java 17+, JavaFX, Jackson (already used), JUnit 5, Maven. No new dependencies.

**Spec:** none written — the user delegated the design ("main stays as is, this branch is my experiment, write the plan on it", 2026-12-06). The **Decisions** section below is the design; executors treat it as the spec. `main` is never modified by this plan.

## Decisions (controller's calls, user may override)

1. **ID = username.** No new numeric ID. Search "by ID" is an exact, case-insensitive username match; shown in the UI as `@username`.
2. **Display name:** 1–30 characters after trim, no control characters; default = username. Search "by name" is a case- and accent-insensitive *contains* match on display name (`Normalizer` NFD, strip combining marks, `đ/Đ → d`). Results: max 10, self excluded, friends first, then by display name.
3. **Friend flow (Zalo-like):** request → accept/decline. States per pair: none, outgoing, incoming, friends. Requesting someone who already requested you = accept. Duplicate request is a no-op. Unfriend, block and request cancel are **non-goals** for this experiment.
4. **What friendship gates:** sending in a DM requires friendship (`NOT_FRIENDS`); reading old DM history between existing members stays allowed. Group creation: every invited member must be a friend of the creator (`NOT_FRIENDS`). **Unchanged:** Phòng chung (lobby) for everyone, presence broadcast to everyone, file rules per conversation.
5. **Avatar:** client crops/scales to a 128×128 PNG before upload (GUI side), uploads to conversation `avatar:<me>` with kind `avatar`, max 256 KB; then sends `profile_update` with that `fileId`. Letter avatar remains the fallback.
6. **Delivery:** relationship and profile data travel one entry per line (`friend` / `profile` messages, like `group_info`), so no line exceeds 4096 bytes regardless of friend count. On login the server sends the user's own profile, then one `friend` per relationship, then `friend_list_end`.
7. **Seed accounts:** `an`, `binh`, `chi` start with no friends; there is no migration of existing DMs into friendships.

## Global Constraints

- Work only in worktree `E:\luyentaphe\LapTrinhMang\Chuong16-zalo-social` on branch `feat/zalo-social`; never commit to `main`.
- Every JSON line ≤ `Protocol.MAX_LINE_BYTES` (4096); server checks outgoing lines like existing handlers do.
- Error codes (exact): `NOT_FRIENDS`, `USER_NOT_FOUND`, `INVALID_PROFILE`, `INVALID_QUERY`, `AVATAR_TOO_LARGE`.
- UI strings (exact, Vietnamese): `Thêm bạn`, `Tìm theo ID hoặc tên`, `Kết bạn`, `Đã gửi lời mời`, `Bạn bè`, `Lời mời kết bạn`, `Đồng ý`, `Từ chối`, `Hồ sơ của tôi`, `Tên hiển thị`, `Đổi ảnh đại diện`, `Lưu`, `Hai bạn chưa là bạn bè`.
- Persistence: write temp file + atomic move, synchronized, same pattern as `GroupStore` / `UserStore`.
- No new dependencies; JavaFX only on the GUI side; `ChatClient` stays GUI-free.
- English code comments and commit messages; `mvn -q test` green after every task. Existing tests that DM between non-friends are updated to befriend first (that is expected, not a regression).

## Review Focus

- Two users send each other a request at the same moment → they end as friends exactly once, no duplicate `friend` lines.
- A friend request to a user who is offline → delivered on their next login as `incoming`.
- Vietnamese search: `binh` finds display name `Bình`, `duc` finds `Đức`; an empty or 31-char query → `INVALID_QUERY`.
- Avatar of a non-friend shown in search results → downloadable (`avatar:` read ACL), but uploading to someone else's `avatar:` → `NOT_MEMBER`.
- Display name changed while friends are online → their sidebar and message bubbles update without re-login.

---

### Task 1: `ProfileStore` and `FriendStore`

**Files:**
- Create: `src/main/java/com/example/securechat/server/ProfileStore.java`, `src/main/java/com/example/securechat/server/FriendStore.java`
- Test: `src/test/java/com/example/securechat/server/ProfileStoreTest.java`, `src/test/java/com/example/securechat/server/FriendStoreTest.java`

**Interfaces:**
- Produces:
  - `record Profile(String username, String displayName, String avatarFileId)` (nested in `ProfileStore`; `avatarFileId` nullable)
  - `ProfileStore(Path file) throws IOException`; `synchronized Profile get(String username)` (default profile when absent); `synchronized Profile update(String username, String displayName, String avatarFileId) throws IOException` (throws `IllegalArgumentException` on invalid name); `static String normalizeDisplayName(String)`; `static String searchKey(String)` (lower-case, accents stripped, `đ→d`)
  - `enum Relation { NONE, OUTGOING, INCOMING, FRIENDS }` (in `FriendStore`)
  - `FriendStore(Path file) throws IOException`; `synchronized Relation relation(String me, String other)`; `synchronized Relation request(String from, String to) throws IOException` (returns resulting relation from `from`'s view: `OUTGOING` or `FRIENDS`); `synchronized boolean respond(String me, String requester, boolean accept) throws IOException` (false when no such incoming request); `synchronized Map<String, Relation> relationsOf(String me)`; `synchronized boolean areFriends(String a, String b)`
  - Files: `data/profiles.json`, `data/friends.json`.

- [ ] **Step 1: Failing tests:** `defaultProfileUsesUsername`, `updatePersistsAcrossReload`, `rejectsBlankOrTooLongOrControlCharName` (31 chars, `"a\u0007"`), `searchKeyStripsVietnameseAccents` (`"Đức Bình"` → `"duc binh"`); `requestThenAcceptMakesFriends`, `crossRequestBecomesFriends`, `duplicateRequestIsNoOp`, `declineRemovesRequest`, `relationsSurviveReload`, `selfRequestRejected` (`IllegalArgumentException`), `concurrentCrossRequestsEndAsOneFriendship` (two threads, 100 rounds on fresh stores).
- [ ] **Step 2:** `mvn -q test -Dtest=ProfileStoreTest,FriendStoreTest` → FAIL (classes missing).
- [ ] **Step 3:** Implement with Jackson + atomic write as in `GroupStore`; store friendships as sorted pairs and requests as `from→to`.
- [ ] **Step 4:** focused tests then `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: add profile and friend stores`.

### Task 2: Protocol messages

**Files:**
- Modify: `src/main/java/com/example/securechat/model/MessageType.java`, `src/main/java/com/example/securechat/model/ChatMessage.java`, `src/main/java/com/example/securechat/model/ConversationIds.java`
- Test: `src/test/java/com/example/securechat/model/ChatMessageExtTest.java`, `src/test/java/com/example/securechat/model/ConversationIdsTest.java`

**Interfaces:**
- Produces wire types and factories (fields reuse existing ones where possible; new fields: `displayName`, `avatarFileId`, `relation`, `query`, `accept`):
  - `USER_SEARCH("user_search")`: `ChatMessage.userSearch(String query)`
  - `SEARCH_RESULT("search_result")`: one line per hit `ChatMessage.searchResult(String username, String displayName, String avatarFileId, String relation)`, then `SEARCH_END("search_end")` `ChatMessage.searchEnd(String query)`
  - `FRIEND_REQUEST("friend_request")`: `ChatMessage.friendRequest(String to)`
  - `FRIEND_RESPONSE("friend_response")`: `ChatMessage.friendResponse(String requester, boolean accept)`
  - `FRIEND("friend")`: `ChatMessage.friend(String username, String displayName, String avatarFileId, String relation)`; relation values exactly `none|outgoing|incoming|friends`
  - `FRIEND_LIST_END("friend_list_end")`: `ChatMessage.friendListEnd()`
  - `PROFILE_UPDATE("profile_update")`: `ChatMessage.profileUpdate(String displayName, String avatarFileId)`
  - `PROFILE("profile")`: `ChatMessage.profile(String username, String displayName, String avatarFileId)`
  - `ConversationIds.avatar(String username)` → `"avatar:" + normalized`; `isAvatar(String id)`; `avatarOwner(String id)`
- [ ] **Step 1: Failing tests:** JSON round-trip for each factory (field names exactly as above); `avatarIdsRoundTrip`, `avatarIdRejectsInvalidUsername`; a `friend` line with a 30-char display name and a 64-char file id fits 4096 bytes.
- [ ] **Step 2:** run the two test classes → FAIL.
- [ ] **Step 3:** implement.
- [ ] **Step 4:** focused tests then `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: add friend, search and profile protocol messages`.

### Task 3: Server — search, friend requests, friendship rules

**Files:**
- Modify: `src/main/java/com/example/securechat/server/ChatServer.java` (create stores next to `groups`; `canAccess`/`conversationError`), `src/main/java/com/example/securechat/server/ClientHandler.java` (`handleAuthenticated` switch, `handleChat`, `handleGroupCreate`, post-login sequence), `src/main/java/com/example/securechat/server/UserStore.java` (only if a lookup helper is needed)
- Test: create `src/test/java/com/example/securechat/server/ChatServerFriendTest.java`; update `ChatServerConversationTest`, `ChatServerChatTest`, `ChatServerFileTest` where they DM or group non-friends (befriend in setup via one new helper in `ServerFeatureTestSupport`: `void befriend(RawTlsClient a, String userA, RawTlsClient b, String userB) throws IOException` — `a` sends `friend_request` to `userB`, `b` sends `friend_response(userA, true)`, then `await` a `friend` line with relation `friends` on both; use it everywhere)

**Interfaces:**
- Consumes: Task 1 stores, Task 2 messages.
- Produces server behaviour:
  - After login/register success: `profile` (own), one `friend` per relationship (with the other user's profile), `friend_list_end` — before the existing `user_list`/`group_info`.
  - `user_search`: query trimmed 1–30 chars else `INVALID_QUERY`; results per Decision 2 as `search_result` lines + `search_end`.
  - `friend_request`: unknown user → `USER_NOT_FOUND`; self → `INVALID_QUERY`; sends `friend` (outgoing or friends) to requester and `friend` (incoming or friends) to target if online.
  - `friend_response`: on accept both online sides get `friend` with `friends`; on decline the requester gets `friend` with `none`.
  - DM send to a non-friend → `NOT_FRIENDS`; group create with a non-friend member → `NOT_FRIENDS`; DM history read unchanged.
- [ ] **Step 1: Failing tests** in `ChatServerFriendTest`: `loginReceivesOwnProfileAndFriendListEnd`, `searchByExactIdAndByAccentlessName`, `searchRejectsEmptyAndTooLongQuery`, `requestDeliveredLiveAndOnNextLogin`, `acceptNotifiesBothSides`, `crossRequestsBecomeFriendsOnce`, `dmToNonFriendRejected` (`NOT_FRIENDS`), `dmToFriendDelivered`, `groupWithNonFriendRejected`, `lobbyStillOpenToEveryone`.
- [ ] **Step 2:** `mvn -q test -Dtest=ChatServerFriendTest` → FAIL.
- [ ] **Step 3:** implement; update the existing DM/group tests to befriend first.
- [ ] **Step 4:** `mvn -q test` → PASS (all previously passing tests still pass after the befriend setup).
- [ ] **Step 5:** Commit `feat: gate direct messages on friendship and add friend requests`.

### Task 4: Server — profiles and avatar upload

**Files:**
- Modify: `src/main/java/com/example/securechat/server/ChatServer.java` (`canAccess`: `avatar:<u>` readable by any authenticated user; `conversationError` for uploads: only owner), `src/main/java/com/example/securechat/server/FileTransfers.java` (`avatar` kind allowed only for `avatar:` conversations, size ≤ 256 KB → `AVATAR_TOO_LARGE`; no chat announcement for avatar uploads), `src/main/java/com/example/securechat/server/ClientHandler.java` (`profile_update`)
- Test: `src/test/java/com/example/securechat/server/ChatServerProfileTest.java`

**Interfaces:**
- Consumes: Tasks 1–3.
- Produces: `profile_update` validates display name (`INVALID_PROFILE`) and, if `avatarFileId` is set, that the file exists and was uploaded by the sender to `avatar:<sender>` (`INVALID_PROFILE` otherwise); on success sends `profile` to the sender and to every online friend.
- [ ] **Step 1: Failing tests:** `updateDisplayNameNotifiesOnlineFriends`, `invalidDisplayNameRejected`, `avatarUploadThenProfileUpdate`, `avatarReadableByNonFriend`, `cannotUploadToSomeoneElsesAvatar` (`NOT_MEMBER`), `avatarOver256KbRejected` (`AVATAR_TOO_LARGE`), `profileUpdateWithForeignFileRejected`.
- [ ] **Step 2:** run → FAIL.
- [ ] **Step 3:** implement.
- [ ] **Step 4:** `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: add profile updates and avatar uploads`.

### Task 5: `ChatClient` API

**Files:**
- Modify: `src/main/java/com/example/securechat/client/ChatClient.java`
- Test: `src/test/java/com/example/securechat/client/ChatClientExtTest.java`

**Interfaces:**
- Produces: `void searchUsers(String query) throws IOException`; `void sendFriendRequest(String username) throws IOException`; `void respondFriendRequest(String requester, boolean accept) throws IOException`; `String uploadAvatar(Path png) throws IOException` (uses existing `uploadFile` with conversation `ConversationIds.avatar(me)` and kind `avatar`, returns fileId); `void updateProfile(String displayName, String avatarFileId) throws IOException`.
- [ ] **Step 1: Failing tests** against a real test server: search returns `search_result` lines then `search_end`; request/accept round trip between two clients; `uploadAvatar` + `updateProfile` → friend receives `profile` with the new `avatarFileId` and can `download` it.
- [ ] **Step 2–4:** run → FAIL, implement, `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: add friend, search and profile calls to ChatClient`.

### Task 6: GUI state — friends instead of everyone

**Files:**
- Modify: `src/main/java/com/example/securechat/gui/ChatState.java`, `src/main/java/com/example/securechat/gui/Avatars.java`
- Test: `src/test/java/com/example/securechat/gui/ChatStateTest.java`

**Interfaces:**
- Produces in `ChatState`: `record Person(String username, String displayName, String avatarFileId, String relation)`; `Optional<Person> person(String username)`; `List<Person> incomingRequests()`; `List<Person> friends()`; `String displayName(String username)` (falls back to username); `List<Person> searchResults()` (replaced on each `search_end` cycle). `USER_LIST` no longer creates DMs; DMs come from `friend` with relation `friends` and from received DM messages/history.
- Produces in `Avatars`: `static StackPane of(String username, String displayName, Image photo, double size)` — photo when non-null, otherwise the existing letter circle using the display name.
- [ ] **Step 1: Failing tests:** `userListDoesNotCreateDms`, `friendCreatesDm`, `incomingRequestListedThenRemovedOnAccept`, `profileUpdatesDisplayName`, `searchResultsReplacedPerQuery`, `displayNameFallsBackToUsername`.
- [ ] **Step 2–4:** run → FAIL, implement, `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: drive the sidebar from friends and profiles`.

### Task 7: GUI views — add friend, requests, profile

**Files:**
- Create: `src/main/java/com/example/securechat/gui/AddFriendDialog.java`, `src/main/java/com/example/securechat/gui/ProfileDialog.java`, `src/main/java/com/example/securechat/gui/AvatarImages.java` (crop/scale any image to 128×128 PNG bytes; load avatar images via `MediaCache`)
- Modify: `src/main/java/com/example/securechat/gui/MainView.java` (profile header clickable → `ProfileDialog`; `Thêm bạn` button; `Lời mời kết bạn` section above conversations with `Đồng ý` / `Từ chối`; DM composer disabled with `Hai bạn chưa là bạn bè` when not friends; display names + avatars in header), `src/main/java/com/example/securechat/gui/ConversationCell.java`, `src/main/java/com/example/securechat/gui/MessageBubbles.java` (sender display name + avatar), `src/main/java/com/example/securechat/gui/CreateGroupDialog.java` (friends only), `src/main/resources/com/example/securechat/gui/zalo.css`
- Test: `src/test/java/com/example/securechat/gui/AvatarImagesTest.java` (headless: 640×480 JPEG → 128×128 PNG, centre-cropped; non-image bytes → `IOException`); `AddFriendDialog` result-row button text per relation (`Kết bạn` / `Đã gửi lời mời` / `Bạn bè` / `Đồng ý`) as a pure helper `static String actionLabel(String relation)` tested in `ChatStateTest` or its own test.

Sidebar target layout:
```
[avatar] Tên hiển thị        [Thêm bạn] [＋]
         @username · Đang hoạt động
LỜI MỜI KẾT BẠN (n)        ← only when n > 0
  [av] Bình  @binh   [Đồng ý] [Từ chối]
TIN NHẮN
  Phòng chung
  [av] Bình (friend DM)
  Nhóm ...
```
- [ ] **Step 1:** failing `AvatarImagesTest` and `actionLabel` tests.
- [ ] **Step 2–4:** run → FAIL, implement views, `mvn -q test` → PASS.
- [ ] **Step 5:** Manual GUI check (human): two accounts — search by `@binh` and by `bình`, send request, accept, DM works; before accepting, DM shows `Hai bạn chưa là bạn bè`; change display name and avatar, other side updates live; restart server, everything persists.
- [ ] **Step 6:** Commit `feat: add friend search, requests and profile screens`.

### Task 8: Docs

**Files:**
- Modify: `README.md` (experiment section: friends, search, profile; note that this branch differs from `main`), `docs/acceptance-zalo.md` (rows Friend / Search / Profile marked `Chờ kiểm tra thủ công`; note P2P now requires friendship on this branch)
- [ ] **Step 1:** update docs. **Step 2:** Commit `docs: document friends and profiles experiment`.

---

## Out of scope

Unfriend, block, cancel request, friend suggestions, profile bio/cover, presence visible only to friends, migrating old DMs into friendships, merging this branch into `main`.
