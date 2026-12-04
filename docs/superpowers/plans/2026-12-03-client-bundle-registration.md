# Client over LAN & Account Registration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Users register an account (username + password) from the GUI and are logged in at once, the account is saved to `config/users.properties`; client machines run `connect.bat` from the repo zip plus two files (jar, `server.crt`), type the server IP, get a real TLS check with a clear reason on failure, and the GUI opens with the server fields hidden.

**Architecture:** New `register`/`register_result` messages handled in `ClientHandler`'s unauthenticated state; `UserStore` becomes writable (lock + temp file + atomic move) and a second `LoginThrottle` limits registrations per IP. On the client, a pure `ConnectCheck` entry point does TCP + TLS + certificate validation and maps failures to exit codes, `connect.bat` drives it and launches the GUI with `--host/--port/--cert`, and a pure `ClientConfig` turns those args into a locked or editable login screen. `setup.bat` adds the LAN IP to the certificate SAN and prints the two files to send.

**Tech Stack:** Java 17, JavaFX 21, Jackson, JUnit 5, Maven, Windows batch + PowerShell.

**Spec:** `docs/superpowers/specs/2026-12-03-client-bundle-registration-design.md` (read it first; this plan does not repeat its reasoning).

## Global Constraints

- Java 17 language/API level only (no `List.getFirst()`, no APIs added after 17).
- Never log or print a password; clear `char[]` passwords and call `message.setPassword(null)` after use, as `handleLogin` does.
- Every line on the wire ≤ `Protocol.MAX_LINE_BYTES` (4096).
- Username rule: after `UserStore.normalize`, matches `^[a-z0-9_]{2,20}$`. Password: 6–128 `char`s, not trimmed. Max accounts: 80 (`UserStore.MAX_USERS`).
- Register throttle: 5 attempts in 10 minutes per IP → IP locked 10 minutes; every `register` message counts.
- `register_result` `content` strings, exactly:
  - invalid username: `Tên đăng nhập 2–20 ký tự, chỉ gồm a-z, 0-9, _`
  - weak password: `Mật khẩu cần từ 6 đến 128 ký tự`
  - taken: `Tên đăng nhập đã tồn tại`
  - throttled: `Đăng ký quá nhiều lần, thử lại sau`
  - full: `Máy chủ đã đủ số tài khoản tối đa`
  - save failed: `Không lưu được tài khoản, thử lại sau`
- `.bat` files and everything `ConnectCheck` prints: ASCII only, Vietnamese without diacritics.
- `config/users.properties` stays tracked; no example file. Do not change the existing login, console client (`ClientMain`) or existing tests' behaviour.
- Code comments and commit messages in English. `mvn -q test` green after every task.

## Review Focus

- Username typed with spaces/uppercase (`"  Dung "`) registers as `dung` and logs in later as `DUNG` → test `registerNormalizesUsername` (Task 3).
- Password with Vietnamese characters (`"Mật khẩu 1"`) registers and later logs in → test `registerAcceptsUnicodePassword` (Task 3).
- `register` JSON without a `password` field → weak-password reply, no exception, connection closed → test `registerWithoutPasswordIsRejected` (Task 3).
- Server restart after registration: account still logs in and seed accounts still verify → tests `registerPersistsAndReloads` (Task 2) and `registeredAccountSurvivesRestart` (Task 3).
- Repo unzipped into a folder with spaces (e.g. `C:\Users\Nguyen Van A\Downloads\Secure_TCP_Chat-main`) → `connect.bat` still finds java, jar, cert and launches the GUI → manual step in Task 7.

---

### Task 1: Shared account rules

**Files:**
- Create: `src/main/java/com/example/securechat/common/AccountRules.java`
- Test: `src/test/java/com/example/securechat/common/AccountRulesTest.java`

**Interfaces:**
- Produces: `public final class AccountRules` with `USERNAME_MIN = 2`, `USERNAME_MAX = 20`, `PASSWORD_MIN = 6`, `PASSWORD_MAX = 128`, `INVALID_USERNAME_MESSAGE`, `WEAK_PASSWORD_MESSAGE` (exact strings from Global Constraints), `static boolean validUsername(String normalized)`, `static boolean validPassword(char[] password)` (null → false).

- [ ] **Step 1: Write the failing test**

