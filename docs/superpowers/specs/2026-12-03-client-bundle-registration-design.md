# Client Bundle & Đăng ký tài khoản — Design

**Ngày:** 2026-12-03
**Nền tảng:** `main` tại `a3ef4b5` (Maven, Java 17, JavaFX, TLS 1.2/1.3 trên TCP thô, JSON mỗi dòng ≤ 4096 byte).
**Liên quan:** thay thế Task 6 của `docs/superpowers/plans/2026-11-26-slide-gap-fixes.md` (xem mục "Quan hệ với plan cũ").

## Mục đích

Hiện tại muốn chạy chat trên nhiều máy phải clone repo, có Maven, tự gõ host/port/đường dẫn `server.crt` trong màn hình đăng nhập, và chỉ dùng được 3 tài khoản cố định trong `config/users.properties`. Người dùng muốn:

- Một máy chạy server. Mỗi máy client chạy một file `.bat`, gõ IP máy chủ; nếu kết nối được thì mở GUI để đăng nhập hoặc đăng ký.
- Đăng ký chỉ gồm username + password; tài khoản mới được ghi thêm vào chính `config/users.properties`.
- Các bước được gói gọn: `setup.bat` trên máy chủ tạo sẵn thư mục `dist\client\` (jar + `certificates\client\server.crt` + `connect.bat`), copy một lần sang mỗi máy client. Máy client chỉ cần Java 17+, không cần Maven hay Internet. Chứng chỉ được copy thủ công (không trust-on-first-use).

## Goals / Non-goals / Anti-goals

- **Goals:** đăng ký tài khoản ngay trong GUI qua kết nối TLS hiện có; tự đăng nhập sau khi đăng ký; người đang online thấy tài khoản mới ngay; `connect.bat` kiểm tra kết nối thật (TCP + TLS + chứng chỉ) và báo lý do rõ ràng; bundle client tạo bằng một lệnh `setup.bat`.
- **Non-goals:** quên/đổi mật khẩu, email, xóa tài khoản, màn hình admin, đăng ký từ client console (`ClientMain`), tự mở firewall Windows (cần quyền admin), bundle cho macOS/Linux, tự dò server bằng UDP, cập nhật bundle tự động.
- **Anti-goals:** bất cứ thứ gì làm yếu kiểm tra TLS (trust-all, tắt hostname verification, TOFU); lưu hoặc log mật khẩu plaintext; làm hỏng tài khoản có sẵn (`an`, `binh`, `chi`), client console hay test hiện có.

## Approaches

**Đăng ký (đã chọn: 1)**
1. **Message `register` trong giao thức, cho phép ở trạng thái chưa xác thực như `login` — CHỌN.** Dùng lại TLS, `PasswordHasher`, throttle; người dùng làm mọi thứ trong GUI.
2. Tool CLI thêm tài khoản trên máy chủ (mở rộng `HashPasswordTool`). Loại: người dùng muốn đăng ký trong GUI.

**Kiểm tra kết nối trong `connect.bat` (đã chọn: 1)**
1. **Entry point Java trong jar: TCP connect + TLS handshake + kiểm tra chứng chỉ, không login — CHỌN.** Bắt được cả lỗi chứng chỉ sai IP, thiếu `server.crt`.
2. Ping cổng TCP (`Test-NetConnection`). Loại: báo "OK" rồi GUI vẫn lỗi chứng chỉ.
3. Tự dò server qua UDP broadcast. Loại: thêm code server + rule firewall UDP.

**Đóng gói (đã chọn: 1)**
1. **`setup.bat` copy jar đã shade + `server.crt` + `connect.bat` vào `dist\client\` — CHỌN.**
2. `maven-assembly-plugin` tạo zip. Loại: thêm cấu hình Maven, mà bước tạo chứng chỉ vẫn nằm ngoài Maven.

## Ràng buộc

- Giữ tư thế bảo mật theo slide: PBKDF2 (`PasswordHasher`, 600 000 vòng), lỗi login chung chung (`LOGIN_BAD_CREDENTIALS`), `LoginThrottle`, không log mật khẩu, mỗi dòng ≤ `Protocol.MAX_LINE_BYTES` (4096).
- Bundle chỉ cho Windows x64 (`pom.xml` dùng natives `windows-x86_64`), Java 17+.
- File `.bat` chỉ dùng ký tự ASCII, tiếng Việt không dấu như `setup.bat`, `run-gui.bat` hiện tại.
- Không đổi format `users.properties` (`username=pbkdf2$<vòng>$<salt>$<hash>`) để file cũ và `HashPasswordTool` vẫn dùng được.

## Thiết kế — Đăng ký tài khoản

### Giao thức
- `MessageType.REGISTER("register")`, client → server: `{"type":"register","username":"...","password":"..."}` (cùng field với `login`, dùng factory mới `ChatMessage.register(username, char[])`).
- `MessageType.REGISTER_RESULT("register_result")`, server → client: `{"type":"register_result","success":true,"clientId":7}` hoặc `{"type":"register_result","success":false,"content":"<thông báo tiếng Việt>"}`. Giống `login_result`: `content` là câu hiển thị thẳng cho người dùng, hằng số nằm trong `ClientHandler` (`REGISTER_*`), test so sánh với hằng số đó.
- Thành công = **đã đăng nhập luôn trên cùng kết nối** (quyết định của người viết): server không chờ client gửi `login` lần nữa, tránh băm PBKDF2 lần hai và gửi lại mật khẩu. Sau `register_result` thành công, server chạy đúng phần hậu-đăng-nhập của `handleLogin` (`ClientHandler.java:180-199`): `markAuthenticated`, gửi `user_list`, `group_info`, phát `presence` và "… đã tham gia". Phần này tách thành hàm `completeLogin(session, username)` dùng chung.
- Ngay trước `presence`, server **broadcast một `user_list` mới** cho mọi phiên đã xác thực (kể cả phiên vừa đăng ký, nhận trùng một lần là vô hại), để "Phòng chung" và danh sách DM của người đang online có tài khoản mới (`ChatState.java:34` thay toàn bộ lobby + online khi nhận `USER_LIST`, nên an toàn khi nhận lại).
- `register` khi đã xác thực → `error` `ALREADY_AUTHENTICATED` (thêm `case REGISTER` cạnh `case LOGIN` ở `ClientHandler.java:223`). `handleUnauthenticated` (`ClientHandler.java:142`) chấp nhận `LOGIN` hoặc `REGISTER`.
- Mọi kết quả thất bại đều **đóng kết nối** như login thất bại (quyết định của người viết): đơn giản, GUI vốn mở kết nối mới cho mỗi lần bấm. `register` nằm trong cùng ngân sách `loginTimeout` 30 giây.

### Thông báo kết quả (`content` của `register_result`, đề xuất)
- `REGISTER_INVALID_USERNAME` = "Tên đăng nhập 2–20 ký tự, chỉ gồm a-z, 0-9, _"
- `REGISTER_WEAK_PASSWORD` = "Mật khẩu cần từ 6 đến 128 ký tự"
- `REGISTER_TAKEN` = "Tên đăng nhập đã tồn tại"
- `REGISTER_THROTTLED` = "Đăng ký quá nhiều lần, thử lại sau"
- `REGISTER_FULL` = "Máy chủ đã đủ số tài khoản tối đa"
- `REGISTER_FAILED` = "Không lưu được tài khoản, thử lại sau"

### Quy tắc (đề xuất)
- **Username:** sau `UserStore.normalize` (trim + lowercase) phải khớp `^[a-z0-9_]{2,20}$`. Lý do: `:` sẽ phá id `dm:<a>:<b>` (`ConversationIds.java:19`), `|` trùng ký tự nối khóa trong `LoginThrottle.key`, `= : # ! \` và khoảng trắng là ký tự đặc biệt của `.properties`; `MainView.java:60` đã thay ký tự lạ khi đặt tên thư mục cache, nhưng chỉ ASCII thì tên thư mục và khóa file luôn giống hệt username. Tối thiểu 2 để khớp tài khoản mẫu `an`. Quy tắc chỉ áp cho đăng ký; login không đổi.
- **Password:** 6–128 ký tự (đếm `char`), không quy định độ phức tạp. 6 khớp mức tối thiểu mật khẩu keystore trong `setup.bat`; 128 chặn chuỗi vô lý. Không trim mật khẩu.
- **Trùng tên:** không phân biệt hoa thường (khóa đã normalize).
- **Giới hạn số tài khoản: 80** (quyết định của người viết, phát hiện khi đọc code). `user_list` gửi mọi tài khoản trong `members` và người online trong `onlineUsers` trên một dòng; `sendChecked` (`ClientHandler.java:289`) thay dòng quá 4096 byte bằng `error MESSAGE_TOO_LARGE`, tức là roster sẽ hỏng với mọi người. Mỗi tên tối đa 20 ký tự tốn ~23 byte × 2 danh sách ≈ 46 byte → 80 tài khoản ≈ 3 700 byte, còn dư cho phần khung JSON.
- **Lộ thông tin:** `REGISTER_TAKEN` cho biết username tồn tại, khác với lỗi login chung chung. Chấp nhận được vì: đăng ký nào cũng là "oracle" như vậy nếu muốn báo lỗi hữu ích; danh sách mọi tài khoản đã gửi công khai cho mọi người đăng nhập qua `user_list`; số lần thử bị giới hạn theo IP. Login vẫn giữ lỗi chung chung và `dummyHash`.
- **Throttle theo IP:** mỗi message `register` (thành công, sai định dạng hay trùng tên) tính một lần; 5 lần trong 10 phút thì khóa IP đó 10 phút. Hiện thực bằng một instance `LoginThrottle` thứ hai trong `ServerOptions` (field `registerThrottle`, `LoginThrottle.registerDefaults()`) với username cố định `"*register*"` → khóa theo IP; gọi `recordFailure` cho mọi lần thử. Các constructor hiện có của `ServerOptions` giữ nguyên chữ ký và dùng `registerDefaults()`, để test cũ không phải sửa. Mục đích: chặn spam tài khoản và chặn dùng PBKDF2 làm DoS CPU. Đăng ký không ảnh hưởng bộ đếm login.
- **Log:** `[PASS] Registered: client <id>` / `[BLOCK] Register rejected (<lý do ngắn>): client <id>`. Không log mật khẩu; xóa mảng `char[]` và `message.setPassword(null)` như `handleLogin`.

