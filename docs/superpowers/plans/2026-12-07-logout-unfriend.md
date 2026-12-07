# Logout and Unfriend Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a GUI logout that returns to the login screen, and let users remove a friend.

**Architecture:** Logout reuses the existing `disconnect` path (`ChatClient.close()`); `ChatApp` swaps the main view for a fresh login view and ignores callbacks of the old connection. Unfriend adds one client→server line type `friend_remove`; the server removes the friendship under the friend store monitor and sends `friend` (relation `none`) to both users, so the existing `NOT_FRIENDS` checks block DMs from then on. The GUI removes the DM from the sidebar, like a dropped group.

**Tech Stack:** Java 17, JavaFX 21, Jackson JSON lines over TLS, Maven, JUnit 5.

**Spec:** the user's request (2026-12-07): add a logout button and unfriend, required by `docs/Huong_dan_bao_cao_Lap_trinh_mang_1.docx` (2.4 "Đăng nhập, đăng xuất", "Quản lý danh sách người dùng").

## Decisions

1. **Logout entry:** a text button `Đăng xuất` at the bottom of the sidebar (below the conversation list). Click → confirm `Bạn có chắc muốn đăng xuất?` → `ChatApp` disposes the `MainView`, closes the client in the background (sends `disconnect`), and shows a new `LoginView` built from the same `ClientConfig` in the same window. Receive/connection-lost callbacks of the old client are ignored once its view is no longer current. Other users see the user go offline through the existing server path.
2. **Unfriend protocol:** `friend_remove` with `to` = username. Server checks in this order: unknown user → `USER_NOT_FOUND`; self → `INVALID_QUERY`; not friends → `NOT_FRIENDS`. Otherwise, under `synchronized (server.friends())`, `FriendStore.unfriend(me, target)` removes the pair (atomic write, rollback in memory on `IOException`), then `friend` with relation `none` goes to both users (`server.sendToUser`). Only `FRIENDS` pairs are affected (pending requests are not cancelled by this). Groups do not change. DM history stays on the server. Either user may send a new friend request afterwards.
3. **Client state:** when a `friend` line changes a known user's relation from `friends` to anything else, `ChatState` removes that DM conversation (messages, seen keys, unread; `opened` cleared if it was open), the same way `dropGroup` does. A `MESSAGE` for a DM no longer auto-adds the conversation when the peer is known and their relation is not `friends` (an unknown peer keeps today's behaviour, so lines that arrive before the friend list at login are not lost).
4. **Unfriend entry:** right-click (context menu) on a DM in the sidebar → `Hủy kết bạn` → confirm `Bạn có chắc muốn hủy kết bạn với {name}?` (`{name}` = display name) → `client.removeFriend(username)` off the FX thread. Groups have no such menu item.
5. **Sample friends once per data directory:** `ServerMain` seeds `an`, `binh`, `chi` only when `<data>/friends-seeded` does not exist, then creates that marker. A data directory without the marker (including existing ones) is seeded once more, then never again, so unfriending sample accounts survives a restart.

## Global Constraints

- Work only in `E:\luyentaphe\LapTrinhMang\Chuong16-zalo-social` on `feat/zalo-social`; never commit to `main`; do not push.
- Every JSON line ≤ `Protocol.MAX_LINE_BYTES` (4096).
- Error codes (exact, all existing): `USER_NOT_FOUND`, `INVALID_QUERY`, `NOT_FRIENDS`.
- UI strings (exact): `Đăng xuất`, `Bạn có chắc muốn đăng xuất?`, `Hủy kết bạn`, `Bạn có chắc muốn hủy kết bạn với {name}?`.
- Persistence: temp file + atomic move via `JsonFiles.writeAtomically`, synchronized, rollback on `IOException`.
- Lock order unchanged: GroupCommands lock → history → groups; GroupCommands lock → friends monitor; never take the GroupCommands lock while holding the friends monitor.
- No new dependencies; JavaFX only in `gui`; `ChatClient` stays GUI-free; `ChatClient` calls off the FX thread.
- English code comments and commit messages; `mvn -q test` green after every task.

## Review Focus

- Unfriend while that DM is open → chat pane returns to `Chọn một cuộc trò chuyện để bắt đầu`, sending disabled, no exception (Task 2 `unfriendWhileOpenClosesDm`).
- A stale client sends a DM right after being unfriended → `NOT_FRIENDS`, nothing delivered or stored (Task 1 `dmAfterUnfriendRejected`).
- Log out, then log in as another user in the same window → nothing from the old connection reaches the new view (Task 3 `staleCallbacksIgnoredAfterLogout`).
- Unfriend, then request again and accept → friends again, DM reappears (Task 1 `canRequestAgainAfterUnfriend`, Task 2 `refriendRestoresDm`).
- Restart the server after unfriending two sample accounts → they stay unfriended (Task 1 `seedRunsOncePerDataDirectory`).

---

### Task 1: Server unfriend and seed once