```java
@Test void usernameBounds() {
    assertFalse(AccountRules.validUsername("a"));
    assertTrue(AccountRules.validUsername("an"));
    assertTrue(AccountRules.validUsername("a".repeat(20)));
    assertFalse(AccountRules.validUsername("a".repeat(21)));
}
@Test void usernameCharset() {
    assertTrue(AccountRules.validUsername("user_01"));
    for (String bad : List.of("a:b", "a|b", "a=b", "a b", "dũng", "An", "", "#ab")) assertFalse(AccountRules.validUsername(bad), bad);
    assertFalse(AccountRules.validUsername(null));
}
@Test void passwordBounds() {
    assertFalse(AccountRules.validPassword("x".repeat(5).toCharArray()));
    assertTrue(AccountRules.validPassword("x".repeat(6).toCharArray()));
    assertTrue(AccountRules.validPassword("x".repeat(128).toCharArray()));
    assertFalse(AccountRules.validPassword("x".repeat(129).toCharArray()));
    assertFalse(AccountRules.validPassword(null));
}
```

- [ ] **Step 2: Run** `mvn -q test -Dtest=AccountRulesTest` — expected: compilation failure (`AccountRules` missing).
- [ ] **Step 3: Implement `AccountRules`** — precompiled `Pattern.compile("[a-z0-9_]{2,20}")` with `matches()`; uppercase is rejected because callers pass the normalized name.
- [ ] **Step 4: Run** `mvn -q test -Dtest=AccountRulesTest` — expected: PASS.
- [ ] **Step 5: Commit** `feat: add shared account naming and password rules`

### Task 2: Writable `UserStore`

**Files:**
- Modify: `src/main/java/com/example/securechat/server/UserStore.java`
- Modify: `src/main/java/com/example/securechat/server/ChatServer.java:168` (`canAccess`), `src/main/java/com/example/securechat/server/ClientHandler.java:259` (group member check)
- Test: `src/test/java/com/example/securechat/server/UserStoreTest.java`

**Interfaces:**
- Produces:
  - `public enum RegisterOutcome { CREATED, TAKEN, FULL, FAILED }` nested in `UserStore`.
  - `public static final int MAX_USERS = 80`.
  - `public RegisterOutcome register(String normalizedUsername, String encodedHash)` — thread-safe; caller has validated the name.
  - `public boolean exists(String username)` (normalizes its argument).
  - `public int hashIterations()` — iteration count of the first well-formed stored hash, else `PasswordHasher.DEFAULT_ITERATIONS` (the value the constructor already computes for `dummyHash`). Registration hashes with this so tests that use `TestUsers` (1000 iterations) stay fast and production keeps 600 000.
  - `UserStore.load(Path)` → persistent store; `UserStore.of(Map)` → in-memory store (register works, nothing written). Package-private test hooks: `static UserStore load(Path file, int maxUsers)` and `static UserStore of(Map<String,String> users, int maxUsers)`.

- [ ] **Step 1: Write the failing tests** (add to `UserStoreTest`; use `PasswordHasher.hash(pw, 1000)` for hashes)

```java
@Test void registerPersistsAndReloads(@TempDir Path dir) throws IOException {
    Path f = seedFile(dir);                       // writes an=<hash of An@12345>
    UserStore store = UserStore.load(f);
    assertEquals(UserStore.RegisterOutcome.CREATED, store.register("dung", hash("Dung@123")));
    assertTrue(store.exists("DUNG"));
    UserStore reloaded = UserStore.load(f);
    assertTrue(reloaded.verify("dung", "Dung@123".toCharArray()));
    assertTrue(reloaded.verify("an", "An@12345".toCharArray()));
    assertEquals(List.of("an", "dung"), Files.readAllLines(f).stream().map(l -> l.substring(0, l.indexOf('='))).toList());
}
@Test void duplicateIsCaseInsensitive() {
    UserStore store = TestUsers.store();
    assertEquals(UserStore.RegisterOutcome.TAKEN, store.register(UserStore.normalize(" AN "), hash("x123456")));
}
@Test void fullWhenLimitReached() {
    UserStore store = UserStore.of(Map.of("an", hash("An@12345")), 2);
    assertEquals(UserStore.RegisterOutcome.CREATED, store.register("b1", hash("p123456")));
    assertEquals(UserStore.RegisterOutcome.FULL, store.register("b2", hash("p123456")));
    assertFalse(store.exists("b2"));
}
@Test void failedWriteLeavesStoreAndDirectoryClean(@TempDir Path dir) throws IOException {
    Path f = seedFile(dir);
    UserStore store = UserStore.load(f);
    Files.delete(f); Files.createDirectory(f); Files.writeString(f.resolve("block"), "x"); // move onto a non-empty dir fails
    assertEquals(UserStore.RegisterOutcome.FAILED, store.register("dung", hash("Dung@123")));
    assertFalse(store.exists("dung"));
    try (Stream<Path> s = Files.list(dir)) { assertTrue(s.noneMatch(p -> p.toString().endsWith(".tmp"))); }
}
@Test void concurrentSameNameCreatesOnce(@TempDir Path dir) throws Exception {
    UserStore store = UserStore.load(seedFile(dir));
    // 8 threads register "dung" behind a CountDownLatch start gate
    assertEquals(1, outcomes.stream().filter(o -> o == UserStore.RegisterOutcome.CREATED).count());
}
@Test void concurrentDifferentNamesAllPersisted(@TempDir Path dir) throws Exception {
    // 8 threads register u1..u8; reload the file → all 8 plus "an" exist
}
@Test void inMemoryStoreRegistersWithoutFile() {
    assertEquals(UserStore.RegisterOutcome.CREATED, TestUsers.store().register("dung", hash("Dung@123")));
}
@Test void hashIterationsFollowsStoredHashes() {
    assertEquals(1000, TestUsers.store().hashIterations());
}
```

