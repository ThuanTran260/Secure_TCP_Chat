# Secure TCP Chat (Java)

Ứng dụng chat nhiều người qua TCP, mọi dữ liệu mã hóa bằng **TLS 1.2/1.3**, giao diện **JavaFX kiểu Zalo**: chat riêng, nhóm, kết bạn, hồ sơ và ảnh đại diện, emoji, gửi file/ảnh/video, tin nhắn thoại, lịch sử. Dữ liệu lưu bằng file JSON (mặc định) hoặc MySQL.

**Mục lục:** [1. Chạy nhanh](#1-chạy-nhanh-trên-một-máy) · [2. Chạy qua LAN](#2-chạy-qua-mạng-lan) · [3. Tài khoản](#3-tài-khoản) · [4. MySQL](#4-chạy-với-mysql-tùy-chọn) · [5. Kiểm thử](#5-kiểm-thử) · [6. Lỗi thường gặp](#6-lỗi-thường-gặp) · [7. Chạy bằng lệnh](#7-chạy-bằng-lệnh-không-dùng-bat) · [8. Kỹ thuật và bảo mật](#8-kỹ-thuật-và-bảo-mật) · [Tài liệu thêm](#tài-liệu-thêm)

## 1. Chạy nhanh trên một máy

**Cần có:** Windows, JDK 17 trở lên (`java` và `keytool` trong `PATH`), Maven 3.9+. Lần build đầu cần Internet để Maven tải thư viện.

1. **Bấm đúp `setup.bat`** (chỉ làm một lần). Nhấn Enter để dùng IP gợi ý, rồi đặt mật khẩu keystore (ít nhất 6 ký tự, **hãy nhớ**). Script tạo chứng chỉ và build `target\secure-tcp-chat.jar`.
2. **Bấm đúp `run-server.bat`**, nhập mật khẩu keystore. Giữ cửa sổ này mở; dừng server bằng Ctrl+C.
3. **Bấm đúp `run-gui.bat`** hai lần để mở hai cửa sổ chat, đăng nhập hai tài khoản khác nhau. Script tự build lại nếu code mới hơn jar.
4. Chọn người kia ở cột trái và nhắn tin.

**Tài khoản demo** (chỉ dùng cho bài thực hành):

| Username | Password |
| --- | --- |
| `an` | `An@12345` |
| `binh` | `Binh@12345` |
| `chi` | `Chi@12345` |

Ba tài khoản này được server kết bạn sẵn với nhau ở lần chạy đầu, nên chat riêng được ngay. Tài khoản mới đăng ký phải kết bạn trước khi chat riêng (nút **Thêm bạn**).

## 2. Chạy qua mạng LAN

Một máy chạy server, các máy khác chỉ cần Java để mở giao diện.

**Máy chủ** (cần JDK và Maven):

1. Bấm đúp `setup.bat`, chấp nhận hoặc gõ IP LAN của máy. Nếu chứng chỉ chưa có IP này, script tạo lại (đặt mật khẩu keystore mới).
2. Mở cổng 5000 trên firewall (PowerShell chạy bằng quyền Administrator):
   ```powershell
   New-NetFirewallRule -DisplayName "Secure Chat 5000" -Direction Inbound -Protocol TCP -LocalPort 5000 -Action Allow
   ```
3. Bấm đúp `run-server.bat`.
4. Gửi cho mỗi máy client **2 file**: `target\secure-tcp-chat.jar` và `certificates\client\server.crt`. **Không bao giờ** gửi `server.p12` hay mật khẩu keystore.

**Máy client** (chỉ cần Java 17+, không cần Maven hay Internet):

1. Tải ZIP của repo (GitHub: *Code → Download ZIP*) và giải nén.
2. Đặt `secure-tcp-chat.jar` và `server.crt` cạnh `connect.bat`.
3. Bấm đúp `connect.bat`, gõ IP máy chủ. Script kiểm tra kết nối TLS, nhớ IP vào `client.properties` rồi mở giao diện. Lần sau chỉ cần nhấn Enter để dùng lại IP cũ.

**Khi IP máy chủ thay đổi:** chạy lại `setup.bat` trên máy chủ, gửi lại `server.crt` mới cho mọi client (jar chỉ gửi lại khi code đổi), rồi client chạy `connect.bat` với IP mới. Nên đặt IP tĩnh hoặc DHCP reservation cho máy chủ để khỏi phải làm việc này.

## 3. Tài khoản

- **Đăng ký trong giao diện:** ở màn hình đăng nhập, chọn **Chưa có tài khoản? Đăng ký**.
  - Tên đăng nhập 2–20 ký tự `a-z`, `0-9`, `_` (chữ hoa tự chuyển thành chữ thường); mật khẩu 6–128 ký tự.
  - Tối đa 80 tài khoản. Mỗi IP được thử đăng ký 5 lần trong 10 phút, quá thì bị khóa 10 phút.
- **Nơi lưu:** chế độ JSON lưu vào `config/users.properties` trên máy chủ, chỉ chứa hash PBKDF2 (`username=pbkdf2$<vòng lặp>$<salt>$<hash>`), không có mật khẩu gốc. Muốn trả về 3 tài khoản mẫu sau khi demo: `git checkout -- config/users.properties`.
- **Thêm tài khoản bằng tay:** xem `HashPasswordTool` ở [mục 7](#7-chạy-bằng-lệnh-không-dùng-bat).

## 4. Chạy với MySQL (tùy chọn)

Cần MySQL Server 8 trở lên. Tài khoản, bạn bè, hồ sơ, nhóm, lịch sử và metadata file được lưu trong database; nội dung file đính kèm vẫn nằm trên đĩa, trong `data-mysql/files/`.

0. **Cài MySQL Server và MySQL Workbench** trên máy chạy server chat. Hướng dẫn từng bước và cách kiểm tra MySQL đang chạy: [`docs/mysql.md`](docs/mysql.md#cài-mysql-server-làm-một-lần).
1. **Tạo database (một lần):** mở `scripts/mysql-setup.sql` trong MySQL Workbench bằng `root`, đổi `DOI_MAT_KHAU_NAY` thành mật khẩu của bạn **trước khi** chạy. Script tạo `securechat`, `securechat_test` và user `chatapp`.
2. **(Tùy chọn) Chuyển dữ liệu JSON cũ** bằng `DbImportTool`, **trước** lần chạy server MySQL đầu tiên. Xem [`docs/mysql.md`](docs/mysql.md).
3. **Bấm đúp `run-server-mysql.bat`**, nhập mật khẩu keystore rồi mật khẩu `chatapp`. Client kết nối như bình thường (mục 1 hoặc 2).

Ở lần chạy đầu, server nạp các tài khoản trong `config/users.properties` vào database; sau đó tài khoản chỉ nằm trong database. Quy tắc sao lưu và tránh mất dữ liệu: [`docs/mysql.md`](docs/mysql.md).

## 5. Kiểm thử

```powershell
mvn -q test
```

Tổng cộng **813 test**, đếm từ `target/surefire-reports`; nên dùng `mvn -q clean test` để xóa báo cáo cũ trước khi đếm. Nếu không đặt biến môi trường MySQL thì **139 test MySQL được bỏ qua** và 674 test còn lại vẫn chạy.

Muốn chạy cả test MySQL, đặt ba biến sau. Tên database phải kết thúc bằng `_test`, vì các test này **xóa và tạo lại bảng**:

```powershell
$env:CHAT_TEST_DB_URL = "jdbc:mysql://localhost:3306/securechat_test"
$env:CHAT_TEST_DB_USER = "chatapp"
$env:CHAT_TEST_DB_PASSWORD = "<mật-khẩu-chatapp>"
mvn -q clean test
```

Test chạy ở chế độ tắt tiếng (`-Dsecurechat.mute=true` trong `pom.xml`): trình phát video không mở loa. Muốn mở GUI không tiếng, thêm cờ này vào lệnh `java`.

**TC01–TC06 (slide 35) và test tự động tương ứng:**

| TC | Kịch bản | Kỳ vọng | Test tự động |
| --- | --- | --- | --- |
| TC01 | an/binh/chi đăng nhập, an gửi tin | Cả ba thấy `[an] ...` | `ChatServerChatTest.tc01_broadcastReachesAllThree`, `ChatServerLoginTest.tc01_validLoginGetsClientId` |
| TC02 | Đăng nhập sai password | `Username hoặc Password không đúng`, log `[BLOCK] Login failed`, server đóng kết nối | `ChatServerLoginTest.tc02_wrongPasswordRejectedAndClosed` |
| TC03 | Kết nối bằng IP/host không có trong SAN | Client từ chối: `Chứng chỉ server không hợp lệ: ...` | `ChatClientTest.tc03_wrongHostCertRejected` |
| TC04 | Chứng chỉ hết hạn / không tin cậy | Client từ chối ở bước handshake | `ChatClientTest.tc04_expiredCertRejected`, `ChatClientTest.tc04_untrustedCertRejected` |
| TC05 | TCP thường (không TLS) gửi JSON login | Log `[BLOCK] TLS handshake failed`, không có JSON trả về | `ChatServerLoginTest.tc05_plainTcpIsRejected` |
| TC06 | Một client thoát đột ngột | Client còn lại thấy `* <tên> đã rời phòng` và vẫn chat được | `ChatServerChatTest.tc06_abruptDisconnect` |

Kết quả chạy tay: [`docs/acceptance-log.md`](docs/acceptance-log.md) (TC01–TC06) và [`docs/acceptance-zalo.md`](docs/acceptance-zalo.md) (giao diện, media, bạn bè, nhóm). Bảng 11 tiêu chí chấm (P2P, Group, File, ...) nằm trong [`docs/features.md`](docs/features.md#tiêu-chí-chấm-và-test-tự-động).

## 6. Lỗi thường gặp

- **`connect.bat` báo lỗi chứng chỉ:** IP vừa gõ không có trong chứng chỉ, hoặc client đang giữ `server.crt` cũ. Chạy lại `setup.bat` trên máy chủ với đúng IP và gửi lại `server.crt`.
- **Không kết nối được / hết thời gian chờ:** server chưa chạy, cổng 5000 chưa mở trên firewall, hoặc hai máy không cùng mạng.
- **Lỗi Maven thiếu plugin (ví dụ `maven-resources-plugin`) trên máy không có Internet:** máy client hãy dùng `connect.bat` với jar nhận từ máy chủ, không cần Maven. Máy cần build thì chạy Maven một lần khi có mạng.
- **`Thiếu CHAT_CERT_PASSWORD`:** gặp khi tự chạy lệnh `java`; đặt `$env:CHAT_CERT_PASSWORD` trước (các file `.bat` tự hỏi mật khẩu).
- **`Public Key Retrieval is not allowed` (MySQL):** xem cuối [`docs/mysql.md`](docs/mysql.md).
- **Video/âm thanh không phát:** thư viện FFmpeg đi kèm chỉ dành cho Windows x86_64.

## 7. Chạy bằng lệnh (không dùng .bat)

```powershell
$env:CHAT_CERT_PASSWORD = "<mật-khẩu-keystore>"
./scripts/gen-certs.ps1                 # tạo chứng chỉ; thêm -AddIp <IP LAN> để chạy qua LAN
mvn package                             # chạy test rồi tạo target/secure-tcp-chat.jar; -DskipTests để bỏ qua test
java -cp target/secure-tcp-chat.jar com.example.securechat.server.ServerMain
java -jar target/secure-tcp-chat.jar    # giao diện (hoặc: mvn javafx:run)
java -cp target/secure-tcp-chat.jar com.example.securechat.client.ClientMain localhost 5000   # client console
```

- **`gen-certs.ps1`:** tạo `certificates/server/server.p12` (keystore của server, RSA 2048, hiệu lực 365 ngày, SAN `localhost`, `127.0.0.1`) và `certificates/client/server.crt` (chứng chỉ client tin cậy). Tham số khác: `-OutDir`, `-StartDate`.
- **Tham số `ServerMain`:**
  - `--port` (mặc định `5000`), `--keystore` (`certificates/server/server.p12`), `--users` (`config/users.properties`)
  - `--data` (`data/`, hoặc `data-mysql/` khi dùng MySQL)
  - `--storage json|mysql`; với MySQL thêm `--db-url` (`jdbc:mysql://localhost:3306/securechat`), `--db-user` (`chatapp`) và biến môi trường `CHAT_DB_PASSWORD`
  - Log ghi ra stderr; muốn lưu vào file thì thêm `2> server.log`.
- **Client console:** `ClientMain [host] [port] [--cert <server.crt>]`. Gõ tin rồi Enter để gửi vào phòng chung, `/quit` để thoát. Client này cũng đọc được stdin dạng pipe, tiện cho test tự động.
- **`HashPasswordTool`:** chạy `java -cp target/secure-tcp-chat.jar com.example.securechat.server.HashPasswordTool`, nhập mật khẩu, tool in ra một dòng `pbkdf2$...`. Thêm `ten_moi=<dòng đó>` vào `config/users.properties` rồi khởi động lại server.
- **Nền tảng:** jar đã gồm JavaFX và thư viện native của nền tảng lúc build; sang hệ điều hành/kiến trúc khác thì build lại.

## 8. Kỹ thuật và bảo mật

- **Giao thức:** JSON UTF-8, mỗi dòng một message, tối đa 4096 byte/dòng. Server dùng `SSLServerSocket` ở cổng `5000`, bind `0.0.0.0`, mỗi client có một thread đọc và một thread ghi.
- **Mật khẩu:** lưu dạng PBKDF2, không lưu plaintext, không ghi ra log. Đăng nhập sai bị giới hạn theo cặp (IP, username): 5 lần sai trong 5 phút thì khóa 60 giây.
- **Chứng chỉ tự ký:** client chỉ tin đúng `server.crt` (không có chế độ "trust all") và kiểm tra hostname (SAN), chuỗi tin cậy, thời hạn. Hãy chuyển `server.crt` qua kênh đáng tin; có thể so fingerprint SHA-256 bằng `keytool -printcert -file server.crt`.
- **Hết hạn:** chứng chỉ có hiệu lực 365 ngày, hết hạn thì tạo lại và phát lại `server.crt`.
- **Không commit:** `server.p12`, `*.key`, `*.jks`, `*.pfx`, `certificates*/`, `data/`, mật khẩu (đã có trong `.gitignore`). Ai có keystore kèm mật khẩu là giả mạo được server.
- **Chưa làm:** kiểm tra thu hồi chứng chỉ (OCSP/CRL), client certificate (mTLS).

## Tài liệu thêm

- [`docs/features.md`](docs/features.md): chi tiết giao diện, video/âm thanh, bạn bè, hồ sơ, album, nhóm, các message của giao thức, bảng tiêu chí chấm.
- [`docs/mysql.md`](docs/mysql.md): `DbImportTool`, quy tắc sao lưu để không mất dữ liệu, xem ERD, xử lý lỗi MySQL. Câu lệnh SQL cho demo: [`docs/mysql-lenh-co-ban.txt`](docs/mysql-lenh-co-ban.txt).
- [`docs/acceptance-log.md`](docs/acceptance-log.md), [`docs/acceptance-zalo.md`](docs/acceptance-zalo.md): kết quả kiểm tra bằng tay.
- [`docs/agent-workflow.md`](docs/agent-workflow.md): phân công agent và các quyết định tích hợp.

## Ghi công emoji

Ảnh emoji màu trong `src/main/resources/com/example/securechat/gui/emoji/` lấy từ [Twemoji](https://github.com/jdecked/twemoji) (bản 15.1.0), © Twitter, Inc và các cộng tác viên, cấp phép [CC-BY 4.0](https://creativecommons.org/licenses/by/4.0/). Ảnh được đóng gói sẵn trong ứng dụng, không tải từ mạng lúc chạy.