**Files:**
- Modify: `server/FriendStore.java`, `model/MessageType.java`, `model/ChatMessage.java`, `server/ClientHandler.java`, `server/ServerMain.java` (and `server/ChatServer.java` only if a helper belongs there)
- Test: `FriendStoreTest`, `ChatServerFriendTest`, `ChatMessageExtTest`, a seed test (new `ServerMainSeedTest` or in an existing server test)

**Interfaces:**
- Produces: `MessageType.FRIEND_REMOVE` (wire `friend_remove`); `ChatMessage.friendRemove(String username)` (`to` = username); `synchronized boolean FriendStore.unfriend(String a, String b) throws IOException` (true when a friendship was removed); a package-private seeding helper that takes the marker path and the user list.

- [ ] **Step 1: Write failing tests:** `FriendStoreTest.unfriendRemovesBothDirections`, `unfriendPersistsAcrossReload`, `unfriendNonFriendsReturnsFalse`, `unfriendRollsBackOnWriteFailure`; `ChatMessageExtTest` round trip of `friend_remove`; `ChatServerFriendTest.removeFriendNotifiesBoth` (both receive `friend` relation `none`), `dmAfterUnfriendRejected`, `removeNonFriendRejected` (`NOT_FRIENDS`), `removeUnknownUserRejected` (`USER_NOT_FOUND`), `removeSelfRejected` (`INVALID_QUERY`), `canRequestAgainAfterUnfriend`; `seedRunsOncePerDataDirectory` (first call seeds and creates the marker; after unfriending, a second call with the marker present does nothing).
- [ ] **Step 2:** run them, see them fail for the expected reason.
- [ ] **Step 3:** implement per Decisions 2 and 5.
- [ ] **Step 4:** focused tests green, then `mvn -q test` green.
- [ ] **Step 5:** commit `feat: let users remove a friend` (seeding may be its own commit `fix: seed sample friends once per data directory`).

### Task 2: Client and GUI unfriend

**Files:**
- Modify: `client/ChatClient.java`, `gui/ChatState.java`, `gui/ConversationCell.java` and/or `gui/MainView.java`
- Test: `ChatClientExtTest`, `ChatStateTest`

**Interfaces:**
- Consumes: Task 1 `ChatMessage.friendRemove(String)`, server behaviour of Decision 2.
- Produces: `public void ChatClient.removeFriend(String username) throws IOException`.

- [ ] **Step 1: Write failing tests:** `ChatClientExtTest.removeFriendEndsDm` (after `removeFriend`, both clients get relation `none` and a DM send gets `NOT_FRIENDS`); `ChatStateTest.unfriendRemovesDm`, `unfriendWhileOpenClosesDm` (`opened()` becomes null), `refriendRestoresDm`, `lateDmLineAfterUnfriendIgnored`, `dmLineFromUnknownPeerStillAddsDm`.
- [ ] **Step 2:** run, see them fail.
- [ ] **Step 3:** implement Decisions 3 and 4 (context menu only on DM cells; confirm dialog; call off the FX thread like other client calls in `MainView`).
- [ ] **Step 4:** focused tests green, then `mvn -q test` green.
- [ ] **Step 5:** commit `feat: unfriend from the conversation list`.

### Task 3: Logout button

**Files:**
- Modify: `gui/MainView.java`, `gui/ChatApp.java` (a small JavaFX-free helper class is allowed for the stale-callback guard)
- Test: a unit test of the guard; `ChatClientTest`/`ChatServerChatTest` only if no test yet proves `close()` makes peers see the user offline

**Interfaces:**
- Produces: `MainView` takes an `onLogout` `Runnable` (constructor parameter or setter).

- [ ] **Step 1: Write failing tests:** `staleCallbacksIgnoredAfterLogout` (callbacks tagged with an old session are dropped once a new session is current); a test that a client's `close()` makes another client see it offline, if none exists (name the existing one in the report otherwise).
- [ ] **Step 2:** run, see them fail.
- [ ] **Step 3:** implement Decision 1. `ChatApp.stop()` must still close whatever client is current. The worker executor is shared and must not be shut down by logout.
- [ ] **Step 4:** focused tests green, then `mvn -q test` and `mvn -q -DskipTests package` green.
- [ ] **Step 5:** commit `feat: add a logout button`.

### Task 4: Docs

**Files:**
- Modify: `README.md` (GUI section: `Đăng xuất`; friends section: unfriend rules and the context menu, remove "Chưa có: … hủy kết bạn"; seeding is once per data directory; protocol line `friend_remove`; test count from a fresh run), `docs/acceptance-zalo.md` (rows Logout and Unfriend with GUI `Chờ kiểm tra thủ công`; seed note updated)
- [ ] **Step 1:** update docs. **Step 2:** commit `docs: document logout and unfriend`.

---

## Out of scope

Blocking users, cancelling a pending request, logout from all devices, a DM info panel, deleting DM history on unfriend, a settings menu.