### Thứ tự xử lý trên server
1. Kiểm tra throttle IP (đã khóa → `REGISTER_THROTTLED`, đóng).
2. Kiểm tra định dạng username và password (lỗi → thông báo tương ứng, đóng; vẫn tính một lần vào throttle).
3. Băm PBKDF2 **bên ngoài khóa** (tốn ~0,5 s).
4. `UserStore.register(username, encoded)` trong khóa: trùng → `TAKEN`; đủ 80 → `FULL`; ghi file thất bại → `FAILED` (map không đổi, log cảnh báo kèm tên lớp exception).
5. `registry().tryClaimUsername` (luôn thành công với tên vừa tạo, nhưng vẫn kiểm tra) → `completeLogin`.

### `UserStore` có thể ghi
- Map đổi sang `ConcurrentHashMap`; `usernames()` vẫn trả list đã sắp xếp; thêm `boolean exists(String)` để `ChatServer.canAccess` và kiểm tra thành viên nhóm (`ClientHandler.java:259`) không phải sắp xếp cả danh sách.
- `UserStore.load(path)` nhớ `path` → store **có lưu file**. `UserStore.of(map)` → store **chỉ trong bộ nhớ**, `register` vẫn chạy nhưng không ghi file (test cũ dùng `of` không đổi).
- `RegisterOutcome register(String username, String encodedHash)` (enum `CREATED, TAKEN, FULL, FAILED`): `synchronized` trên một lock riêng; kiểm tra trùng → kiểm tra giới hạn → ghi file → chỉ khi ghi xong mới `put` vào map. Hai luồng đăng ký cùng tên: luồng sau nhận `TAKEN`.
- Ghi file: dựng lại toàn bộ nội dung từ map, mỗi dòng `username=hash`, sắp xếp theo username, UTF-8, `\n`; ghi vào file tạm cùng thư mục (`users.properties.<uuid>.tmp`), rồi `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`; nếu `AtomicMoveNotSupportedException` thì move thường với `REPLACE_EXISTING`. Lỗi giữa chừng → xóa file tạm. Không dùng `Properties.store` (thêm dòng ngày giờ, thứ tự ngẫu nhiên). Comment trong file gốc sẽ mất — file hiện tại không có comment.
- Giới hạn 80 là hằng số `UserStore.MAX_USERS`, constructor package-private nhận giới hạn khác để test.

