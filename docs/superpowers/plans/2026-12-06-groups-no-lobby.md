# Groups Without a Lobby Implementation Plan (experiment)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** On `feat/zalo-social`, make the GUI a normal chat app: no Phòng chung, the three seed accounts start as mutual friends, new accounts befriend people and join groups, and every group gets an info panel (members, owner, add/remove/leave/rename, shared photos/videos and files).

**Architecture:** The server keeps its legacy lobby channel untouched (console client and TC01–TC06 still use it) but the GUI no longer shows or sends to it. Groups gain an owner and membership operations in `GroupStore`; a new `GroupCommands` class handles them on the server and publishes `group_notice` lines into group history. A `file_list_request` returns the stored files of a conversation from `FileStore` metadata. The GUI adds a group info dialog opened from the chat header.

**Tech Stack:** Java 17+, JavaFX, Jackson, JUnit 5, Maven. No new dependencies.

**Spec:** none written — the user delegated the design on 2026-12-06 ("bạn đưa ra option tối ưu và ít bug nhất và lên plan rồi dùng các sub-agent haiku sonnet để hoàn tất công việc"). The **Decisions** section is the design.

## Decisions

1. **Lobby:** removed from the GUI only. `ChatState` never creates a `lobby` conversation and ignores messages whose conversation is `lobby` or null. The server's lobby, `ClientMain` and all server/console tests stay as they are (least risk: the original course test suite is untouched).
2. **Seed friends:** `an`, `binh`, `chi` are made mutual friends at every server start by `ServerMain` (idempotent; only accounts that exist; pending requests between them are resolved). Tests that build `ChatServer` directly get no seeding.
3. **Owner:** the creator owns a new group. Member order is join order (creator first, then invited in the order given, later additions appended). A stored group without `owner` (old `groups.json`) uses its first member.
4. **Permissions:** any member may add members who are **their own** friends; only the owner may remove a member or rename; anyone may leave. When the owner leaves, the next member in join order becomes owner. When the last member leaves, the group is deleted.
5. **Propagation:** after every change the server sends `group_info` (with `owner`) to all current members **and** to a member who was removed or left; a client that is not in `members` drops the group. Mutation plus deliveries run under one dedicated lock owned by `GroupCommands` (never the `GroupStore` monitor: `ChatServer.publish` holds the history lock and then calls `groups.find`, so holding the store monitor while publishing would deadlock) so every member sees changes in the same order. Lock order is always `GroupCommands` lock → history → groups.
6. **Notices:** each change publishes one `group_notice` per event into the group (stored in history, live to members), using display names at event time:
   - `{actor} đã thêm {name1, name2} vào nhóm`
   - `{actor} đã xóa {target} khỏi nhóm`
   - `{user} đã rời nhóm`
   - `{user} trở thành trưởng nhóm`
   - `{actor} đã đổi tên nhóm thành "{name}"`
7. **Shared media/files:** `file_list_request` for a group or DM the user can read returns up to 200 completed files, newest first, as one `file_info` line each, then `file_list_end`. Tab **Ảnh/Video** = kinds `image`, `video`; tab **File** = kinds `file`, `audio`. The GUI shows it for groups only.

## Global Constraints

- Work only in `E:\luyentaphe\LapTrinhMang\Chuong16-zalo-social` on `feat/zalo-social`; never commit to `main`; do not push.
- Every JSON line ≤ `Protocol.MAX_LINE_BYTES` (4096); outgoing lines checked like existing handlers.
- Error codes (exact): existing `INVALID_GROUP`, `NOT_MEMBER`, `NOT_FRIENDS`, `USER_NOT_FOUND`, `UNKNOWN_CONVERSATION`; new `NOT_OWNER`.
- Group name 1–50 characters after trim (same rule as group creation).
- UI strings (exact): `Thông tin nhóm`, `Thành viên`, `Trưởng nhóm`, `Thêm thành viên`, `Xóa khỏi nhóm`, `Đổi tên nhóm`, `Rời nhóm`, `Ảnh/Video`, `File`, `Lưu về máy`, `Chưa có ảnh hoặc video`, `Chưa có file`, `Bạn có chắc muốn rời nhóm này?`, `Chỉ trưởng nhóm mới làm được việc này`, `Chọn một cuộc trò chuyện để bắt đầu`.
- Persistence: temp file + atomic move via `JsonFiles.writeAtomically`, synchronized, rollback in memory on `IOException`.
- No new dependencies; JavaFX only in `gui`; `ChatClient` stays GUI-free; ChatClient calls off the FX thread.
- English code comments and commit messages; `mvn -q test` green after every task.