- [ ] **Step 2: Run** `mvn -q test -Dtest=UserStoreTest` — expected: compilation failure.
- [ ] **Step 3: Implement** — `ConcurrentHashMap` for users; a private `final Object writeLock`; `register` under the lock: `TAKEN` if present → `FULL` if `size() >= maxUsers` → when `file != null`, write all entries plus the new one sorted by name as `name=hash\n` (UTF-8) to `<file>.<UUID>.tmp` in the same directory, `Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING)`, falling back to `move(REPLACE_EXISTING)` on `AtomicMoveNotSupportedException`; on any `IOException` delete the temp file (`deleteIfExists`) and return `FAILED` → only then `put`. Do not use `Properties.store`. `usernames()` stays a sorted `List`.
- [ ] **Step 4: Replace** `users.usernames().containsAll(members)` in `ChatServer.canAccess` and `server.users().usernames().contains(user)` in `ClientHandler.handleGroupCreate` with `exists(...)`.
- [ ] **Step 5: Run** `mvn -q test` — expected: all tests PASS (old `UserStoreTest`, group and DM tests included).
- [ ] **Step 6: Commit** `feat: make UserStore writable with atomic persistence`

### Task 3: `register` protocol on the server

**Files:**
- Modify: `src/main/java/com/example/securechat/model/MessageType.java`, `src/main/java/com/example/securechat/model/ChatMessage.java`
- Modify: `src/main/java/com/example/securechat/server/ServerOptions.java`, `src/main/java/com/example/securechat/server/LoginThrottle.java`, `src/main/java/com/example/securechat/server/ClientHandler.java`
- Test: `src/test/java/com/example/securechat/model/JsonCodecTest.java`, `src/test/java/com/example/securechat/server/ChatServerRegisterTest.java` (new, `extends ServerFeatureTestSupport`)

**Interfaces:**
- Consumes: `AccountRules` (Task 1); `UserStore.register/exists/hashIterations`, `RegisterOutcome` (Task 2).
- Produces:
  - `MessageType.REGISTER("register")`, `MessageType.REGISTER_RESULT("register_result")`.
  - `ChatMessage.register(String username, char[] password)`, `ChatMessage.registerResult(boolean success, Integer clientId, String content)` (same field use as `login`/`loginResult`).
  - `ServerOptions` canonical record `(Duration loginTimeout, int sendQueueCapacity, LoginThrottle throttle, LoginThrottle registerThrottle, Path dataDir)`; the existing 3- and 4-argument constructors keep their signatures and use `LoginThrottle.registerDefaults()`; `defaults()` too.
  - `LoginThrottle.registerDefaults()` = `new LoginThrottle(Clock.systemUTC(), 5, Duration.ofMinutes(10), Duration.ofMinutes(10))`.
  - `ClientHandler` constants `REGISTER_INVALID_USERNAME = AccountRules.INVALID_USERNAME_MESSAGE`, `REGISTER_WEAK_PASSWORD = AccountRules.WEAK_PASSWORD_MESSAGE`, `REGISTER_TAKEN`, `REGISTER_THROTTLED`, `REGISTER_FULL`, `REGISTER_FAILED` (strings from Global Constraints).