### `users.properties` và git (đề xuất)
Sau mỗi buổi demo `config/users.properties` sẽ hiện "modified" trong `git status`. Đề xuất: đổi tên file đang track thành `config/users.example.properties` (giữ 3 tài khoản mẫu), thêm `config/users.properties` vào `.gitignore`; `setup.bat` và `run-server.bat` copy file mẫu sang `users.properties` nếu chưa có. Runtime vẫn đúng ý người dùng: tài khoản cũ và mới nằm chung `config/users.properties`. Nếu người dùng muốn giữ file đang track thì bỏ bước này (xem "Câu hỏi mở").

### Client
- `ChatClient.register(username, char[])`: giống `login()` (`ChatClient.java:102`) nhưng chờ `REGISTER_RESULT`. Hai hàm dùng chung vòng chờ, tham số hóa theo `MessageType`.
- `LoginView` có hai chế độ chuyển bằng link dưới nút: "Chưa có tài khoản? Đăng ký" / "Đã có tài khoản? Đăng nhập". Chế độ Đăng ký thêm ô "Nhập lại mật khẩu" (chỉ kiểm tra phía client, không gửi đi — quyết định của người viết) và kiểm tra trước cùng quy tắc username/password để báo lỗi sớm; server vẫn là nơi quyết định. Thành công → gọi `onLogin` giống đăng nhập.
- Quy tắc kiểm tra đặt trong một lớp thuần Java dùng chung cho server và GUI: `common/AccountRules` (`validUsername`, `validPassword`, hằng số độ dài).
- `ClientMain` (console) không đổi.