## Review Focus

- Owner leaves while others are online → next member becomes owner; everyone sees the badge move without re-login (Task 4 `ownerLeavesTransfersOwnership`, Task 7 `ownerChangeUpdatesState`).
- Removed member → group disappears from their sidebar at once; their history and file-list requests for it get `NOT_MEMBER` (Task 4 `removedMemberLosesAccess`, Task 7 `groupInfoWithoutMeRemovesGroup`).
- Two members change the same group at the same time → all members end with the same member list and owner (Task 4 `concurrentAddsConverge`).
- Old `groups.json` without `owner` → loads, first member is owner (Task 2 `legacyGroupWithoutOwnerUsesFirstMember`).
- Adding members until `group_info` would exceed 4096 bytes → `INVALID_GROUP`, nothing changes (Task 4 `addBeyondLineLimitRejected`).

---

### Task 1: Seed friends for the three default accounts

**Files:**
- Modify: `src/main/java/com/example/securechat/server/FriendStore.java`, `src/main/java/com/example/securechat/server/ChatServer.java`, `src/main/java/com/example/securechat/server/ServerMain.java`
- Test: `src/test/java/com/example/securechat/server/FriendStoreTest.java`, `src/test/java/com/example/securechat/server/ChatServerFriendTest.java`

**Interfaces:**
- Produces: `FriendStore.synchronized boolean makeFriends(String a, String b) throws IOException` (true if it changed anything; removes pending requests between them; `a.equals(b)` → `IllegalArgumentException`); `ChatServer.void seedFriends(List<String> usernames) throws IOException` (every pair of existing usernames becomes friends; unknown names skipped); `ServerMain` calls `server.seedFriends(List.of("an", "binh", "chi"))` before `start()`.