- [ ] **Step 1: Write the failing tests.** `JsonCodecTest`: `register` round-trips `type`, `username`, `password`; `registerResult(true, 7, null)` encodes without `content`. `ChatServerRegisterTest` restarts the fixture server with `TestUsers.store()` (or a `UserStore.load` temp file where noted) and `new ServerOptions(Duration.ofSeconds(5), 256, LoginThrottle.defaults(), new LoginThrottle(clock, 5, Duration.ofMinutes(10), Duration.ofMinutes(10)), dataDir)`:

```java
@Test void registerLogsInAndAnnouncesRoster() {
    RawTlsClient an = loginReady("an");
    RawTlsClient dung = connect();
    dung.send(ChatMessage.register("dung", "Dung@123".toCharArray()));
    ChatMessage result = await(dung, m -> "register_result".equals(m.getType()));
    assertTrue(result.getSuccess()); assertNotNull(result.getClientId());
    assertTrue(await(dung, m -> "user_list".equals(m.getType())).getMembers().contains("dung"));
    ready(dung, "dung");
    assertTrue(await(an, m -> "user_list".equals(m.getType())).getMembers().contains("dung"));
    await(an, m -> "presence".equals(m.getType()) && "dung".equals(m.getFrom()) && m.getOnline());
}
@Test void registeredAccountCanLogInAgain()        // register, close, new connection login("dung","Dung@123") → success
@Test void registerNormalizesUsername()            // register("  Dung ", ...) → success; later login "DUNG" → success
@Test void registerAcceptsUnicodePassword()        // password "Mật khẩu 1" → success; later login with it → success
@Test void takenNameIsRejectedAndClosed()          // register("AN", ...) → success=false, content REGISTER_TAKEN; isClosedByPeer
@Test void invalidUsernameIsRejected()             // "a:b" → REGISTER_INVALID_USERNAME, closed
@Test void weakPasswordIsRejected()                // "12345" → REGISTER_WEAK_PASSWORD, closed
@Test void registerWithoutPasswordIsRejected()     // sendRaw {"type":"register","username":"dung"} → REGISTER_WEAK_PASSWORD, closed
@Test void sixthAttemptInWindowIsThrottled()       // 5 attempts (mix of taken/invalid) from 127.0.0.1, 6th → REGISTER_THROTTLED;
                                                   // clock.advance(10 min + 1 s) → next valid register succeeds
@Test void registerAfterLoginIsRejected()          // loginReady("an") then register → error ALREADY_AUTHENTICATED, connection stays open
@Test void fullServerIsRejected()                  // store = UserStore.of(<an>, 1) → REGISTER_FULL
@Test void registeredAccountSurvivesRestart()      // store = UserStore.load(temp seed file); register; restart server with
                                                   // UserStore.load(same file) → login "dung" succeeds
@Test void passwordNeverLogged()                   // LogCapture.attach(ChatServer.LOG); register success + failure;
                                                   // no message contains the passwords; contains "[PASS] Registered: client"
```

Making `UserStore.of(Map, int)` reachable from `ChatServerRegisterTest` needs no change: the test is in package `server`.