## Thiết kế — Cấu hình client và `connect.bat`

### `client.properties`
- Vị trí: cùng thư mục với jar đang chạy, tìm bằng `GuiLauncher.class.getProtectionDomain().getCodeSource().getLocation()`; nếu nguồn không phải file `.jar` (chạy từ IDE, `target/classes`) thì không đọc file cấu hình.
- Khóa: `server.host` (bắt buộc để có hiệu lực), `server.port` (mặc định `5000`), `server.cert` (mặc định `certificates/client/server.crt`, đường dẫn tương đối tính từ thư mục chứa `client.properties`).
- Lớp thuần Java `client/ClientConfig` (record `host, port, cert, locked`) với `static ClientConfig resolve(String[] args, Path configFile)`. Thứ tự ưu tiên: tham số dòng lệnh `--host --port --cert` > `client.properties` > mặc định (`localhost`, `5000`, `certificates/client/server.crt` theo thư mục làm việc — đúng hành vi hiện tại).
- `locked = true` khi host đến từ tham số hoặc từ file cấu hình. Khi đó `LoginView` ẩn ô Máy chủ / Cổng / Chứng chỉ server (`LoginView.java:21-23` và hàng chọn file) và hiện một dòng chữ nhỏ "Máy chủ: 192.168.1.10:5000 — chạy lại connect.bat để đổi". Khi `locked = false` giao diện giữ như hiện tại.
- `ChatApp.start` đọc `getParameters().getRaw()` và truyền `ClientConfig` vào constructor `LoginView`. File cấu hình sai (port không phải số…) → bỏ qua file, hiện ô nhập như cũ kèm cảnh báo trong ô lỗi.
- Developer: `run-gui.bat` chạy `target\secure-tcp-chat.jar`, không có `target\client.properties` → vẫn thấy ô nhập với `localhost`. Chạy từ IDE không đọc file cấu hình.

