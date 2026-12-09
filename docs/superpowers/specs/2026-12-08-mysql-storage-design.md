# MySQL storage backend — Design

Date: 2026-12-08. Branch: `feat/zalo-social` (work on a new branch off it). Status: approved by the user ("ok"), with an added requirement: minimise gaps that let the database and the running product disagree. That requirement is covered by "Consistency rules" below, which also overrides earlier wording in this document where they differ (separate MySQL data directory, file bytes copied by the import, `utf8mb4_bin` everywhere, `payload` as `MEDIUMTEXT`).

## Intent and why

The course report guideline (`docs/Huong_dan_bao_cao_Lap_trinh_mang_1.docx`, Bài 2, section 2.3) asks for a database design and shows the reference model "Chat Server truy cập cơ sở dữ liệu để lưu trữ thông tin và lịch sử tin nhắn". Today the server keeps everything in files under `data/` and `config/users.properties`. The user wants the server to store its data in MySQL so the report can show a real schema, an ERD drawn in MySQL Workbench, and data visible in tables during the demo.

The user's machine already runs MySQL Community Server 8.0.42 as the Windows service `MySQL80` (automatic start, `localhost:3306`) with MySQL Workbench 8.0.

## Goals

1. A MySQL backend for every store: accounts (`UserStore`), friendships and requests (`FriendStore`), groups (`GroupStore`), profiles (`ProfileStore`), message history (`HistoryStore`) and file metadata (`FileStore`).
2. The storage backend is chosen at server start: `json` (today's behaviour, the default) or `mysql`. Both stay supported (approach A).
3. Same protocol and same behaviour for clients in both modes; clients need no change and no new software.
4. A one-shot import tool that copies an existing `config/users.properties` + `data/` into an empty MySQL database.
5. Setup material: an SQL script that creates the database and a least-privilege user (run once as `root` in Workbench), README steps, and a `run-server-mysql.bat`.
6. The existing 580 tests keep passing unchanged in meaning; new tests run the same store scenarios against MySQL.

## Non-goals

- Storing file bytes (images, video, voice, documents, avatars, covers, album photos) in MySQL. They stay as `data/files/<fileId>.bin`; MySQL holds their metadata.
- Running several chat servers against one database (the server stays the only writer).
- Live sync of rows edited by hand in Workbench while the server runs (in-memory caches are loaded at start; see Design).
- Removing JSON storage, changing the wire protocol, or any GUI change.
- Automatic schema migrations between future versions (one schema version for now).

## Anti-goals (failure even if it "works")

- The chat server connects as `root`, or the DB password is committed, logged or printed.
- A Vietnamese name or an emoji is stored as `?` (wrong charset).
- Usernames or ids that differ only in case or accents collide on a primary key (wrong collation).
- A failed DB write leaves the in-memory state changed (today's rollback guarantee is lost).
- JSON mode behaves differently from today, or `run-server.bat` stops working.

## Constraints

- Java 17 source level, Maven, JUnit 5, existing Jackson.
- New dependencies: `com.mysql:mysql-connector-j` (8.x or 9.x; 9.1.0 is already in the local Maven cache) and `com.zaxxer:HikariCP` for connection pooling. Both bundled into `target/secure-tcp-chat.jar` by the existing shade plugin.
- Lock contracts stay as documented: callers `synchronized (friendStore)` on the store instance (see `FriendStore` javadoc), lock order GroupCommands lock → history → groups, friends monitor never taken while holding the FileTransfers monitor. The MySQL work happens inside the same monitors.
- Store public APIs stay as they are, so `ChatServer`, `ClientHandler`, `GroupCommands`, `FileTransfers` and current tests compile unchanged except where construction changes.
- English code comments, commit messages; Vietnamese user-facing server messages.

## Approaches considered

- **A. Both backends, chosen by config (chosen by the user).** Old tests keep running on JSON; MySQL is optional, so a broken DB during the demo has a fallback.
- **B. MySQL only.** Less code, but every test needs a database and JSON fallback is gone. Rejected by the user.

Within A, two ways to plug MySQL in:

- **A1. Persistence seam under each store (agent's call).** Each store keeps its validation, in-memory state, monitor and rollback logic; only the "save/load" part becomes a small backend interface with a JSON and a MySQL implementation. History and file metadata, which are not cached in memory today, query MySQL directly. Every business rule is written once and tested once for both modes.
- **A2. A full second implementation of each store against SQL.** Every rule (friend request crossing, owner hand-over, profile defaults) written twice; doubled bugs. Rejected.

## Design

### Backend seam per store

For each store, a package-private interface describing only what it persists, a JSON implementation that is today's code moved behind it, and a MySQL implementation. The store keeps its current constructor taking a `Path` (it builds the JSON backend), so existing tests and JSON mode are untouched; a second constructor takes the backend.

- `UserStore`: loads all accounts at start (`username → hash`), `insert(username, hash)` on register. In MySQL mode the account cap (`MAX_USERS`) and the timing-safe dummy verify stay as today.
- `FriendStore`, `GroupStore`, `ProfileStore`: keep the in-memory maps as a cache loaded at start. Each mutation calls one backend method that writes only the change (e.g. insert a request, delete a request and insert a friendship) inside one SQL transaction. On `SQLException` the backend throws `IOException`, so the existing rollback paths restore memory exactly as for a failed file write.
- `HistoryStore`: `append` inserts one row; `recent(conversationId, limit)` is `SELECT … WHERE conversation_id = ? ORDER BY id DESC LIMIT ?`, returned oldest first, with the same type filter (`message`, `group_notice`) as today.
- `FileStore`: bytes and `.part` handling unchanged on disk. `complete` moves `.part` → `.bin` then inserts the metadata row (on failure deletes the `.bin`, as today with `.json`). `meta`, `list`, `delete`, `deleteConversation` use the table; `uploaded_at` becomes a column instead of the file's last-modified time. Delete removes the row first, then the `.bin`, preserving today's "unlisted first" order.
- Friend seeding marker: in MySQL mode the "seeded once" marker is a row in `server_meta` instead of `data/friends-seeded`.

### Schema (database `securechat`, `utf8mb4`, InnoDB)

Key columns (usernames, ids) use collation `utf8mb4_bin` so ids never collide by case or accent; text columns use `utf8mb4_bin` (rule 8). Created by the server at start with `CREATE TABLE IF NOT EXISTS` from a bundled `schema.sql`.

- `users(username VARCHAR(64) PK, password_hash VARCHAR(255) NOT NULL, created_at TIMESTAMP)`
- `profiles(username PK → users, display_name VARCHAR(64), avatar_file_id CHAR(36) NULL, cover_file_id CHAR(36) NULL, birth_date DATE NULL, gender VARCHAR(10) NULL, bio VARCHAR(400) NULL)`
- `friendships(user_a, user_b, created_at; PK(user_a, user_b); both → users; CHECK (user_a < user_b))`
- `friend_requests(from_user, to_user, created_at; PK(from_user, to_user); both → users)`
- `chat_groups(id VARCHAR(64) PK, name VARCHAR(200), owner VARCHAR(64), created_at)` (`groups` is a reserved word in MySQL 8)
- `group_members(group_id → chat_groups ON DELETE CASCADE, username → users, join_order INT; PK(group_id, username))`
- `messages(id BIGINT AUTO_INCREMENT PK, conversation_id VARCHAR(100), type VARCHAR(20), sender VARCHAR(64) NULL, content TEXT NULL, sent_at BIGINT, payload JSON NOT NULL; INDEX(conversation_id, id))` — `payload` is the full encoded `ChatMessage` so replay is lossless; the separate columns make the table readable in Workbench and the report. No FK on `sender` (system notices).
- `files(file_id CHAR(36) PK, conversation_id VARCHAR(100), uploader VARCHAR(64), file_name VARCHAR(255), mime VARCHAR(100), size BIGINT, kind VARCHAR(20), caption VARCHAR(800) NULL, uploaded_at BIGINT; INDEX(conversation_id, uploaded_at))`
- `server_meta(name VARCHAR(64) PK, value VARCHAR(255))`

Column sizes: usernames follow `AccountRules` (2–20 chars) but stay at 64 because older `users.properties` files may hold longer normalized names. Builder may adjust widths if a test or real data shows a value that does not fit; widths in characters, not bytes.

### Configuration and start-up

- New server flags: `--storage json|mysql` (default `json`), `--db-url` (default `jdbc:mysql://localhost:3306/securechat`), `--db-user` (default `chatapp`). Password only from the environment variable `CHAT_DB_PASSWORD`, like `CHAT_CERT_PASSWORD` today.
- In MySQL mode `--users` is not read; accounts live in `users`. If the `users` table is empty at start, the server inserts the demo accounts from `config/users.properties` when that file exists, so a fresh database still has `an`, `binh`, `chi`.
- Start-up checks, each failing with a clear Vietnamese message and exit code 1: missing password, cannot connect (`Không thể kết nối MySQL: …`, without the password), schema creation failed.
- `run-server-mysql.bat`: like `run-server.bat`, also prompts for the DB password as a SecureString when `CHAT_DB_PASSWORD` is not set, then starts with `--storage mysql`.
- Connection pool: HikariCP, small (max 5), connection URL with `characterEncoding=UTF-8`, `serverTimezone=UTC`. Timestamps stay epoch millis set by the server, as today.

### Setup material

- `scripts/mysql-setup.sql` (run once as root in Workbench): `CREATE DATABASE securechat CHARACTER SET utf8mb4 COLLATE utf8mb4_bin` (rule 8); `CREATE USER 'chatapp'@'localhost' IDENTIFIED BY '<đổi mật khẩu>'`; `GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, INDEX, REFERENCES ON securechat.* TO 'chatapp'@'localhost'`. Optional second database `securechat_test` with the same grant for the MySQL tests.
- `DbImportTool` (command-line, like `HashPasswordTool`): reads `config/users.properties` and a `data/` directory and writes into the configured database in one transaction; refuses unless every table, `server_meta` included, is empty. Reports counts per table. File bytes are copied into the MySQL data directory (see Consistency rules 5). As built, it copies only what the JSON server shows (replayable history lines; files that have both metadata and content), prints how many items it skipped, and aborts on any read error other than an unparseable document.
- README: a new section "Chạy với MySQL" with the steps (setup script in Workbench, password env var, run script, import, how to draw the ERD with Database → Reverse Engineer).

### Errors at run time

A DB failure during a request behaves like today's file write failure: the store throws `IOException`, memory is rolled back (a write that did land is reported as success, see Consistency rules 3), the client gets the existing error reply, and the server logs the exception type and message (never SQL parameters such as password hashes).

### Testing

- Existing tests: unchanged, JSON mode.
- Store contract tests: each store's scenarios run against both backends via an abstract test class with JSON and MySQL subclasses. MySQL subclasses run only when `CHAT_TEST_DB_URL`, `CHAT_TEST_DB_USER`, `CHAT_TEST_DB_PASSWORD` are set (JUnit `@EnabledIfEnvironmentVariable`); each test truncates the tables of `securechat_test`. So `mvn test` without the variables still passes on any machine; with them it exercises the local MySQL80.
- At least one end-to-end server test in MySQL mode: register, friend, DM, group message, history after restart, file upload and list.
- Import tool test: import a sample `data/` and compare loaded stores.
- Charset test: Vietnamese display name and an emoji message round-trip through MySQL unchanged.

## Consistency rules (DB ↔ product)

1. **One backend per process.** A `Storage` object builds all six stores from the same backend; a MySQL `FriendStore` can never sit next to a JSON `UserStore`.
2. **One writer per database.** The server holds `GET_LOCK('<db>.securechat-server')` on a dedicated connection for its lifetime; a second server or `DbImportTool` on the same database refuses to start. One `Storage` per `Database` object.
3. **Memory follows the database after a failed write.** Every cached store restores its previous state and then reloads from the backend with a locking read, which waits for a commit still in flight. If the reloaded state equals the intended one, the store logs a warning and reports success; otherwise it reports the failure. If the reload itself fails, the previous state stays and the failure is reported. This covers a commit that reached MySQL but whose acknowledgement was lost.
4. **Every mutation is one transaction** (e.g. group row + all member rows).
5. **Data directory bound to the database.** `server_meta.files_store_id` must equal `<data>/files/.store-id`; otherwise the server refuses to start. MySQL mode uses its own data directory (default `data-mysql`), JSON mode refuses a directory bound to MySQL, so the two modes never share files. The import copies file bytes from `data/files` to `data-mysql/files`.
6. **Files: rows before bytes on delete, bytes before rows on create.** Orphan `.bin` files (no row) are moved at start into `files/orphaned/` (never deleted, so restoring an older database backup cannot destroy newer bytes); rows whose `.bin` is missing are hidden and reported in the log, never deleted automatically. A bound database re-creates a missing `.store-id` only while it has no file rows. Backups of the database and of the MySQL data directory are taken and restored together (README).
7. **Schema guarded.** `server_meta.schema_version` must be `1` and every table must have exactly the expected columns, else start-up stops with `Cấu trúc cơ sở dữ liệu không khớp: …`.
8. **No collation surprises.** All tables use `utf8mb4` with `utf8mb4_bin`; all comparisons that matter happen in Java, as today. `messages.payload` is `MEDIUMTEXT` holding the exact encoded line, so replay is byte-identical.
9. **Hand edits.** Editing tables in Workbench while the server runs is unsupported (caches are loaded at start); README says so. Reading is always fine.
10. **Import is all-or-nothing.** Only into an empty database and an empty target directory; any missing user reference aborts the whole import with the list of names. The empty-database check runs before the target-directory check. `.store-id` is written to the target before the transaction; on failure the tool removes what it created only once it knows the commit did not land, and keeps it when that cannot be determined.

Known residual risks: group operations write the group and its notice in two stores (two transactions), as today with two files; if MySQL restarts, the server's lock is lost until the server restarts.

## Left to the builder

Exact interface names and method split per backend, SQL statement text, how the contract tests share scenarios, column widths within the rules above, and the order of tasks.