- [ ] **Step 2: Run** `mvn -q test -Dtest=JsonCodecTest+ChatServerRegisterTest` — expected: compilation failure.
- [ ] **Step 3: Add the model types, factories, `ServerOptions` component and `registerDefaults()`.**
- [ ] **Step 4: Implement registration in `ClientHandler`.**
  - `handleUnauthenticated` routes `LOGIN` → `handleLogin`, `REGISTER` → `handleRegister`, anything else → `NOT_AUTHENTICATED` as today. `handleAuthenticated` adds `case REGISTER:` next to `case LOGIN:`.
  - Extract lines 180-199 into `private String completeLogin(ClientSession session, String username, ChatMessage result, boolean newAccount)`: it sets `claimedUsername`, sends `result`, `markAuthenticated`, `setSoTimeout(0)`, sends the roster and `group_info`s, and when `newAccount` is true calls `server.broadcast(roster())` before `presence` and the join notice. `handleLogin` calls it with `loginResult(true, id, null)` and `false`, after `throttle.recordSuccess`. The roster expression becomes `private ChatMessage roster()`.
  - `handleRegister(session, message)`, in this order: `registerThrottle.isLocked(ip, "*register*")` → `REGISTER_THROTTLED`; `recordFailure(ip, "*register*")` (every attempt counts); normalize + `AccountRules.validUsername` → `REGISTER_INVALID_USERNAME`; `validPassword` → `REGISTER_WEAK_PASSWORD`; `PasswordHasher.hash(password, server.users().hashIterations())` outside any lock, then clear the `char[]` and `message.setPassword(null)` in `finally`; `server.users().register(...)` → `TAKEN`/`FULL`/`FAILED` map to their constants; `registry().tryClaimUsername` (failure → `REGISTER_FAILED`); `completeLogin(session, username, registerResult(true, id, null), true)`.
  - Every failure: `session.send(registerResult(false, null, <constant>))`, log `[BLOCK] Register rejected (<throttled|invalid username|weak password|taken|full|save failed>): client <id>` (no username, no password), return `"register failed"` (closes the connection). Success logs `[PASS] Registered: client <id>`. `FAILED` from the store additionally logs a warning with the exception class name only (have `UserStore` log it, or return it — implementer's choice).
- [ ] **Step 5: Run** `mvn -q test` — expected: all PASS, including `ChatServerLoginTest` and `CriteriaEndToEndTest`.
- [ ] **Step 6: Commit** `feat: add account registration to the server protocol`

### Task 4: `ChatClient.register`

**Files:**
- Modify: `src/main/java/com/example/securechat/client/ChatClient.java:102-135`
- Modify: `src/test/java/com/example/securechat/testsupport/ControlledTlsServer.java` (reply `registerResult(true, 1, null)` to `register`, like it does for `login`)
- Test: `src/test/java/com/example/securechat/client/ChatClientExtTest.java`

**Interfaces:**
- Consumes: `ChatMessage.register`, `MessageType.REGISTER_RESULT` (Task 3).
- Produces: `public ChatMessage register(String username, char[] password) throws IOException` — same contract as `login` (synchronous, 10 s, call before `startReceiving`), returns the `register_result`.

- [ ] **Step 1: Write the failing test** `registerWaitsForRegisterResult`: with `ControlledTlsServer` and `new ChatClient(TestTls.client())`, `client.connect("localhost", server.port(), Protocol.CONNECT_TIMEOUT_MS)`, `assertTrue(client.register("dung", "Dung@123".toCharArray()).getSuccess())`.
- [ ] **Step 2: Run** `mvn -q test -Dtest=ChatClientExtTest` — expected: compilation failure.
- [ ] **Step 3: Implement** — move the wait loop of `login` into `private ChatMessage awaitResult(MessageType expected)`; `login` and `register` both write their request and call it.
- [ ] **Step 4: Run** `mvn -q test` — expected: all PASS.
- [ ] **Step 5: Commit** `feat: let ChatClient register an account`

### Task 5: `ConnectCheck` entry point

**Files:**
- Create: `src/main/java/com/example/securechat/client/ConnectCheck.java`
- Test: `src/test/java/com/example/securechat/client/ConnectCheckTest.java`

**Interfaces:**
- Produces: `public static void main(String[] args)` → `System.exit(run(args, System.out))`; `static int run(String[] args, PrintStream out)`; `static int classify(Throwable failure)`. Exit-code constants `OK=0, BAD_ARGS=2, CERT_MISSING=3, UNREACHABLE=4, TIMEOUT=5, NAME_MISMATCH=6, UNTRUSTED=7, TLS_ERROR=8, SAVE_FAILED=9` (1 is left to the JVM). Usage: `ConnectCheck <host> [--port N] [--cert path] [--save path]`; defaults port `Protocol.DEFAULT_PORT`, cert `certificates/client/server.crt`.

- [ ] **Step 1: Write the failing tests.** Start a real `ChatServer` (`TestUsers.store()`, port 0) with the named keystore from `TestCerts`; host is always `127.0.0.1`; capture output in a `ByteArrayOutputStream`.

```java
@Test void goodServerReturnsZeroAndSaves(@TempDir Path dir) {
    Path props = dir.resolve("client.properties"); Files.writeString(props, "other=x\n");
    assertEquals(0, run("127.0.0.1", "--port", port(certs.serverP12), "--cert", certs.serverCrt, "--save", props));
    assertTrue(out().startsWith("Ket noi thanh cong toi 127.0.0.1:"));
    Properties p = load(props);
    assertEquals("127.0.0.1", p.getProperty("server.host")); assertEquals(portString, p.getProperty("server.port")); assertEquals("x", p.getProperty("other"));
}
@Test void closedPortIsUnreachable()       // port from a ServerSocket(0) that was closed → 4, out contains "Khong ket noi duoc"
@Test void silentListenerTimesOut()        // plain ServerSocket that never answers → 5 (takes ~10 s: HANDSHAKE_TIMEOUT_MS)
@Test void wrongHostCertIsNameMismatch()   // server wrongHostP12, --cert wrongHostCrt → 6
@Test void otherServerKeyIsUntrusted()     // server untrustedP12, --cert serverCrt → 7
@Test void expiredCertIsUntrusted()        // server expiredP12, --cert expiredCrt → 7
@Test void missingCertFile()               // --cert dir.resolve("nope.crt") → 3, out contains "nope.crt"
@Test void badArguments()                  // no args → 2; --port abc → 2; --port 70000 → 2; unknown flag → 2
@Test void failureDoesNotWriteConfig()     // closed port with --save → file not created
@Test void outputIsAscii()                 // every captured output above: chars all < 128
```

- [ ] **Step 2: Run** `mvn -q test -Dtest=ConnectCheckTest` — expected: compilation failure.
- [ ] **Step 3: Implement.** Load the cert with `TlsContexts.client` first (any `IOException`/`GeneralSecurityException` → 3); then `new ChatClient(ctx).connect(host, port, Protocol.CONNECT_TIMEOUT_MS)`, read `negotiatedProtocol()`, close; then save (load existing `Properties` if present, set `server.host`/`server.port`, write to a temp file next to it and move with `REPLACE_EXISTING`; `IOException` → 9). Messages are the spec's ("Entry point kiểm tra kết nối" section) with `<host>`, `<port>`, cert path and exception class filled in. `classify` walks the cause chain, first match wins:

```
CertificateExpiredException | CertificateNotYetValidException        → 7
CertificateException whose message contains "No subject alternative"
    or "No name matching"                                            → 6
CertPathValidatorException | CertPathBuilderException                → 7
ConnectException | NoRouteToHostException | UnknownHostException     → 4
SocketTimeoutException                                               → 5
otherwise (SSLException or any other IOException)                    → 8
```

- [ ] **Step 4: Run** `mvn -q test -Dtest=ConnectCheckTest` — expected: PASS. If `wrongHostCertIsNameMismatch` gets 7 or 8, print the cause chain and adjust the message match. Do not loosen the test.
- [ ] **Step 5: Commit** `feat: add a connection check entry point for client machines`

### Task 6: GUI — locked server settings and register mode

**Files:**
- Create: `src/main/java/com/example/securechat/client/ClientConfig.java`
- Modify: `src/main/java/com/example/securechat/gui/ChatApp.java:19-24`, `src/main/java/com/example/securechat/gui/LoginView.java`
- Test: `src/test/java/com/example/securechat/client/ClientConfigTest.java`

**Interfaces:**
- Consumes: `AccountRules` (Task 1), `ChatClient.register` (Task 4).
- Produces: `public record ClientConfig(String host, int port, Path cert, boolean locked, String warning)` with `public static ClientConfig fromArgs(List<String> args)`; defaults `localhost`, `Protocol.DEFAULT_PORT`, `Path.of("certificates/client/server.crt")`, `warning` null. `LoginView(Executor work, ClientConfig config, BiConsumer<ChatClient, String> onLogin)`.

- [ ] **Step 1: Write the failing test** `ClientConfigTest`:

```java
@Test void hostLocks() {
    ClientConfig c = ClientConfig.fromArgs(List.of("--host", "192.168.1.10", "--port", "5001", "--cert", "C:\\x\\server.crt"));
    assertEquals("192.168.1.10", c.host()); assertEquals(5001, c.port()); assertEquals(Path.of("C:\\x\\server.crt"), c.cert()); assertTrue(c.locked());
}
@Test void hostAloneUsesDefaults()     // ["--host","10.0.0.2"] → port 5000, default cert, locked
@Test void noArgsKeepsTodaysDefaults() // [] → localhost, 5000, default cert, not locked, warning null
@Test void badArgsUnlockWithWarning()  // ["--host","h","--port","abc"] and ["--port","1"] (no host) and ["--bogus"] → defaults, not locked, warning != null
```

`["--port","1"]` without `--host`: not locked, no warning (a port alone is allowed but does nothing to locking; use the given port).

- [ ] **Step 2: Run** `mvn -q test -Dtest=ClientConfigTest` — expected: compilation failure.
- [ ] **Step 3: Implement `ClientConfig`**; run the test — expected: PASS.
- [ ] **Step 4: Wire the GUI.**
  - `ChatApp.start`: `ClientConfig config = ClientConfig.fromArgs(getParameters().getRaw());` and pass it to `LoginView`.
  - `LoginView`: initialise the host/port/cert fields from `config`. When `locked`, hide `address` and `certField` (`setVisible(false)` + `setManaged(false)`) and show a muted label `Máy chủ: <host>:<port> — chạy lại connect.bat để đổi`. Show `config.warning()` in the error label at start.
  - Register mode: a `Hyperlink` under the button toggles between `Chưa có tài khoản? Đăng ký` and `Đã có tài khoản? Đăng nhập`. In register mode the welcome text is `Tạo tài khoản mới`, the button text is `Đăng ký`, and a `PasswordField` `Nhập lại mật khẩu` is shown. Before connecting, check the normalized name with `AccountRules.validUsername` (→ `INVALID_USERNAME_MESSAGE`), `validPassword` (→ `WEAK_PASSWORD_MESSAGE`) and equality with the confirmation (→ `Mật khẩu nhập lại không khớp`). Then the same worker flow as login, calling `register` instead of `login`; success calls `onLogin` exactly like login. Clear both password fields and their `char[]` copies as the login path does. The button restores its mode-specific text after a failure.
- [ ] **Step 5: Verify manually** (`mvn -q package -DskipTests`, start the server from `run-server.bat`):
  1. `java --enable-native-access=ALL-UNNAMED -jar target\secure-tcp-chat.jar` shows today's fields with `localhost`.
  2. Adding `--host 127.0.0.1 --cert certificates\client\server.crt` hides them and shows `Máy chủ: 127.0.0.1:5000 — …`.
  3. Register `dung` → chat screen opens; a second window logged in as `an` gets `dung` in its list; `config\users.properties` gains a `dung=pbkdf2$600000$...` line.
  4. Mismatched confirmation and username `a` show the client-side messages without contacting the server (no new line in the server log).
- [ ] **Step 6: Run** `mvn -q test` — expected: all PASS.
- [ ] **Step 7: Commit** `feat: add register mode and locked server settings to the login screen`

### Task 7: `connect.bat`, `.gitattributes`, `.gitignore`

**Files:**
- Create: `connect.bat` (repo root), `.gitattributes`
- Modify: `.gitignore`

**Interfaces:**
- Consumes: `ConnectCheck` exit codes (Task 5), GUI args `--host/--port/--cert` (Task 6).

- [ ] **Step 1: `.gitattributes`** with `*.bat text eol=crlf`. Then `git add --renormalize -- "*.bat"` (only `.bat`: this machine has `core.autocrlf=true`, renormalizing everything could rewrite unrelated files) so the existing `.bat` files are stored as CRLF in the index too. Check: `git ls-files --eol "*.bat"` shows `i/crlf` for all of them.
- [ ] **Step 2: `.gitignore`**: add `/secure-tcp-chat.jar` and `/client.properties` (`*.crt` is already ignored).
- [ ] **Step 3: Write `connect.bat`** following the spec's `connect.bat` steps 1–7, with these decisions:
  - Java: `%JAVA_HOME%\bin\java.exe` if it exists, else the first line of `where java`. `javaw.exe` comes from the same folder (`%%~dpJ`).
  - Jar: `secure-tcp-chat.jar` next to the script, else `target\secure-tcp-chat.jar`. Cert: `server.crt` next to the script, else `certificates\client\server.crt`. Expand the cert to an absolute path (`%%~fF`). Quote every path.
  - Remembered IP: `for /f "usebackq tokens=1,* delims==" %%A in ("client.properties") do if "%%A"=="server.host" set "LAST=%%B"`.
  - Run `"%JAVA%" -cp "%JAR%" com.example.securechat.client.ConnectCheck %IP% --cert "%CERT%" --save client.properties`, then branch with `if %ERRORLEVEL% EQU 0` and `EQU 1` via `goto` labels (no parenthesised blocks that use `%ERRORLEVEL%`).
  - Launch: `start "" "%JAVAW%" --enable-native-access=ALL-UNNAMED -jar "%JAR%" --host %IP% --port 5000 --cert "%CERT%"`, then `exit /b 0`.
  - All prompts and messages exactly as written in the spec, ASCII only.
- [ ] **Step 4: Verify manually** on the dev machine (server running, files only in `target\` and `certificates\client\`):
  1. Run `connect.bat`, type `127.0.0.1` → `Ket noi thanh cong…`, the GUI opens locked; run it again → prompt shows `[127.0.0.1]`, Enter works.
  2. Type `127.0.0.2` with nothing listening there → code 4 or 5 message, `Thu lai? (Y/n)` loops back.
  3. Rename `certificates\client\server.crt` temporarily → code 3 message; restore it.
  4. Copy the repo to a folder whose path contains spaces (`C:\Temp\Thu muc co dau cach\`), put the jar and `server.crt` next to `connect.bat`, run it → GUI opens.
  5. `git status` shows no jar, cert or `client.properties`.
- [ ] **Step 5: Commit** `feat: add connect.bat for client machines`

### Task 8: `setup.bat` LAN IP, README, old plan

**Files:**
- Modify: `setup.bat`, `README.md` (section `## 8. Chạy qua LAN`), `docs/superpowers/plans/2026-11-26-slide-gap-fixes.md` (Task 6 heading)

- [ ] **Step 1: Rewrite `setup.bat`** following the spec's "`setup.bat` (máy chủ)" steps 1–5:
  - Detect: `powershell -NoProfile -Command "(Get-NetRoute -DestinationPrefix 0.0.0.0/0 | Sort-Object RouteMetric | Select-Object -First 1 | Get-NetIPAddress -AddressFamily IPv4 | Select-Object -First 1).IPAddress"` captured with `for /f`. Validate typed input with PowerShell (`-match '^(\d{1,3}\.){3}\d{1,3}$'` and every octet ≤ 255); loop until it is valid.
  - SAN check when `certificates\server\server.p12` exists: PowerShell loads `certificates\client\server.crt` as `X509Certificate2`, takes the extension with OID `2.5.29.17`, and reports whether `Format($false)` contains the IP as a whole token. Contains → today's prompt (default no). Missing → `Chung chi hien tai khong co IP <ip>, can tao lai.` and `Tao lai chung chi? (Y/n): ` (default yes).
  - Pass `-AddIp '%SERVER_IP%'` to `./scripts/gen-certs.ps1`.
  - The final message is exactly the block in the spec, with absolute paths from `%~dp0`.
- [ ] **Step 2: Verify manually**: run `setup.bat`; `keytool -printcert -file certificates\client\server.crt` lists `IPAddress: <LAN IP>`; run it again and keep the IP → no regeneration offered by default; type a different valid IP → regeneration is the default.
- [ ] **Step 3: README** — rewrite section 8 as: server machine runs `setup.bat` then `run-server.bat` and allows TCP 5000 through the firewall; client machine downloads the repo zip, installs Java 17+, puts the received `secure-tcp-chat.jar` and `server.crt` next to `connect.bat`, runs it; when the server IP changes, rerun `setup.bat` and resend `server.crt`; keep a static IP or DHCP reservation. Add a short "Đăng ký tài khoản" paragraph (rules, accounts saved to `config/users.properties`; `git checkout -- config/users.properties` drops demo accounts).
- [ ] **Step 4: Old plan** — append ` (superseded by docs/superpowers/plans/2026-12-03-client-bundle-registration.md Task 8)` to the Task 6 heading in `2026-11-26-slide-gap-fixes.md`.
- [ ] **Step 5: Commit** `feat: add LAN IP to the certificate in setup.bat and document client setup`

### Task 9: Two-machine acceptance

**Files:**
- Modify: `docs/acceptance-log.md` (append a new dated section; keep earlier entries)

- [ ] **Step 1:** `mvn -q test` → record the test count and result.
- [ ] **Step 2:** Push the branch so the GitHub zip contains `connect.bat`. Run the spec's manual steps 1–6 ("Kiểm thử → Thủ công") with machine A as server and machine B with only Java 17 (no Maven), downloading the branch zip on B.
- [ ] **Step 3:** Record date, commit, and pass/fail per step in `docs/acceptance-log.md`; commit `docs: record LAN acceptance for registration and connect.bat`.