### Entry point kiểm tra kết nối
- Lớp `com.example.securechat.client.ConnectCheck`, chạy bằng `java -cp secure-tcp-chat.jar com.example.securechat.client.ConnectCheck <host> [--port 5000] [--cert certificates\client\server.crt] [--save client.properties]`.
- Làm: `TlsContexts.client(cert)` → `new ChatClient(ctx).connect(host, port, Protocol.CONNECT_TIMEOUT_MS)` (TCP + handshake + kiểm tra chuỗi, hạn dùng, hostname/IP) → đóng ngay, không login. Server sẽ log `[PASS] TLS authenticated` rồi `connection closed` — chấp nhận được. Thành công và có `--save` thì ghi `server.host`/`server.port` (giữ khóa khác nếu file đã có), ghi file tạm rồi move.
- In ra stdout **tiếng Việt không dấu** (tránh lỗi code page console; quyết định của người viết), một dòng, rồi thoát với mã:
  - `0` "Ket noi thanh cong toi <host>:<port> (<TLSv1.3>)."
  - `2` tham số sai: "Dia chi IP/cong khong hop le."
  - `3` thiếu/không đọc được chứng chỉ: "Khong tim thay certificates\client\server.crt. Hay copy lai thu muc client tu may chu."
  - `4` không tới được (connection refused, no route, unknown host): "Khong ket noi duoc toi <host>:<port>. Kiem tra IP, server da chay chua, firewall may chu da mo cong <port> chua."
  - `5` hết thời gian TCP hoặc handshake: "Het thoi gian cho. May chu khong tra loi (sai IP hoac bi firewall chan)."
  - `6` chứng chỉ không chứa IP/tên này: "Chung chi cua may chu khong co IP <host>. Chay lai setup.bat tren may chu voi dung IP roi copy lai server.crt."
  - `7` chứng chỉ không tin cậy hoặc hết hạn (server khác, đã tạo lại cert): "Chung chi khong khop voi may chu nay hoac da het han. Copy lai server.crt moi tu may chu."
  - `8` lỗi TLS khác: "Loi TLS: <tên lớp exception>."
  - `9` không ghi được `client.properties`: "Khong ghi duoc client.properties: <ly do>."
  - `1` để dành cho lỗi của chính JVM (ví dụ `UnsupportedClassVersionError` khi Java < 17).
- Phân loại dựa trên chuỗi `cause` của exception: `ConnectException`/`NoRouteToHostException`/`UnknownHostException` → 4; `SocketTimeoutException` → 5; `CertificateExpiredException`/`CertificateNotYetValidException` hoặc `CertPathValidatorException`/`SunCertPathBuilderException` → 7; `CertificateException` có thông điệp "No subject alternative" / "No name matching" → 6 (phụ thuộc thông điệp của JDK nên phải có test với `TestCerts.wrongHostP12`); còn lại `SSLException` → 8. Hàm phân loại `static int classify(Throwable)` tách riêng để test.

### `connect.bat` (nằm trong repo tại `scripts/client/connect.bat`, được copy vào bundle)
1. `cd /d "%~dp0"`. Tìm Java: `%JAVA_HOME%\bin\java.exe` nếu có, không thì `where java`. Không thấy → "Khong tim thay Java. Hay cai Java 17 tro len (vi du Eclipse Temurin 17) roi chay lai." + `pause`, thoát.
2. Đọc `server.host` cũ từ `client.properties` (`for /f "tokens=1,* delims==" ...`).
3. Hỏi: `Nhap dia chi IP may chu [192.168.1.10]: ` (Enter = dùng IP đã nhớ; chưa có IP nhớ mà để trống thì hỏi lại).
4. Chạy `ConnectCheck <ip> --save client.properties`. Mã 1 → "Khong chay duoc Java. Can Java 17 tro len (go: java -version)."
5. Mã ≠ 0: Java đã in lý do; hỏi `Thu lai? (Y/n): `; `n` thì thoát với mã lỗi, còn lại quay về bước 3.
6. Mã 0: "Dang mo giao dien..." rồi `start "" javaw --enable-native-access=ALL-UNNAMED -jar secure-tcp-chat.jar` (javaw cùng thư mục với java tìm được) và đóng cửa sổ console.

## Thiết kế — `setup.bat` và bundle