- [ ] **Step 1: Failing tests:** `makeFriendsIsIdempotent` (second call returns false), `makeFriendsClearsPendingRequest` (after `request("an","binh")`, `makeFriends` → `relation("binh","an") == FRIENDS`, reload keeps it), `makeFriendsRejectsSelf`; in `ChatServerFriendTest`: `seedFriendsMakesDefaultAccountsFriends` (call `seedFriends(List.of("an","binh","chi","ghost"))` on the test server, log in `an` → exactly two `friend` lines with relation `friends` (for `binh` and `chi`) before `friend_list_end`; `ghost` ignored; calling `seedFriends` twice changes nothing).
- [ ] **Step 2:** `mvn -q test -Dtest=FriendStoreTest,ChatServerFriendTest` → FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: make the three default accounts friends at server start`.

### Task 2: `GroupStore` owner and membership operations

**Files:**
- Modify: `src/main/java/com/example/securechat/server/GroupStore.java`, `src/main/java/com/example/securechat/server/ClientHandler.java` (only the `create` call in `handleGroupCreate`: creator first, invited distinct in given order)
- Test: `src/test/java/com/example/securechat/server/GroupStoreTest.java`

**Interfaces:**
- Produces:
  - `record Group(String id, String name, List<String> members, String owner)` — compact constructor copies members; `owner` null or not a member → first member (or null when empty).
  - `synchronized Group create(String name, String owner, List<String> invited) throws IOException` (members = owner + invited, distinct, order kept; `IllegalArgumentException` for blank/over-50 name or no invited member)
  - `synchronized Group addMembers(String id, List<String> usernames) throws IOException` (appends new ones; `IllegalArgumentException` when none is new or group unknown)
  - `synchronized Optional<Group> removeMember(String id, String username) throws IOException` (owner removed → next member owns; empty Optional when the group became empty and was deleted)
  - `synchronized Group rename(String id, String name) throws IOException`
  - existing `find`, `groupsOf` unchanged. Writes use `JsonFiles.writeAtomically`; on failure the in-memory map is restored.

- [ ] **Step 1: Failing tests:** `createKeepsCreatorFirstAndOwns`, `addMembersAppendsInOrder`, `addOnlyExistingMembersRejected`, `removeOwnerTransfersToNextMember`, `removeLastMemberDeletesGroup`, `renameValidatesName` (blank and 51 chars rejected), `changesSurviveReload`, `legacyGroupWithoutOwnerUsesFirstMember` (write `[{"id":"group:<uuid>","name":"Cũ","members":["binh","an"]}]` then load → owner `binh`). Update existing tests that expected sorted members.
- [ ] **Step 2:** `mvn -q test -Dtest=GroupStoreTest` → FAIL.
- [ ] **Step 3:** Implement; update `handleGroupCreate` to `create(name, session.username(), invited)`.
- [ ] **Step 4:** `mvn -q test` → PASS (fix expectations in `ChatServerConversationTest` only where they asserted sorted member order).
- [ ] **Step 5:** Commit `feat: add group owner and membership operations to GroupStore`.

### Task 3: Protocol messages

**Files:**
- Modify: `src/main/java/com/example/securechat/model/MessageType.java`, `src/main/java/com/example/securechat/model/ChatMessage.java`
- Test: `src/test/java/com/example/securechat/model/ChatMessageExtTest.java`

**Interfaces:**
- Produces (new field `owner` on `ChatMessage`; others reuse `to`, `members`, `groupName`, `content`, `timestamp`, `fileId`, `fileName`, `mime`, `size`, `kind`, `from`):
  - `groupInfo(String groupId, String name, List<String> members, String owner)` replaces the 3-argument factory (update all callers)
  - `GROUP_ADD("group_add")`: `groupAdd(String groupId, List<String> usernames)`
  - `GROUP_REMOVE("group_remove")`: `groupRemove(String groupId, String username)` (username in `members` as a one-element list)
  - `GROUP_LEAVE("group_leave")`: `groupLeave(String groupId)`
  - `GROUP_RENAME("group_rename")`: `groupRename(String groupId, String name)`
  - `GROUP_NOTICE("group_notice")`: `groupNotice(String groupId, String content)` (server sets `timestamp` when publishing)
  - `FILE_LIST_REQUEST("file_list_request")`: `fileListRequest(String conversationId)`
  - `FILE_INFO("file_info")`: `fileInfo(String conversationId, String fileId, String fileName, String mime, long size, String kind, String uploader, long timestamp)` (uploader in `from`)
  - `FILE_LIST_END("file_list_end")`: `fileListEnd(String conversationId)`
- [ ] **Step 1:** Failing JSON round-trip tests for each factory, asserting the wire `type` strings and field values above; a `group_info` with 20 members of 20-char usernames and a 50-char name fits 4096 bytes.
- [ ] **Step 2–4:** run → FAIL, implement, `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: add group management and file list protocol messages`.

### Task 4: Server group commands and notices

**Files:**
- Create: `src/main/java/com/example/securechat/server/GroupCommands.java` (package-private; handlers for add/remove/leave/rename and notice publishing)
- Modify: `src/main/java/com/example/securechat/server/ClientHandler.java` (dispatch the four types to `GroupCommands`; every `group_info` sent at login/create includes `owner`), `src/main/java/com/example/securechat/server/ChatServer.java` (a helper to send a line to one user if needed)
- Test: create `src/test/java/com/example/securechat/server/ChatServerGroupTest.java`

**Interfaces:**
- Consumes: Task 2 store, Task 3 messages, `ChatServer.publish(ChatMessage)` (stores in history and delivers to members), `ProfileStore.get(u).displayName()`.
- Produces behaviour per Decisions 4–6. Checks in this order: unknown group → `UNKNOWN_CONVERSATION`; actor not a member → `NOT_MEMBER`; owner-only action by non-owner → `NOT_OWNER`; add: unknown user → `USER_NOT_FOUND`, not the actor's friend → `NOT_FRIENDS`, nobody new or resulting `group_info` over 4096 bytes → `INVALID_GROUP`; remove: target not a member or target is the owner → `INVALID_GROUP`; rename: invalid name → `INVALID_GROUP`.
- [ ] **Step 1: Failing tests** (use `befriend` from `ServerFeatureTestSupport`): `ownerSeenInGroupInfo`, `memberAddsOwnFriend`, `addNonFriendRejected`, `nonOwnerCannotRemoveOrRename` (`NOT_OWNER`), `removedMemberLosesAccess` (removed user gets `group_info` without them, then `history_request` → `NOT_MEMBER`), `ownerLeavesTransfersOwnership` (notices `… đã rời nhóm` and `… trở thành trưởng nhóm` reach remaining members), `lastMemberLeavesDeletesGroup`, `renameNotifiesMembers`, `noticesStoredInHistory`, `concurrentAddsConverge` (two members add different friends simultaneously; the final `group_info` each member receives is identical), `addBeyondLineLimitRejected`.
- [ ] **Step 2:** `mvn -q test -Dtest=ChatServerGroupTest` → FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: let members manage groups with owner rules and notices`.

