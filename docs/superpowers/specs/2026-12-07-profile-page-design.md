# Profile page, photo timeline and a minimal UI — Design

Date: 2026-12-07. Branch: `feat/zalo-social`. Status: decisions approved by the user in conversation (all ten recommendations accepted: "yes hết, làm theo đề xuất của bạn").

## Intent and why

The app is a Zalo-like TLS chat built for a Network Programming course. The report guideline asks for user-list management and screenshots of a usable chat app. Today a user cannot open anyone's profile, unfriending is hidden behind a right-click, and the UI repeats "TLS" in four places. The user wants it to look and behave like Zalo's "Thông tin tài khoản" window (reference screenshot: cover photo, avatar, name, Nhắn tin, personal info, photos, shared groups), mainly for the demo and report: lean, reliable, good enough to screenshot.

## Goals

1. A profile window ("Thông tin tài khoản") for any user, opened by clicking an avatar or name in: the DM chat header, the group info member list, the Thêm bạn search results, and a sender's avatar in group messages. Clicking my own name opens the same window for me.
2. Profile content: cover photo, avatar, display name, `@username`; personal info **Ngày sinh**, **Giới tính** (Nam / Nữ / Khác), **Giới thiệu** (≤ 100 characters); **Nhóm chung (N)**; a photo timeline **Hình ảnh**.
3. Visibility (server-enforced): strangers see name, avatar, cover, the relation button and "Nhóm chung (N)" (computed on the viewer's own client, so it reveals nothing new); friends and the owner also see birth date, gender, bio and the photo timeline.
4. Buttons for another user: **Nhắn tin** (friends only; opens the DM), the relation button — **Hủy kết bạn** (friends, with confirm), **Kết bạn**, **Đã gửi lời mời** (disabled), **Đồng ý** (incoming request). The existing right-click "Hủy kết bạn" stays.
5. My own profile: buttons **Chỉnh sửa** (display name, birth date, gender, bio, avatar, cover) and **Đăng ảnh**. The old "Hồ sơ của tôi" dialog is replaced by this window plus the edit dialog.
6. Photo timeline: each post is one image plus an optional caption (≤ 200 characters). Shown newest first, grouped by day with headers **Hôm nay**, **Hôm qua**, otherwise `dd/MM/yyyy`; at most the 200 newest. Click a photo to view it large (existing image preview). The owner can delete a photo after confirming `Bạn có chắc muốn xóa ảnh này?`.
7. Remove every "TLS" text from the GUI: `LoginView.java:49` second line ("Trò chuyện an toàn trên kết nối TLS."), `LoginView.java:52` ("● TCP / TLS 1.2 & 1.3"), `MainView.java:111` ("◈  Kết nối được bảo vệ bằng TLS"), `MainView.java:115` (the `TLS` badge). The login caption keeps "Kết nối bạn bè. Chia sẻ khoảnh khắc.". Transport security is unchanged; README and the report still describe TLS.

## Non-goals

Likes, comments, reactions; calls; block; share contact card; per-user privacy settings; phone number; multiple photos per post; video posts; editing a caption; live push of new posts to open profile windows (the timeline refreshes when the window opens or after my own post/delete); a DM "info" panel beyond this profile window.

## Anti-goals (failure even if it "works")

- A stranger can read another user's birth date, gender, bio, photo list or photo bytes (by GUI or by crafted protocol lines).
- Any JSON line over 4096 bytes, or a profile change that breaks the existing avatar flow, friends, groups, or the course tests TC01–TC06.
- Deleted photos still downloadable or still listed.

## Constraints

Java 17, JavaFX 21, Jackson JSON lines over TLS, Maven, JUnit 5; no new dependencies; every line ≤ `Protocol.MAX_LINE_BYTES` (4096); persistence through `JsonFiles.writeAtomically` with in-memory rollback; lock order unchanged (GroupCommands lock → history → groups; GroupCommands lock → friends monitor; the friends monitor is never taken while holding the FileTransfers monitor); JavaFX only in `gui`; `ChatClient` GUI-free and called off the FX thread; English code comments and commits; Vietnamese UI strings exactly as written in this document; old `profiles.json` and file metadata without the new fields must load.

## Approaches considered

- **A. Extend what exists (chosen).** Profile fields are added to `ProfileStore`. Photos are ordinary uploads through the existing file-transfer channel into a new per-user conversation `album:<username>`, with the caption kept in the upload's metadata. The timeline uses the existing `file_list_request` → `file_info` → `file_list_end` listing (newest first, cap 200). Downloads use the existing download path. Only two genuinely new client→server operations: a profile detail request and a photo delete. Least new code and reuses paths that are already tested.
- **B. A separate post store** (`posts.json` with id, owner, file, caption, time) and new post_create / post_list / post_delete messages. Cleaner as a domain model, but duplicates listing, paging and access checks that already exist; more code, more bugs.
- **C. Put photos or details inside the broadcast `profile` lines.** Rejected: lines are capped at 4096 bytes and the broadcast goes to every online user, which would leak friends-only fields.

The user handed the "how" to the agent; A is the agent's call.

## Design decisions (the parts that are decided)

1. **Profile fields.** `ProfileStore.Profile` gains `birthDate` (ISO `yyyy-MM-dd`, from 1900-01-01 to today, or null), `gender` (`male` | `female` | `other` | null), `bio` (≤ 100 Unicode code points after trim, no control characters, or null) and `coverFileId` (or null). Missing fields in old files load as null.
2. **Updating.** `profile_update` keeps its current meaning for `displayName` and `avatarFileId` and gains optional `birthDate`, `gender`, `bio`, `coverFileId`. A field that is absent stays unchanged; to clear birth date, gender or bio the client sends an empty string. Invalid values → existing error `INVALID_PROFILE`. The existing broadcast `profile` line additionally carries `coverFileId` only (public data); it never carries birth date, gender or bio.
3. **Reading details.** New client→server `profile_request` (`to` = username). Server replies `profile_info` with username, displayName, avatarFileId, coverFileId, relation, and — only when the requester is that user or a friend — birthDate, gender, bio. Unknown user → `USER_NOT_FOUND`.
4. **Cover photo.** Uploaded into the owner's existing `avatar:<username>` conversation with kind `cover`. The server accepts it only from the owner, only as a PNG whose IHDR is at most 960×320, at most 512 KB (same PNG checks as the avatar, different limits). The client crops to 3:1 and scales to 960×320 before uploading; if the PNG is still over 512 KB it scales down step by step (840×280, 720×240, 600×200, 480×160) until it fits, and only if 480×160 is still too large it shows `Không thể dùng ảnh này làm ảnh bìa`. The server limits stay 960×320 and 512 KB. Readable by everyone, like avatars.
5. **Album.** New conversation id kind `album:<username>` (`ConversationIds.album(user)`, `isAlbum`, `albumOwner`). Upload: only the owner, kind `image`, at most 10 MB, `file_start` may carry `caption` (≤ 200 code points, no control characters; invalid → `FILE_INVALID`). The caption is stored in `FileStore.FileMeta` (new nullable field). Like avatars, album uploads are not chat messages: no history entry, no broadcast; only the uploader gets the completion notice. Read access (file list and download): the owner and the owner's friends; anyone else gets `NOT_FRIENDS`. The `file_info` line carries `caption`.
6. **Delete a photo.** New client→server `file_delete` (`fileId`). Allowed only for a completed file in the requester's own `album:<username>`; anything else → `NOT_MEMBER` (wrong owner) or `FILE_INVALID` (unknown file or not an album file). The server removes the stored file and its metadata, then replies `file_deleted` (`fileId`) to the requester. Later list or download requests do not find it.
7. **Shared groups.** "Nhóm chung (N)" is counted on the client from the groups the viewer is in whose member list contains the other user; for my own profile the row is hidden.
8. **Profile window layout** (top to bottom): cover (or a plain colour block), avatar overlapping the cover's bottom edge, display name and `@username`; for others the buttons row (Nhắn tin, relation button), for me (Chỉnh sửa, Đăng ảnh); "Thông tin cá nhân" (Giới tính, Ngày sinh, Giới thiệu; a value that is not set shows `Chưa cập nhật`); "Nhóm chung (N)"; "Hình ảnh" timeline. A stranger sees `Kết bạn để xem thông tin và hình ảnh` instead of the info and photo sections.
9. **Exact UI strings:** `Thông tin tài khoản`, `Nhắn tin`, `Hủy kết bạn`, `Kết bạn`, `Đã gửi lời mời`, `Đồng ý`, `Chỉnh sửa`, `Đăng ảnh`, `Thông tin cá nhân`, `Giới tính`, `Ngày sinh`, `Giới thiệu`, `Nam`, `Nữ`, `Khác`, `Chưa cập nhật`, `Nhóm chung (N)`, `Hình ảnh`, `Chưa có ảnh nào`, `Hôm nay`, `Hôm qua`, `Chú thích`, `Xóa ảnh`, `Bạn có chắc muốn xóa ảnh này?`, `Đổi ảnh bìa`, `Kết bạn để xem thông tin và hình ảnh`, `Không thể dùng ảnh này làm ảnh bìa`. Confirm for unfriending keeps the existing text `Bạn có chắc muốn hủy kết bạn với {name}?`.

## Calls made by the agent after the builder check

- Cover larger than 512 KB after scaling: the client steps the size down (decision 4) instead of raising the server limit — keeps the server check strict; costs a few lines of client code.
- "Nhóm chung (N)" is shown to strangers too (goal 3) — it is computed from the viewer's own groups and is usually how a stranger's profile is reached.

## Left to the builder

Window size and styling (follow `zalo.css`); how the edit dialog lays out its fields (DatePicker for birth date, ComboBox for gender); thumbnail size in the timeline; how the client caches downloaded photos (reuse `MediaCache`); message field names on the wire as long as they are consistent and documented in README; the order of tasks in the plan.