### `setup.bat` (máy chủ)
1. Dò IPv4 LAN: PowerShell `Get-NetRoute -DestinationPrefix 0.0.0.0/0` (metric nhỏ nhất) → `Get-NetIPAddress -InterfaceIndex ... -AddressFamily IPv4`. Hiện `IP LAN cua may chu: 192.168.1.10`, hỏi `Nhan Enter de dung, hoac go IP khac: `. Không dò được → bắt người dùng gõ; gõ sai định dạng IPv4 → hỏi lại.
2. Nếu `certificates\server\server.p12` đã có: đọc SAN của `certificates\client\server.crt` (PowerShell `X509Certificate2`, extension `2.5.29.17`). Có IP rồi → hỏi như cũ (mặc định **không** tạo lại). Chưa có IP → báo "Chung chi hien tai khong co IP x, can tao lai" và mặc định **tạo lại** (`Y/n`).
3. Tạo chứng chỉ: như hiện tại, thêm `-AddIp <ip>` khi gọi `scripts/gen-certs.ps1`.
4. Copy `config\users.example.properties` → `config\users.properties` nếu chưa có (nếu chấp nhận đề xuất ở trên).
5. `mvn -q package -DskipTests`.
6. Dựng lại `dist\client\` từ đầu (xóa thư mục cũ rồi copy, để không sót file cũ), ghi sẵn `client.properties` với `server.host=<ip>` để `connect.bat` gợi ý ngay.
7. In: "Da tao dist\client. Copy ca thu muc nay sang tung may client, chay connect.bat. Nho mo cong 5000 tren firewall may chu."

### Bố cục `dist\client\`
```
dist\client\
  connect.bat
  secure-tcp-chat.jar
  client.properties                 (server.host=<ip>, server.port=5000)
  HUONG-DAN.txt                     (5-6 dong khong dau: can Java 17+, chay connect.bat)
  certificates\client\server.crt