### Task 5: Server shared-file list

**Files:**
- Modify: `src/main/java/com/example/securechat/server/FileStore.java`, `src/main/java/com/example/securechat/server/ClientHandler.java`
- Test: `src/test/java/com/example/securechat/server/FileStoreTest.java`, `src/test/java/com/example/securechat/server/ChatServerFileTest.java`

**Interfaces:**
- Produces: `record StoredFile(FileMeta meta, long uploadedAt)` in `FileStore`; `synchronized List<StoredFile> list(String conversationId, int limit) throws IOException` (completed files only, newest first by the stored file's last-modified time). Handler: `file_list_request` with `to` a group or DM → `canAccess` else `NOT_MEMBER`; `lobby`, `avatar:` or anything else → `UNKNOWN_CONVERSATION`; replies `file_info` × n (limit 200) then `file_list_end`.
- [ ] **Step 1: Failing tests:** `listReturnsOnlyThatConversationNewestFirst`, `listSkipsIncompleteUploads`; `fileListForGroupMember`, `fileListDeniedForNonMember`, `fileListRejectsLobbyAndAvatar`.
- [ ] **Step 2–4:** run → FAIL, implement, `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: list shared files of a conversation`.

### Task 6: `ChatClient` API

**Files:**
- Modify: `src/main/java/com/example/securechat/client/ChatClient.java`
- Test: `src/test/java/com/example/securechat/client/ChatClientExtTest.java`

**Interfaces:**
- Produces thin one-line senders: `void addGroupMembers(String groupId, List<String> usernames) throws IOException`, `void removeGroupMember(String groupId, String username) throws IOException`, `void leaveGroup(String groupId) throws IOException`, `void renameGroup(String groupId, String name) throws IOException`, `void requestFileList(String conversationId) throws IOException`.
- [ ] **Step 1: Failing test** against a real test server: create a group of three befriended clients, `addGroupMembers` → all receive `group_info`; upload an image into the group, `requestFileList` → one `file_info` then `file_list_end`; `leaveGroup` → leaver receives `group_info` without itself.
- [ ] **Step 2–4:** run → FAIL, implement, `mvn -q test` → PASS.
- [ ] **Step 5:** Commit `feat: add group management and file list calls to ChatClient`.

### Task 7: GUI state without lobby

**Files:**
- Modify: `src/main/java/com/example/securechat/gui/ChatState.java`
- Test: `src/test/java/com/example/securechat/gui/ChatStateTest.java`

**Interfaces:**
- Produces: no `lobby` conversation; `opened()` starts `null`; messages whose conversation is `lobby`/null ignored; `Optional<String> groupOwner(String groupId)`; `group_info` whose `members` lacks me removes the conversation, its messages and unread (and clears `opened` if it was open); `group_notice` stored as an `Entry` (mine = false) in the group's messages, no unread for history; `record SharedFile(String fileId, String fileName, String mime, long size, String kind, String uploader, long timestamp)`; `List<SharedFile> sharedFiles(String conversationId)` replaced per request cycle on `file_list_end`.
- [ ] **Step 1: Failing tests:** `noLobbyConversation`, `lobbyMessagesIgnored`, `ownerChangeUpdatesState`, `groupInfoWithoutMeRemovesGroup`, `groupNoticeStoredAsEntry`, `sharedFilesReplacedPerRequest`. Rewrite existing tests that expected a lobby.
- [ ] **Step 2–4:** run → FAIL, implement, `mvn -q test` → PASS (fix compile-only breakage in `MainView` minimally; full view work is Task 8).
- [ ] **Step 5:** Commit `feat: drop the lobby from the GUI state and track group owners and files`.

### Task 8: GUI group info and no-lobby screen

**Files:**
- Create: `src/main/java/com/example/securechat/gui/GroupInfoDialog.java`
- Modify: `src/main/java/com/example/securechat/gui/MainView.java` (no lobby default; placeholder `Chọn một cuộc trò chuyện để bắt đầu` with composer disabled when nothing is open; header ⓘ button with tooltip `Thông tin nhóm`, shown for groups; `NOT_OWNER` error → `Chỉ trưởng nhóm mới làm được việc này`), `src/main/java/com/example/securechat/gui/MessageBubbles.java` (`group_notice` rendered as a centred muted line), `src/main/resources/com/example/securechat/gui/zalo.css`
- Test: `src/test/java/com/example/securechat/gui/GroupInfoDialogTest.java` (pure helpers only)

**Interfaces:**
- Consumes: Task 6 client calls, Task 7 state, existing `Avatars`, `AvatarImages`, `MediaCache`, `MediaBubbles` save flow.
- Produces: `GroupInfoDialog(Window owner, ChatClient client, ChatState state, AvatarImages avatars, MediaCache cache, String groupId)` plus MainView's existing background-run helper (as `AddFriendDialog` receives it), with: members list (avatar, display name, `@username`, `Trưởng nhóm` badge; `Xóa khỏi nhóm` per member only for the owner and not on themselves); `Thêm thành viên` picking from `friends()` not already members; `Đổi tên nhóm` only for the owner; `Rời nhóm` with confirm `Bạn có chắc muốn rời nhóm này?`; tabs `Ảnh/Video` (thumbnail grid, click to view) and `File` (name, size, sender display name, date, `Lưu về máy`), empty texts `Chưa có ảnh hoặc video` / `Chưa có file`; sends `requestFileList` when opened. Pure helpers `static List<ChatState.SharedFile> media(List<ChatState.SharedFile>)` and `static List<ChatState.SharedFile> documents(List<ChatState.SharedFile>)` split by kind per Decision 7; `static String formatSize(long bytes)` (`512 B`, `1.5 KB`, `2.0 MB`).
- [ ] **Step 1:** Failing `GroupInfoDialogTest` for `media`, `documents`, `formatSize`.
- [ ] **Step 2–4:** run → FAIL, implement views, `mvn -q test` and `mvn -q -DskipTests package` → PASS.
- [ ] **Step 5:** Manual GUI check (human): see Task 9 docs.
- [ ] **Step 6:** Commit `feat: add group info panel and remove the lobby from the GUI`.

### Task 9: Docs

**Files:**
- Modify: `README.md` (section "Kết bạn, tìm kiếm và hồ sơ": GUI has no Phòng chung; `an`/`binh`/`chi` start as friends; group info features and owner rules; console client and TC01–TC06 still use the server's lobby channel; test count from a fresh run), `docs/acceptance-zalo.md` (rows Group info / Owner / Shared files with GUI `Chờ kiểm tra thủ công`; seed-friends note replaces "start with no friends")
- [ ] **Step 1:** update docs. **Step 2:** Commit `docs: document groups without a lobby`.

---

## Out of scope

Deleting a group as owner, group avatars, mute/pin, invite links, admin roles beyond one owner, DM info panel, removing the server's lobby channel, unfriend/block.
