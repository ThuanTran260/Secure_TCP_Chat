# MySQL Storage Backend Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let the chat server keep accounts, friends, groups, profiles, history and file metadata in MySQL (`--storage mysql`) while JSON storage stays the default and behaves exactly as today.

**Architecture:** Each store keeps its rules, in-memory state, monitor and rollback; only load/save moves behind a small package-private data interface with a JSON implementation (today's code, moved) and a MySQL implementation. A `Storage` object builds all six stores from one backend so modes can never be mixed, and a `Database` object owns the connection pool, the single-server lock and the schema check. File bytes stay on disk; a store-id binding ties a MySQL database to exactly one data directory.

**Tech Stack:** Java 17 (release 17), Maven, JUnit 5.10, Jackson 2.17, `com.mysql:mysql-connector-j:9.1.0`, `com.zaxxer:HikariCP:5.1.0`, `org.slf4j:slf4j-jdk14:2.0.16` (routes HikariCP logs into `java.util.logging`). Target server: MySQL Community 8.0.42 (`MySQL80` service, `localhost:3306`).

**Spec:** `docs/superpowers/specs/2026-12-08-mysql-storage-design.md` (read its "Consistency rules" section; this plan implements it).

## Global Constraints

- Branch: work directly on `feat/zalo-social` (user decision); never stage the untracked files under `docs/` that are not part of a task (report drafts, `*.docx`, `docs/bao-cao-so-do/`).
- JSON mode is the default and must behave as today; all existing tests keep passing unchanged (only constructor plumbing may change in `ServerFeatureTestSupport`).
- Store public APIs unchanged. Every store method keeps `synchronized` on `this`; the `FriendStore` monitor contract and lock order (GroupCommands lock → history → groups; friends monitor never under the FileTransfers monitor) stay intact. All SQL runs inside those monitors.
- All tables `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin`. No SQL-side string comparison semantics are relied on; search and validation stay in Java.
- Every `SQLException` leaving a data class is wrapped in `IOException` whose message is the exception class name + `getMessage()`; never include bound parameters (hashes, message text) or the DB password in messages or logs.
- DB password only from env `CHAT_DB_PASSWORD`; test DB from env `CHAT_TEST_DB_URL`, `CHAT_TEST_DB_USER`, `CHAT_TEST_DB_PASSWORD`.
- MySQL tests are annotated `@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")`; `mvn test` without the variables must pass.
- English code comments and commits; Vietnamese server messages exactly as written in this plan.
- Do not edit `docs/Huong_dan_bao_cao_Lap_trinh_mang_1.docx`.

## Review Focus

1. **Two servers (or the server and `DbImportTool`) on one database** → the second refuses to start with `Đã có một server khác đang dùng cơ sở dữ liệu này`; caches can never diverge. Test: Task 1 `secondOpenIsRefused`.
2. **MySQL database pointed at the wrong data directory** (copied DB, new laptop, `--data` typo) → refuse with `Thư mục dữ liệu không khớp với cơ sở dữ liệu: <dir>` instead of serving rows whose bytes are missing. Tests: Task 8 `mismatchedDataDirRefused`, `nonEmptyUnboundDirRefused`.
3. **Commit reached MySQL but the driver reported failure** (network blip) → after any failed write the store reloads from the database with a locking read, so memory equals the DB; if the database holds the intended state the store logs a warning and reports success, otherwise it reports the failure. Tests: Task 3 `ambiguousCommitLeavesCacheEqualToDatabase` (and the same in Tasks 2, 4, 5).
4. **Table changed by hand in Workbench** (column dropped/renamed, schema version bumped) → refuse to start with `Cấu trúc cơ sở dữ liệu không khớp: <detail>`. Test: Task 1 `droppedColumnRefused`.
5. **Crash between moving a `.bin` into place and inserting its row, or between deleting the row and the `.bin`** → orphan `.bin` files are moved to `files/orphaned/` at start, not removed; a row whose `.bin` is gone is hidden and counted in a warning, never auto-deleted. Test: Task 7 `orphanBinSweptAtStart`, `rowWithoutBinHidden`.

---

## File Structure

New, in `src/main/java/com/example/securechat/server/` (same package, because the stores' records and package-private helpers are used):

- `Database.java` — HikariCP pool, single-server lock connection, `inTransaction`, `close`.
- `Schema.java` — DDL, `ensure(Connection)`, schema-version and column checks.
- `Storage.java` — builds the six stores for one backend; seed marker; data-dir binding; close.
- `UserData.java`, `PropertiesUserData.java`, `MySqlUserData.java`
- `FriendData.java`, `JsonFriendData.java`, `MySqlFriendData.java`
- `GroupData.java`, `JsonGroupData.java`, `MySqlGroupData.java`
- `ProfileData.java`, `JsonProfileData.java`, `MySqlProfileData.java`
- `HistoryData.java`, `JsonHistoryData.java`, `MySqlHistoryData.java`
- `FileIndex.java`, `JsonFileIndex.java`, `MySqlFileIndex.java`
- `DbImportTool.java` — one-shot JSON → MySQL import.

Resources: `src/main/resources/securechat/schema.sql`.
Scripts/root: `scripts/mysql-setup.sql`, `run-server-mysql.bat`.
Tests: `src/test/java/com/example/securechat/testsupport/MySqlTestDb.java`, one `*Contract` abstract class + `Json…Test` / `MySql…Test` pair per store, `DatabaseTest`, `StorageTest`, `MySqlServerTest`, `DbImportToolTest`.

---

### Task 1: Dependencies, schema, database handle and test database

**Files:**
- Modify: `pom.xml` (add the three dependencies from Tech Stack)
- Create: `src/main/resources/securechat/schema.sql`, `Schema.java`, `Database.java`, `scripts/mysql-setup.sql`, `src/test/java/com/example/securechat/testsupport/MySqlTestDb.java`
- Test: `src/test/java/com/example/securechat/server/DatabaseTest.java`

**Interfaces:**
- Produces:
  - `final class Database implements AutoCloseable`
    - `static Database open(String url, String user, char[] password) throws IOException` — builds pool, takes lock, runs `Schema.ensure`. Messages: connection failure → `Không thể kết nối MySQL: <class>: <msg>`; lock busy → `Đã có một server khác đang dùng cơ sở dữ liệu này`; schema problem → `Cấu trúc cơ sở dữ liệu không khớp: <detail>`. On any failure everything opened so far is closed.
    - `<T> T inTransaction(SqlWork<T> work) throws IOException` — one connection, `autoCommit=false`, commit or rollback, `SQLException` → `IOException` per Global Constraints.
    - `<T> T query(SqlWork<T> work) throws IOException` — autocommit read.
    - `@FunctionalInterface interface SqlWork<T> { T run(Connection c) throws SQLException; }`
    - `void acquireStorage()` / `void releaseStorage()` — throws `IllegalStateException("Storage already open on this database")` if a second `Storage` is opened on the same `Database` (used by Task 8).
    - `void close()` — releases lock connection then pool; idempotent.
  - `final class Schema` — `static final int VERSION = 1;` `static void ensure(Connection c) throws SQLException, IOException`; `static final List<String> TABLES` in FK-safe creation order.

- [ ] **Step 1: Write `scripts/mysql-setup.sql`** (run as root in Workbench): create `securechat` and `securechat_test` with `CHARACTER SET utf8mb4 COLLATE utf8mb4_bin`; `CREATE USER IF NOT EXISTS 'chatapp'@'localhost' IDENTIFIED BY 'DOI_MAT_KHAU_NAY'`; `GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, INDEX, REFERENCES ON securechat.* TO 'chatapp'@'localhost'`; on `securechat_test.*` the same list plus `ALTER, DROP` (tests reset tables and alter a column). A comment at the top says to replace the password before running.

- [ ] **Step 2: Write `schema.sql`** with `CREATE TABLE IF NOT EXISTS` for, in this order:
  - `server_meta(name VARCHAR(64) PK, value VARCHAR(255) NOT NULL)`
  - `users(username VARCHAR(64) PK, password_hash VARCHAR(255) NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)`
  - `profiles(username VARCHAR(64) PK FK→users, display_name VARCHAR(64) NOT NULL, avatar_file_id CHAR(36) NULL, cover_file_id CHAR(36) NULL, birth_date DATE NULL, gender VARCHAR(10) NULL CHECK (gender IN ('male','female','other')), bio VARCHAR(255) NULL)`
  - `friendships(seq BIGINT AUTO_INCREMENT UNIQUE, user_a VARCHAR(64) FK→users, user_b VARCHAR(64) FK→users, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, PK(user_a,user_b), CHECK (user_a < user_b))`
  - `friend_requests(seq BIGINT AUTO_INCREMENT UNIQUE, from_user FK→users, to_user FK→users, created_at…, PK(from_user,to_user), CHECK (from_user <> to_user))`
  - `chat_groups(seq BIGINT AUTO_INCREMENT UNIQUE, id VARCHAR(64) PK, name VARCHAR(255) NOT NULL, owner VARCHAR(64) NOT NULL FK→users, created_at…)`
  - `group_members(group_id VARCHAR(64) FK→chat_groups ON DELETE CASCADE, username VARCHAR(64) FK→users, join_order INT NOT NULL, PK(group_id,username))`
  - `messages(id BIGINT AUTO_INCREMENT PK, conversation_id VARCHAR(160) NOT NULL, type VARCHAR(32) NOT NULL, sender VARCHAR(64) NULL, content TEXT NULL, sent_at BIGINT NULL, payload MEDIUMTEXT NOT NULL, INDEX idx_messages_conv(conversation_id, id))` — no FK on sender; `payload` is the exact `JsonCodec.encode` string.
  - `files(seq BIGINT AUTO_INCREMENT UNIQUE, file_id CHAR(36) PK, conversation_id VARCHAR(160) NOT NULL, uploader VARCHAR(64) NOT NULL FK→users, file_name VARCHAR(255) NOT NULL, mime TEXT NULL, size BIGINT NOT NULL, kind TEXT NULL, caption TEXT NULL, uploaded_at BIGINT NOT NULL, INDEX idx_files_conv(conversation_id, uploaded_at))`
  - Every table: `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin`.

- [ ] **Step 3: Write `MySqlTestDb`** (testsupport): `static Database open()` reads the three `CHAT_TEST_DB_*` env vars and **throws `IllegalStateException` unless the database name in the URL ends with `_test`** (protects the real `securechat`); `static void reset(Database db)` runs `SET FOREIGN_KEY_CHECKS=0`, drops every table in `Schema.TABLES`, `SET FOREIGN_KEY_CHECKS=1`, then `Schema.ensure`; `static void insertUsers(Database db, String... usernames)` inserts users with a fixed dummy hash.

- [ ] **Step 4: Write the failing tests in `DatabaseTest`** (MySQL-gated, `@BeforeEach` opens via `MySqlTestDb.open()` then `reset`, `@AfterEach` closes):
  - `ensureCreatesAllTablesAndIsIdempotent` — after `Schema.ensure` twice, `information_schema.tables` for the schema lists exactly `Schema.TABLES`; `server_meta` has `schema_version = "1"`.
  - `connectionIsUtf8mb4` — `SELECT @@character_set_connection` equals `utf8mb4`.
  - `secondOpenIsRefused` — while `db` is open, `Database.open(same url/user/password)` throws `IOException` with message `Đã có một server khác đang dùng cơ sở dữ liệu này`; after `db.close()`, a new open succeeds.
  - `droppedColumnRefused` — `ALTER TABLE profiles DROP COLUMN bio`; close; reopening throws with message starting `Cấu trúc cơ sở dữ liệu không khớp:` and containing `profiles`.
  - `newerSchemaVersionRefused` — set `schema_version` to `2`; reopen throws `Cấu trúc cơ sở dữ liệu không khớp:` containing `schema_version`.
  - `wrongPasswordMessageHidesPassword` — open with password `"sai-mat-khau-123"` throws with message starting `Không thể kết nối MySQL:` and not containing `sai-mat-khau-123`.
  - `inTransactionRollsBackOnFailure` — work inserts a user then throws `SQLException`; afterwards `users` is empty and the caller got `IOException`.
  - Also a plain unit test `MySqlTestDbGuardTest.refusesNonTestDatabase` (not gated): URL `jdbc:mysql://localhost:3306/securechat` → `IllegalStateException`. Expose the name check as `static void requireTestDatabase(String url)`.

- [ ] **Step 5: Run** `mvn -q test -Dtest=DatabaseTest,MySqlTestDbGuardTest` with the env vars set. Expected: FAIL (classes missing).

- [ ] **Step 6: Implement `Schema` and `Database`.**
  - Pool: `HikariConfig` with `maximumPoolSize=5`, `connectionTimeout=5000`, `poolName="securechat"`, data-source properties `characterEncoding=UTF-8`, `connectionCollation=utf8mb4_bin`, `connectTimeout=5000`, `socketTimeout=15000`, `rewriteBatchedStatements=true`. `initializationFailTimeout=1` so a wrong password fails in `open`.
  - Lock: a dedicated connection from `DriverManager` (not the pool) kept open for the `Database` lifetime; `SELECT GET_LOCK(CONCAT(DATABASE(), '.securechat-server'), 0)`; result `1` = ok, otherwise refuse.
  - `Schema.ensure`: run each statement of `schema.sql` (split on `;` at line end); then `INSERT IGNORE server_meta('schema_version','1')`; read it back — not `"1"` → refuse. Column check: for each table, the set of `COLUMN_NAME` from `information_schema.columns` (current schema) must equal the expected set kept in `Schema` as `Map<String, Set<String>>`; on difference report `<table>: thiếu <cols>` / `thừa <cols>`.

- [ ] **Step 7: Run** the same command. Expected: PASS. Run `mvn -q test` without the env vars. Expected: PASS (gated tests skipped, guard test runs).

- [ ] **Step 8: Commit** — `git commit -m "feat: add MySQL schema, database handle and test database"`

---

### Shared pattern for Tasks 2–5 (cached stores)

Each cached store gets a data interface with `load()` and one write method that receives **both** the delta and the full state after the change: the JSON implementation writes the full state with `JsonFiles.writeAtomically` (today's behaviour, same file names and formats), the MySQL implementation applies only the delta inside `db.inTransaction`.

Failure rule (Review Focus 3), identical in every cached store:

```text
mutate memory → data.write(delta, after)
on IOException e:
    restore the previous in-memory state
    try { replace memory with data.load() }   // a locking read: waits for a commit still in flight
    catch (IOException reloadFailure) { e.addSuppressed(reloadFailure); log it; throw e }
    if memory now equals the intended state: log a warning, return normally
    log e; throw e
```

Each store keeps its `Path` constructor (builds the JSON implementation) and gains a package-private constructor taking its data interface. Contract tests: an abstract `<Store>Contract` class with `abstract <Store> open()` (returns a store over the current backend; calling it again simulates a restart) and `abstract void addUsers(String... names)` (no-op for JSON, `MySqlTestDb.insertUsers` for MySQL). `Json<Store>Test` and `MySql<Store>Test` extend it. The MySQL subclass also adds the ambiguous-commit test using a test-only decorator that forwards `write` to the real MySQL data object and then throws `IOException("simulated lost ack")`.

Existing `<Store>Test` classes stay as they are.

### Task 2: `UserStore` backend

**Files:**
- Create: `UserData.java`, `PropertiesUserData.java`, `MySqlUserData.java`
- Modify: `UserStore.java` (constructor and `register`; `load`/`of` keep their signatures)
- Test: `UserStoreContract.java`, `JsonUserStoreTest.java`, `MySqlUserStoreTest.java`

**Interfaces:**
- Produces:
  - `interface UserData { Map<String,String> load() throws IOException; void insert(String username, String encodedHash, Map<String,String> after) throws IOException; }`
  - `UserStore.open(UserData data) throws IOException` (package-private static factory; `MAX_USERS` cap).
  - `UserStore.of(...)` stays in-memory (no data object).
  - `MySqlUserData(Database db)`; `PropertiesUserData(Path file)` = today's properties write.

- [ ] **Step 1: Write contract tests:** `registerThenVerifyAfterRestart` (register `dung` → `open()` again → `verify("DUNG", pw)` true); `duplicateIsTaken`; `fullAtLimit` (store opened with cap 2 via package-private overload); `concurrentSameNameCreatesOnce` (8 threads → exactly one `CREATED`, table/file has one row). MySQL only: `ambiguousCommitLeavesCacheEqualToDatabase` — decorator commits then throws; `register` returns `FAILED`; afterwards `exists("dung")` is **true** (reloaded) and a second `register("dung")` returns `TAKEN`.
- [ ] **Step 2: Run** `mvn -q test -Dtest='*UserStore*'` → new tests FAIL.
- [ ] **Step 3: Implement.** `register` keeps its `writeLock`; on failure apply the Failure rule, then return `FAILED`. MySQL insert is `INSERT INTO users(username, password_hash)`.
- [ ] **Step 4: Run** `mvn -q test -Dtest='*UserStore*'` → PASS (old `UserStoreTest` included).
- [ ] **Step 5: Commit** — `feat: put UserStore persistence behind UserData with a MySQL backend`

### Task 3: `FriendStore` backend

**Files:**
- Create: `FriendData.java`, `JsonFriendData.java`, `MySqlFriendData.java`
- Modify: `FriendStore.java`
- Test: `FriendStoreContract.java`, `JsonFriendStoreTest.java`, `MySqlFriendStoreTest.java`

**Interfaces:**
- Produces:
  - `record FriendDelta(List<Friendship> addFriends, List<Friendship> removeFriends, List<Request> addRequests, List<Request> removeRequests)` (nested in `FriendData`).
  - `interface FriendData { FriendStore.Snapshot load() throws IOException; void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException; }` — make `Snapshot` package-private (it is private today).
  - MySQL `load` returns rows `ORDER BY seq` so `relationsOf` keeps insertion order; a re-added friendship gets a new `seq`, matching `LinkedHashSet` remove+add.

- [ ] **Step 1: Write contract tests:** `requestAcceptSurvivesRestart`, `crossRequestBecomesOneFriendship`, `unfriendSurvivesRestart`, `makeFriendsClearsPendingBothWays`, `relationsOfKeepsInsertionOrderAfterRestart` (friends added `binh`, `chi`, `dung` → after `open()` the key order is the same). MySQL only: `ambiguousCommitLeavesCacheEqualToDatabase` (decorator on `request`, cache shows `OUTGOING` after the exception), and `friendshipRowIsSortedPair` (`request("binh","an")` then accept → row `user_a='an', user_b='binh'`).
- [ ] **Step 2: Run** `mvn -q test -Dtest='*FriendStore*'` → FAIL.
- [ ] **Step 3: Implement.** `persistOrRollback` becomes the Failure rule. Each mutating method builds its `FriendDelta`.
- [ ] **Step 4: Run** → PASS, including the existing `FriendStoreTest`.
- [ ] **Step 5: Commit** — `feat: put FriendStore persistence behind FriendData with a MySQL backend`

### Task 4: `GroupStore` backend

**Files:**
- Create: `GroupData.java`, `JsonGroupData.java`, `MySqlGroupData.java`
- Modify: `GroupStore.java`
- Test: `GroupStoreContract.java`, `JsonGroupStoreTest.java`, `MySqlGroupStoreTest.java`

**Interfaces:**
- Produces: `interface GroupData { List<GroupStore.Group> load() throws IOException; void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException; void delete(String groupId, List<GroupStore.Group> after) throws IOException; }`
  - MySQL `upsert`: `INSERT … ON DUPLICATE KEY UPDATE name, owner` on `chat_groups`, then `DELETE FROM group_members WHERE group_id=?` and insert members with `join_order` 0..n-1, all in one transaction. `delete`: `DELETE FROM chat_groups` (members cascade). `load`: groups `ORDER BY seq`, members `ORDER BY join_order`; a stored id failing `ConversationIds.isGroup` → `IOException("Invalid stored group id")` as today.

- [ ] **Step 1: Write contract tests:** `createAddRemoveRenameSurviveRestart`, `ownerHandOverSurvivesRestart`, `lastMemberLeavingDeletesGroupAndMembers` (MySQL: `group_members` has no rows for that id), `groupsOfKeepsCreationOrderAfterRestart`. MySQL only: `ambiguousCommitLeavesCacheEqualToDatabase` (on `rename`).
- [ ] **Step 2: Run** `mvn -q test -Dtest='*GroupStore*'` → FAIL.
- [ ] **Step 3: Implement** (`commit`/`save` follow the Failure rule).
- [ ] **Step 4: Run** → PASS, including existing `GroupStoreTest`.
- [ ] **Step 5: Commit** — `feat: put GroupStore persistence behind GroupData with a MySQL backend`

### Task 5: `ProfileStore` backend

**Files:**
- Create: `ProfileData.java`, `JsonProfileData.java`, `MySqlProfileData.java`
- Modify: `ProfileStore.java`
- Test: `ProfileStoreContract.java`, `JsonProfileStoreTest.java`, `MySqlProfileStoreTest.java`

**Interfaces:**
- Produces: `interface ProfileData { List<ProfileStore.Profile> load() throws IOException; void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException; }`
  - MySQL `birth_date` ↔ `LocalDate.parse` / `toString()` (the store only ever holds `yyyy-MM-dd` or null); `INSERT … ON DUPLICATE KEY UPDATE` every column.

- [ ] **Step 1: Write contract tests:** `detailsSurviveRestart` (birth date `2004-02-29`, gender `female`, bio 100 code points), `clearingWithEmptyStringStoresNull`, `vietnameseAndEmojiRoundTrip` — display name `Đặng Thị Ánh 😀` and bio `Xin chào 👋🏽 thế giới` read back **equal** after `open()`.
- [ ] **Step 2: Run** `mvn -q test -Dtest='*ProfileStore*'` → FAIL.
- [ ] **Step 3: Implement** (`update` follows the Failure rule). MySQL only test: `ambiguousCommitLeavesCacheEqualToDatabase`.
- [ ] **Step 4: Run** → PASS, including existing `ProfileStoreTest`.
- [ ] **Step 5: Commit** — `feat: put ProfileStore persistence behind ProfileData with a MySQL backend`

### Task 6: `HistoryStore` backend

**Files:**
- Create: `HistoryData.java`, `JsonHistoryData.java`, `MySqlHistoryData.java`
- Modify: `HistoryStore.java` (id validation and the `to` check stay in `HistoryStore`; the file-path logic moves to `JsonHistoryData`)
- Test: `HistoryStoreContract.java`, `JsonHistoryStoreTest.java`, `MySqlHistoryStoreTest.java`

**Interfaces:**
- Produces:
  - `interface HistoryData { void append(String conversationId, ChatMessage stored) throws IOException; List<ChatMessage> recent(String conversationId, int limit) throws IOException; }`
  - `JsonHistoryData.fileFor(String conversationId): Path` (package-private; Task 10 uses it).
  - MySQL `append`: insert `conversation_id, type, sender=getFrom(), content=getContent(), sent_at=getTimestamp(), payload=JsonCodec.encode(stored)`. `recent`: `WHERE conversation_id=? AND type IN ('message','group_notice') ORDER BY id DESC LIMIT ?`, decode `payload`, skip rows that fail to decode (as today for corrupt lines), return oldest first.

- [ ] **Step 1: Write contract tests:** `keepsOrderAndLimitAcrossRestart` (append 5, `recent(id, 3)` = last three in order after `open()`), `onlyMessagesAndNoticesReplayed` (a `system` line is appended but not returned), `conversationsAreIsolated` (`dm:a_b:c` vs `dm:a:b_c`), `emojiMessageRoundTrip` (content `Chào 😀👍` equal). MySQL only: `corruptPayloadRowSkipped` (raw insert of payload `{` → other rows still returned).
- [ ] **Step 2: Run** `mvn -q test -Dtest='*HistoryStore*'` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** → PASS, including existing `HistoryStoreTest`.
- [ ] **Step 5: Commit** — `feat: put HistoryStore persistence behind HistoryData with a MySQL backend`

### Task 7: `FileStore` metadata index

**Files:**
- Create: `FileIndex.java`, `JsonFileIndex.java`, `MySqlFileIndex.java`
- Modify: `FileStore.java`
- Test: `FileStoreContract.java`, `JsonFileStoreTest.java`, `MySqlFileStoreTest.java`

**Interfaces:**
- Produces:
  - `interface FileIndex { void insert(FileStore.FileMeta meta, long uploadedAt) throws IOException; Optional<FileStore.StoredFile> find(String fileId) throws IOException; List<FileStore.StoredFile> list(String conversationId, int limit) throws IOException; boolean remove(String fileId) throws IOException; Set<String> ids() throws IOException; }`
  - `JsonFileIndex(Path dir)` = today's `.json` sidecars, `uploadedAt` = `.bin` last-modified time, ties by file id.
  - `MySqlFileIndex(Database db)`: `uploadedAt = System.currentTimeMillis()` at insert; `list` = `ORDER BY uploaded_at DESC, seq DESC LIMIT ?`.
  - `FileStore(Path dir)` (JSON, unchanged signature) and package-private `FileStore(Path dir, FileIndex index)`.
  - `FileStore.danglingRows(): int` — rows found at start whose `.bin` is missing (for the start-up warning).

- [ ] **Step 1: Write contract tests:** `completeListDeleteAcrossRestart`, `listNewestFirstEvenWithinOneMillisecond` (complete three uploads back-to-back → list order is reverse completion order), `deleteConversationRemovesOnlyItsRows`, `orphanBinSweptAtStart` (write `<uuid>.bin` with no index entry → after `open()` the file is gone), `rowWithoutBinHidden` (complete, delete the `.bin` by hand, `open()` → `meta(id)` empty, `list` excludes it, `danglingRows() == 1`, row still present in the index). MySQL only: `failedInsertDeletesBin` — decorator whose `insert` throws → `complete` throws, no `.bin` and no `.part` left.
- [ ] **Step 2: Run** `mvn -q test -Dtest='*FileStore*'` → FAIL.
- [ ] **Step 3: Implement.** Order in `complete`: check → move `.part`→`.bin` → `index.insert` (on failure delete `.bin`, rethrow). Order in `delete`: `index.remove` → delete `.bin`. Start-up (constructor): delete `.part` files (as today), delete every `<uuid>.bin` whose id is not in `index.ids()`, count index ids without a `.bin`. `meta()` = `index.find` and `.bin` exists. Bytes, chunk checks and `Upload` are unchanged.
- [ ] **Step 4: Run** → PASS, including existing `FileStoreTest` (if one existing test deliberately creates a `.bin` without metadata and expects it to stay, change only that test's setup, and say so in the commit body).
- [ ] **Step 5: Commit** — `feat: put FileStore metadata behind FileIndex with a MySQL backend`

### Task 8: `Storage` and server wiring

**Files:**
- Create: `Storage.java`
- Modify: `ChatServer.java:69-90` (constructors), `ServerMain.java:107-115` (`seedFriendsOnce` overload), `src/test/java/com/example/securechat/server/ServerFeatureTestSupport.java` (only if needed to close storage on restart)
- Test: `StorageTest.java`, `MySqlServerTest.java`

**Interfaces:**
- Consumes: Tasks 1–7 constructors and data classes.
- Produces:
  - `public final class Storage implements AutoCloseable`
    - `static Storage json(UserStore users, Path dataDir) throws IOException` — refuses when `dataDir/files/.store-id` exists: `Thư mục dữ liệu đang được dùng cho MySQL, hãy chọn thư mục khác cho chế độ JSON: <dir>`.
    - `static Storage mysql(Database db, Path dataDir) throws IOException` — calls `db.acquireStorage()`, binds the data directory (below), then builds all six stores on `db`.
    - accessors `users()`, `history()`, `groups()`, `profiles()`, `friends()`, `files()`.
    - `boolean seeded(String key) throws IOException` / `void markSeeded(String key) throws IOException` — JSON: file `dataDir/<key>`; MySQL: `server_meta` row `<key>` = `"1"`.
    - `close()` — MySQL: `db.releaseStorage()` (does not close `db`).
  - `ChatServer(SSLContext, Storage, int port, ServerOptions, Clock)` (package-private) and `public ChatServer(SSLContext, Storage, int port, ServerOptions)`; existing constructors build `Storage.json(users, options.dataDir())`. `ChatServer` never closes a `Storage` it did not create.
  - `ServerMain.seedFriendsOnce(ChatServer, Storage, List<String>)`; the existing `Path` overload stays for `ServerMainSeedTest`.

- [ ] **Step 1: Write `StorageTest`** (MySQL-gated): `freshDirAndDatabaseBind` (empty dir + empty DB → `.store-id` file written and equals `server_meta.files_store_id`); `reopenSameDirWorks`; `mismatchedDataDirRefused` (bind dir A, close, open with dir B that has its own `.store-id` → `Thư mục dữ liệu không khớp với cơ sở dữ liệu: <B>`); `nonEmptyUnboundDirRefused` (dir with `files/<uuid>.bin` and no `.store-id`, DB bound → same message); `jsonModeRefusesMysqlDir`; `secondStorageOnSameDatabaseRefused`; `seedMarkerLivesInDatabase`.
  Binding algorithm (write it exactly):
  ```text
  dbId   = server_meta.files_store_id (or null)
  fileId = content of dataDir/files/.store-id (or null)
  if dbId == null && fileId == null:
      if dataDir/files contains any *.bin → refuse
      id = random UUID; insert server_meta row; then write .store-id
  else if dbId != null && fileId == null && dataDir/files has no *.bin:
      write .store-id = dbId            # recovers a crash between the two writes
  else if dbId == null || !dbId.equals(fileId): refuse
  ```
- [ ] **Step 2: Write `MySqlServerTest`** (MySQL-gated), same TLS fixture style as `ServerFeatureTestSupport` but with `Storage.mysql(db, dataDir)` and users `an`, `binh`, `chi` inserted with the `TestUsers` hashes: `registerFriendDmGroupFileSurviveRestart` — register `dung`; `an`↔`binh` friend request + accept; DM `an`→`binh`; `an` creates a group with `binh`, sends a message; `an` uploads a PNG to the group; stop server, close storage, reopen storage + server; then `binh` sees the DM and group message in history, the group in `group_info`, `file_list_request` lists the PNG and `file_get` bytes match; `dung` can log in. Also `jsonModeUnchanged` is covered by the existing suite.
- [ ] **Step 3: Run** `mvn -q test -Dtest='StorageTest,MySqlServerTest,ServerMainSeedTest'` → FAIL.
- [ ] **Step 4: Implement** `Storage`, the `ChatServer` constructors and the seed overload. At start in MySQL mode log (JUL, `ChatServer.LOG`) `files.danglingRows()` when > 0: `"<n> file rows have no stored bytes"`.
- [ ] **Step 5: Run** the command from Step 3, then the full `mvn -q test` with and without the env vars → PASS.
- [ ] **Step 6: Commit** — `feat: add Storage to build all stores from one backend`

### Task 9: Command line, run script and README

**Files:**
- Modify: `ServerMain.java`, `README.md`
- Create: `run-server-mysql.bat`
- Test: `ServerMainOptionsTest.java`

**Interfaces:**
- Produces: `record ServerMain.Options(int port, Path keystore, Path users, Path data, String storage, String dbUrl, String dbUser)` and `static Options parse(String[] args)` (package-private, throws `IllegalArgumentException` with the Vietnamese message that `main` prints).
  - Flags: existing `--port --keystore --users --data`, new `--storage json|mysql` (default `json`; other value → `Giá trị --storage không hợp lệ: <v>`), `--db-url` (default `jdbc:mysql://localhost:3306/securechat`), `--db-user` (default `chatapp`).
  - Default `--data`: `data` for json, `data-mysql` for mysql (separate directories so the two modes never share files).

- [ ] **Step 1: Write `ServerMainOptionsTest`:** `defaultsAreJson`, `mysqlDefaultsUseSeparateDataDir` (`--storage mysql` → data `data-mysql`, url and user defaults as above), `explicitDataWins`, `unknownStorageRejected` (message exact).
- [ ] **Step 2: Run** `mvn -q test -Dtest=ServerMainOptionsTest` → FAIL.
- [ ] **Step 3: Implement** `parse` and the MySQL branch of `main`: missing `CHAT_DB_PASSWORD` → `Thiếu CHAT_DB_PASSWORD`; `Database.open` / `Storage.mysql` `IOException` → print its message; when table `users` is empty and the `--users` file exists, insert its accounts (same normalization as `UserStore.load`) before building the stores; then `seedFriendsOnce(server, storage, List.of("an","binh","chi"))` with key `friends-seeded`; shutdown hook stops the server, closes storage, then the database. JSON branch unchanged apart from building `Storage.json`.
- [ ] **Step 4: Write `run-server-mysql.bat`**: copy of `run-server.bat` that additionally prompts `Nhap mat khau MySQL (chatapp)` as a SecureString into `CHAT_DB_PASSWORD` when unset, and passes `--storage mysql` plus any extra arguments (`%*`).
- [ ] **Step 5: README** — new section `## 12. Chạy với MySQL`: (1) run `scripts/mysql-setup.sql` in Workbench as root after changing the password; (2) `run-server-mysql.bat`; (3) import old data with `DbImportTool` (Task 10); (4) ERD: Workbench → Database → Reverse Engineer → `securechat`; (5) rules: do not edit tables while the server runs; `data-mysql/` belongs to the database — back up both together; switching to JSON uses `data/` and the old JSON data; troubleshooting `Public Key Retrieval is not allowed` (enable SSL on the MySQL server or add `allowPublicKeyRetrieval=true` to `--db-url` on a local machine only).
- [ ] **Step 6: Run** `mvn -q test` → PASS; `mvn -q -DskipTests package` → PASS; start `run-server-mysql.bat` against the local `securechat` and connect one GUI client (`an`) → login works, `users` table shows `an`, `binh`, `chi` in Workbench.
- [ ] **Step 7: Commit** — `feat: add --storage mysql to the server with a run script and README`

### Task 10: `DbImportTool`

**Files:**
- Create: `DbImportTool.java`
- Test: `DbImportToolTest.java` (MySQL-gated)

**Interfaces:**
- Consumes: `PropertiesUserData`, `JsonFriendData`, `JsonGroupData`, `JsonProfileData`, `JsonHistoryData.fileFor`, `JsonFileIndex` (read side), `Database`, `Storage` binding.
- Produces: `public static void main(String[] args)`; package-private `static Report run(Path usersFile, Path sourceData, Path targetData, Database db) throws IOException` with `record Report(int users, int profiles, int friendships, int requests, int groups, int messages, int files)`.
  - Args: `--users` (default `config/users.properties`), `--from` (default `data`), `--to` (default `data-mysql`), `--db-url`, `--db-user`; password from `CHAT_DB_PASSWORD`.

- [ ] **Step 1: Write tests:** `importsEverythingAndServerSeesIt` (build a JSON data dir by driving the JSON stores: 3 users, 1 friendship, 1 request, 1 group with 3 members, profile with Vietnamese name and emoji, 4 history lines across a DM and the group, 2 files; run; `Report` counts equal; open `Storage.mysql(db, to)` and every store returns the same data as the JSON stores; file bytes in `to/files` match the source); `refusesNonEmptyDatabase` (message `Cơ sở dữ liệu đã có dữ liệu, chỉ nhập vào cơ sở dữ liệu trống`); `refusesNonEmptyTargetDir` (`Thư mục đích không trống: <dir>`); `orphanReferenceAbortsEverything` (friendship with a user missing from `users.properties` → `IOException` naming that user; afterwards DB tables empty and `to` does not exist); `historyLineInWrongFileSkipped` (a line whose `to` maps to another file is not imported).
- [ ] **Step 2: Run** `mvn -q test -Dtest=DbImportToolTest` → FAIL.
- [ ] **Step 3: Implement.** Order: check DB empty and target empty → load all JSON data → check every username referenced by friendships, requests, groups (members, owner), profiles and file uploaders exists in users (else abort listing them) → copy `.bin` files of indexed metadata into `to/files` → one `db.inTransaction` inserting users, profiles, friendships, requests, groups/members, messages (per conversation in file line order), files (keeping `uploadedAt` from the source), and `server_meta.files_store_id` + `friends-seeded` (when `from/friends-seeded` exists) → after commit write `to/files/.store-id`. On any failure: transaction rolled back and `to` deleted. Print the `Report` in Vietnamese, one line per table.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** — `feat: add DbImportTool to move JSON data into MySQL`

### Task 11: Docs and final verification

**Files:**
- Modify: `docs/acceptance-zalo.md` (new rows "MySQL storage" and "MySQL import", GUI column `Chờ kiểm tra thủ công`), `docs/superpowers/specs/2026-12-08-mysql-storage-design.md` only if implementation deviated.

- [ ] **Step 1: Run** `mvn -q test` without MySQL env vars → PASS; record the test count.
- [ ] **Step 2: Run** `mvn -q test` with `CHAT_TEST_DB_*` pointing at `securechat_test` → PASS; record the count (must be higher than Step 1).
- [ ] **Step 3: Run** `mvn -q -DskipTests package` → PASS; `jar tf target/secure-tcp-chat.jar | grep -c "com/mysql/cj/jdbc/Driver.class\|com/zaxxer/hikari/HikariDataSource.class\|securechat/schema.sql"` → `3`.
- [ ] **Step 4: Manual check** with two GUIs on `run-server-mysql.bat`: DM, group message, image; in Workbench `SELECT * FROM messages ORDER BY id DESC LIMIT 5` shows them; restart server, history still there. Record outcome honestly in `acceptance-zalo.md`.
- [ ] **Step 5: Commit** — `docs: record MySQL storage acceptance`