```
`.gitignore` thêm `dist/`. Không có file bí mật nào trong bundle (`server.p12` chỉ nằm ở `certificates\server\`).

### Khi IP máy chủ thay đổi
Chạy lại `setup.bat` → tạo lại chứng chỉ (cặp khóa mới, mật khẩu keystore mới) và `dist\client\`. Trên mỗi máy client: copy lại ít nhất `certificates\client\server.crt` (hoặc cả thư mục), chạy `connect.bat`, gõ IP mới. Nếu chỉ gõ IP mới mà chưa copy cert, `connect.bat` báo mã 6 hoặc 7 với hướng dẫn trên. README khuyên đặt IP tĩnh/DHCP reservation cho máy chủ.

### Quan hệ với plan cũ
Task 6 của `2026-11-26-slide-gap-fixes.md` (dò IP mặc định, xác nhận, truyền `-AddIp`) được bao trọn trong bước 1–3 của `setup.bat` ở đây; khi viết plan mới, đánh dấu Task 6 là "superseded by 2026-12-03 design" thay vì làm riêng. Task 7 (nghiệm thu qua LAN) vẫn giữ, chạy bằng bundle mới.

## Kiểm thử

**Tự động (JUnit, dùng test support có sẵn):**
- `UserStoreTest`: `register` ghi file rồi `load` lại thấy tài khoản; tài khoản cũ còn nguyên và vẫn `verify` được; trùng tên khác hoa thường → `TAKEN`; vượt giới hạn (constructor giới hạn nhỏ) → `FULL`; thư mục không ghi được → `FAILED`, map không đổi, không còn file `.tmp`; nhiều luồng cùng đăng ký một tên → đúng một `CREATED`; nhiều tên khác nhau song song → file chứa đủ.
- `AccountRulesTest`: biên 1/2/20/21 ký tự, ký tự `: | = space` và chữ có dấu bị từ chối; password 5/6/128/129.
- Server end-to-end (lớp mới `ChatServerRegisterTest` theo kiểu `ChatServerLoginTest` / `ServerFeatureTestSupport`, `RawTlsClient`): register thành công nhận `register_result` rồi `user_list` có tên mới; người đang online nhận `user_list` mới và `presence`; đăng xuất rồi `login` bằng tài khoản mới thành công; trùng tên/sai quy tắc → thông báo đúng hằng số và kết nối bị đóng; lần thứ 6 trong cửa sổ → `REGISTER_THROTTLED` (dùng `MutableClock`); `register` sau khi đã đăng nhập → `ALREADY_AUTHENTICATED`; `LogCapture` không chứa mật khẩu.
- `ChatClientTest`: `register()` trả `register_result` từ `ControlledTlsServer`.
- `ConnectCheckTest`: chạy `ConnectCheck` như hàm (tách `static int run(String[] args, PrintStream out)` khỏi `main` để không gọi `System.exit`): server thật với `TestCerts.serverP12` → 0 và ghi `client.properties`; cổng đóng → 4; listener không trả lời handshake → 5; `wrongHostP12` → 6; `untrustedP12`/`expiredP12` → 7; cert không tồn tại → 3; tham số sai → 2.
- `ClientConfigTest`: tham số thắng file, file thắng mặc định, file thiếu `server.host` → không khóa, port sai → bỏ file, cert tương đối tính theo thư mục file.
- Toàn bộ test cũ (`mvn -q test`) phải xanh, đặc biệt `UserStoreTest`, `ChatServerLoginTest`, `CriteriaEndToEndTest`.

**Thủ công (ghi vào `docs/acceptance-log.md`):**
1. Máy A: `setup.bat` → kiểm tra `keytool -printcert -file certificates\client\server.crt` có `IPAddress: <IP LAN>`; `dist\client\` đúng bố cục; `run-server.bat`.
2. Máy B (chỉ có Java 17, không Maven): copy `dist\client`, chạy `connect.bat`: Enter với IP gợi ý → GUI mở, không thấy ô Máy chủ/Cổng/Chứng chỉ.
3. Đăng ký tài khoản mới trên máy B → vào thẳng màn hình chat; máy A (đang đăng nhập `an`) thấy tài khoản mới trong danh sách; `config\users.properties` có dòng mới dạng `pbkdf2$...`; khởi động lại server, tài khoản mới vẫn đăng nhập được.
4. Các lỗi của `connect.bat`: gõ sai IP (mã 4/5), tắt server (mã 4), xóa `server.crt` (mã 3), tạo lại cert trên A nhưng không copy sang B (mã 7).
5. `run-gui.bat` trên máy dev vẫn hiện ô nhập với `localhost`.
6. Chạy `connect.bat` trên máy chỉ có JDK/JRE 17 đúng bản 17 (không phải 21) để xác nhận cờ `--enable-native-access=ALL-UNNAMED` (đang dùng trong `run-gui.bat`) được Java 17 chấp nhận; nếu không, `connect.bat` bỏ cờ này.

## Phần để builder tự quyết
- Bố cục chính xác của link chuyển chế độ Đăng nhập/Đăng ký và CSS (theo `zalo.css` hiện có).
- Tên hàm nội bộ ngoài các tên đã nêu ở trên.

## Quyết định của người viết (người dùng có thể sửa)
- Đăng ký thành công = đăng nhập luôn ở phía server (không gửi `login` lần hai).
- Đăng ký thất bại đóng kết nối, giống login thất bại.
- Username `^[a-z0-9_]{2,20}$`, password 6–128, giới hạn 80 tài khoản vì `user_list` phải vừa 4096 byte.
- Throttle đăng ký: 5 lần / 10 phút / IP, khóa 10 phút.
- GUI có ô "Nhập lại mật khẩu" (chỉ phía client).
- `ConnectCheck` in tiếng Việt không dấu; mã thoát 0, 2–9, mã 1 dành cho JVM.
- `setup.bat` ghi sẵn `client.properties` trong bundle; mặc định tạo lại chứng chỉ khi SAN thiếu IP mới.
- `client.properties` chỉ đọc cạnh jar; chạy từ IDE không đọc.

## Câu hỏi mở
1. `config/users.properties` có ngừng track trong git (đổi file mẫu thành `config/users.example.properties` + `.gitignore`) không, hay giữ track và chấp nhận file "modified" sau demo? Mặc định đề xuất: ngừng track.
2. Giới hạn 80 tài khoản có đủ cho lớp/buổi demo không? Nếu cần nhiều hơn, phải đổi `user_list` (chia nhiều dòng), là thay đổi giao thức lớn hơn thiết kế này.
