# Secure TCP Chat (Java)

Ứng dụng chat TCP nhiều client với **giao diện JavaFX kiểu Zalo** và client console. Hỗ trợ chat riêng, nhóm, lịch sử, trạng thái online, emoji, file, ảnh, video và tin nhắn thoại. Mọi dữ liệu đi qua **TLS 1.2/1.3**, client phải đăng nhập trước khi chat; log không chứa mật khẩu.

- Giao thức: JSON UTF-8, mỗi dòng một message, tối đa 4096 byte/dòng (cả hai chiều).
- Server: `SSLServerSocket` cổng `5000`, bind `0.0.0.0`, một thread đọc và một thread ghi cho mỗi client.
- Mật khẩu người dùng lưu dạng PBKDF2 (`config/users.properties`), không lưu plaintext.

## 1. Yêu cầu môi trường

- JDK 17 trở lên, có sẵn `keytool` trong `PATH` (bản nâng cấp được kiểm tra trên JDK 25)
- Maven 3.9+
- PowerShell (để chạy `scripts/gen-certs.ps1`)

## 2. Tạo chứng chỉ

Keystore của server (`server.p12`) và chứng chỉ công khai cho client (`server.crt`) được tạo bằng `keytool`. Mật khẩu keystore lấy từ biến môi trường `CHAT_CERT_PASSWORD`; thiếu biến này script báo `Thiếu CHAT_CERT_PASSWORD`.

```powershell
$env:CHAT_CERT_PASSWORD = "<mật-khẩu-keystore-của-bạn>"
./scripts/gen-certs.ps1
```

Kết quả (nằm trong thư mục `certificates/`, đã được `.gitignore`):

- `certificates/server/server.p12`: keystore của server (RSA 2048, hiệu lực 365 ngày, SAN `dns:localhost,ip:127.0.0.1`)
- `certificates/client/server.crt`: chứng chỉ công khai để client tin cậy

Tham số khác của script: `-OutDir <thư mục>`, `-AddIp <IP LAN>`, `-StartDate <giá trị keytool, ví dụ -400d>`.

## 3. Build

```powershell
mvn package
```

Lệnh này chạy toàn bộ test rồi tạo `target/secure-tcp-chat.jar` (jar đã gộp dependency). Bỏ qua test: `mvn package -DskipTests`.

## 4. Chạy server

```powershell
$env:CHAT_CERT_PASSWORD = "<mật-khẩu-keystore-của-bạn>"
java -cp target/secure-tcp-chat.jar com.example.securechat.server.ServerMain
```

Tham số tùy chọn (mỗi tham số kèm một giá trị):

- `--port <số>`: mặc định `5000`
- `--keystore <đường dẫn>`: mặc định `certificates/server/server.p12`
- `--users <đường dẫn>`: mặc định `config/users.properties`
- `--data <thư mục>`: mặc định `data/` (với `--storage mysql` là `data-mysql/`), lưu nhóm, lịch sử và file đã gửi; dùng lại thư mục này để giữ dữ liệu sau khi khởi động lại.
- `--storage json|mysql`: mặc định `json`. Với `mysql`, xem mục 12.
- `--db-url <JDBC URL>`: chỉ dùng với MySQL, mặc định `jdbc:mysql://localhost:3306/securechat`.
- `--db-user <tên>`: chỉ dùng với MySQL, mặc định `chatapp`.

Log ghi ra **stderr** (`java.util.logging`), nên muốn lưu file thì chuyển hướng stderr, ví dụ `2> server.log`. Dừng server bằng Ctrl+C (shutdown hook gọi `server.stop()` để đóng các kết nối).

## 5. Chạy client

Mở mỗi client trong một cửa sổ terminal riêng:

```powershell
java -cp target/secure-tcp-chat.jar com.example.securechat.client.ClientMain localhost 5000
```

Cú pháp: `ClientMain [host=localhost] [port=5000] [--cert certificates/client/server.crt]`.

- Nhập username, rồi password (không hiện ký tự khi chạy trong terminal thật).
- Gõ nội dung rồi Enter để gửi cho cả phòng; gõ `/quit` để thoát.
- Client cũng nhận được stdin dạng pipe (username, password, các dòng chat, `/quit`), tiện cho kiểm thử tự động.
- Dòng hiển thị: `[tên] nội dung` cho tin nhắn, `* ...` cho thông báo hệ thống (vào/rời phòng), `! ...` cho lỗi.

## 6. Tài khoản demo

> **Chỉ dùng cho bài thực hành.** Không dùng các mật khẩu này ở bất kỳ môi trường thật nào.

| Username | Password |
| --- | --- |
| `an` | `An@12345` |
| `binh` | `Binh@12345` |
| `chi` | `Chi@12345` |

File `config/users.properties` chỉ chứa hash PBKDF2 (định dạng `username=pbkdf2$<vòng lặp>$<salt>$<hash>`), không chứa mật khẩu gốc.

## 7. Thêm user bằng `HashPasswordTool`

```powershell
java -cp target/secure-tcp-chat.jar com.example.securechat.server.HashPasswordTool
```

Nhập password (ẩn khi chạy trong terminal; hoặc pipe một dòng qua stdin). Tool in ra một dòng hash `pbkdf2$...` trên stdout. Thêm vào `config/users.properties` một dòng:

```properties
ten_moi=pbkdf2$600000$<salt>$<hash>
```

Khởi động lại server để nạp user mới.

## 8. Chạy qua LAN

Client kiểm tra hostname, nên IP LAN của máy chủ phải nằm trong SAN (Subject Alternative Name, danh sách tên/IP hợp lệ) của chứng chỉ. `setup.bat` lo việc này.

**Máy chủ:**

1. Bấm đúp `setup.bat`. Script dò IP LAN (Enter để dùng, hoặc gõ IP khác), tạo chứng chỉ có IP đó (hỏi mật khẩu keystore, hãy nhớ), build jar, rồi in đường dẫn 2 file cần gửi: `target\secure-tcp-chat.jar` và `certificates\client\server.crt`.
2. Mở firewall cho TCP 5000 (cần quyền Administrator):
   ```powershell
   New-NetFirewallRule -DisplayName "Secure Chat 5000" -Direction Inbound -Protocol TCP -LocalPort 5000 -Action Allow
   ```
3. Bấm đúp `run-server.bat`, nhập mật khẩu keystore.

**Máy client:**

1. Tải zip repo (GitHub: *Code → Download ZIP*) và giải nén; cài Java 17 trở lên (ví dụ Eclipse Temurin 17).
2. Đặt 2 file nhận từ máy chủ (`secure-tcp-chat.jar`, `server.crt`) cạnh `connect.bat`.
3. Bấm đúp `connect.bat`, gõ IP máy chủ. Script kiểm tra kết nối TLS, nhớ IP vào `client.properties`, rồi mở giao diện chat đã khóa vào máy chủ đó.

Chỉ gửi `server.crt` (khóa công khai); **không bao giờ** gửi `server.p12` hay mật khẩu keystore.

**Khi IP máy chủ thay đổi:** chạy lại `setup.bat` trên máy chủ (tạo lại chứng chỉ, đặt mật khẩu keystore mới), gửi lại `server.crt` mới cho mỗi máy client (jar chỉ cần gửi lại khi code đổi). Máy client thay file cạnh `connect.bat`, chạy `connect.bat` và gõ IP mới. Nên đặt IP tĩnh hoặc DHCP reservation (router luôn cấp cùng IP) cho máy chủ để tránh việc này.

Client console vẫn dùng được qua LAN: `java -cp secure-tcp-chat.jar com.example.securechat.client.ClientMain <IP máy chủ> 5000 --cert server.crt`.

### Đăng ký tài khoản

Trên màn hình đăng nhập của giao diện, chọn **Chưa có tài khoản? Đăng ký**. Quy tắc: tên đăng nhập 2–20 ký tự `a-z`, `0-9`, `_` (khoảng trắng đầu/cuối bị bỏ, chữ hoa thành chữ thường); mật khẩu 6–128 ký tự; tối đa 80 tài khoản; mỗi IP thử đăng ký tối đa 5 lần trong 10 phút, quá thì bị khóa 10 phút. Tài khoản mới được lưu (hash PBKDF2) vào `config/users.properties` trên máy chủ và vẫn dùng được sau khi khởi động lại. Muốn xóa các tài khoản đã tạo khi demo và trả file về 3 tài khoản mẫu: `git checkout -- config/users.properties`.

## 9. Kiểm thử

Chạy toàn bộ **804 test** tự động (đếm từ `target/surefire-reports` sau `mvn -q test` trên nhánh `feat/zalo-social`; dùng `mvn -q clean test` để xóa báo cáo cũ trước khi đếm), gồm test hội thoại, media, client, 11 tiêu chí đầu-cuối, tính năng bạn bè/hồ sơ, nhóm và lưu trữ MySQL. Không đặt biến môi trường MySQL thì **133 test MySQL được bỏ qua** (671 test chạy); đặt đủ ba biến bên dưới thì cả 804 test chạy, không bỏ qua test nào:

```powershell
mvn -q test
```

Test MySQL chỉ chạy khi có `CHAT_TEST_DB_URL`, `CHAT_TEST_DB_USER` và `CHAT_TEST_DB_PASSWORD`. Database trong URL phải có tên kết thúc bằng `_test`: test từ chối mọi tên khác, vì chúng **xóa và tạo lại các bảng** của database đó. `scripts/mysql-setup.sql` (mục 12) tạo sẵn `securechat_test`.

```powershell
$env:CHAT_TEST_DB_URL = "jdbc:mysql://localhost:3306/securechat_test"
$env:CHAT_TEST_DB_USER = "chatapp"
$env:CHAT_TEST_DB_PASSWORD = "<mật-khẩu-chatapp>"
mvn -q clean test
```

Nếu gặp lỗi `Public Key Retrieval is not allowed`, xem cuối mục 12.

Test chạy ở chế độ tắt tiếng: surefire đặt `-Dsecurechat.mute=true` (`pom.xml`), nên `VideoPlayer` không mở loa (`SourceDataLine`) và tính thời gian phát theo đồng hồ hệ thống; các kiểm tra phát/tạm dừng/tua giữ nguyên. Muốn chạy GUI không tiếng, thêm `-Dsecurechat.mute=true` vào lệnh `java`.

### Bảng TC01–TC06 (slide 35) ↔ test tự động

| TC | Kịch bản | Kỳ vọng | Test tự động |
| --- | --- | --- | --- |
| TC01 | Ba client an/binh/chi đăng nhập, an gửi tin | Cả ba thấy `[an] ...` | `ChatServerChatTest.tc01_broadcastReachesAllThree`, `ChatServerLoginTest.tc01_validLoginGetsClientId` |
| TC02 | Đăng nhập sai password | `Username hoặc Password không đúng`, log `[BLOCK] Login failed`, server đóng kết nối | `ChatServerLoginTest.tc02_wrongPasswordRejectedAndClosed` |
| TC03 | Kết nối bằng IP/host không có trong SAN | Client từ chối: `Chứng chỉ server không hợp lệ: ...` | `ChatClientTest.tc03_wrongHostCertRejected` |
| TC04 | Chứng chỉ hết hạn / không tin cậy | Client từ chối ở bước handshake | `ChatClientTest.tc04_expiredCertRejected`, `ChatClientTest.tc04_untrustedCertRejected` |
| TC05 | Kết nối TCP thường (không TLS) rồi gửi JSON login | Log `[BLOCK] TLS handshake failed`, không có JSON trả về | `ChatServerLoginTest.tc05_plainTcpIsRejected` |
| TC06 | Một client thoát đột ngột | Các client còn lại thấy `* <tên> đã rời phòng` và vẫn chat được | `ChatServerChatTest.tc06_abruptDisconnect` |

Kết quả chạy thủ công từng TC (lệnh, output client, log server) nằm trong [`docs/acceptance-log.md`](docs/acceptance-log.md).

## 10. Giao diện kiểu Zalo

Sau khi tạo chứng chỉ và chạy server, mở một GUI cho mỗi tài khoản bằng:

```powershell
mvn javafx:run
```

Hoặc chạy từ jar đã build:

```powershell
java -cp target/secure-tcp-chat.jar com.example.securechat.gui.GuiLauncher
```

`java -jar target/secure-tcp-chat.jar` cũng mở GUI. Jar chứa thư viện JavaFX và native dependency của nền tảng đã build; build lại bằng Maven trên máy có hệ điều hành/kiến trúc khác.

Nhập **Máy chủ**, **Cổng**, đường dẫn **Chứng chỉ server**, **Tên đăng nhập** và **Mật khẩu**. Mặc định kết nối `localhost:5000` và tin `certificates/client/server.crt`. Các tài khoản demo ở mục 6. Có thể đồng thời dùng GUI và client console.

- Cột trái có người dùng (chat riêng) và nhóm; GUI không còn **Phòng chung**. Chọn một người để chat riêng; nút **+** cạnh tên mình mở hộp **Tạo nhóm**. Khi chưa chọn hội thoại, khung chat hiện `Chọn một cuộc trò chuyện để bắt đầu`. Trong một nhóm, nút **ⓘ** ở đầu khung chat (tooltip **Thông tin nhóm**) mở cửa sổ thông tin nhóm.
- Nút **Đăng xuất** nằm ở cuối cột trái (dưới danh sách hội thoại); sau khi xác nhận, cửa sổ quay về màn hình đăng nhập. Chuột phải một chat riêng trong cột trái để chọn **Hủy kết bạn** (chi tiết ở phần bạn bè bên dưới).
- Chọn hội thoại để nạp tối đa 50 tin gần nhất từ server, kể cả tin gửi khi mình offline. Tin mới có số chưa đọc; chấm xanh/xám thể hiện online/offline.
- Nhập tin rồi Enter hoặc **Gửi**. Nút **😊** chèn emoji tại vị trí con trỏ.
- Nút đính kèm **+** cạnh ô nhập chọn **Ảnh**, **Video** hoặc **File**. File tối đa **25 MB**, không gửi file rỗng. Bấm ảnh để xem lớn. Mọi bong bóng đính kèm (ảnh, video, âm thanh, file) đều có nút **Lưu về máy** để lưu bản gốc, kể cả khi đang tải hoặc tải lỗi; khi lưu, trạng thái hiện **Đang lưu…** rồi **Đã lưu: tên file**, hoặc **Không lưu được tệp này** nếu lỗi (tệp cũ ở nơi lưu được giữ nguyên).
- Bấm micro để bắt đầu ghi, bấm lần nữa để gửi tin nhắn thoại. Ghi tối đa **60 giây**, WAV PCM 16 kHz, 16-bit mono; cần micro khả dụng.
- Bấm tên hoặc ảnh của mình ở cột trái để mở **Thông tin tài khoản** (hồ sơ của mình); chi tiết ở **Trang hồ sơ** bên dưới. Giao diện không hiển thị chữ **TLS** ở màn hình đăng nhập hay cửa sổ chính; kết nối vẫn đi qua TLS như các mục trên.
- Video (**MP4, M4V, MOV**) và âm thanh phát ngay trong khung chat (xem mục **Video/âm thanh** bên dưới). Tệp không giải mã được sẽ hiện thông báo cùng nút **Lưu về máy**. Nếu tải lỗi, bong bóng hiện **Không tải được tệp này**, tên và dung lượng tệp, cùng nút **Thử tải lại** (tải lại thật, không mở hộp thoại lưu). Emoji trong bảng chọn 😊 hiển thị bằng ảnh màu Twemoji; emoji khác hiển thị theo font, có thể đơn sắc.

### Video/âm thanh

- Video, tin nhắn thoại WAV, MP3 và M4A được giải mã bằng **FFmpeg 7.1** đóng gói sẵn qua **JavaCV 1.5.11** (bản FFmpeg của bytedeco, giấy phép **LGPL**). Không mở trình phát ngoài và không tải codec lúc chạy, nên không phụ thuộc codec của Windows.
- Chỉ đóng gói thư viện native cho **Windows x86_64**; trên hệ điều hành hoặc kiến trúc khác, video và âm thanh không phát được.
- Thư viện này làm jar nặng khoảng **42 MB**.
- Bong bóng video có ảnh xem trước, nút ▶/⏸, thanh tua và thời gian. Mỗi lúc chỉ một mục được phát; chuyển hội thoại hoặc đóng cửa sổ thì dừng.

| Tiêu chí | Tính năng | Test tự động |
| --- | --- | --- |
| P2P | Hội thoại riêng; chỉ hai thành viên được gửi, nhận, xin lịch sử và tải file | `CriteriaEndToEndTest.directConversationIsPrivate`, `ChatServerConversationTest` |
| Group | Tạo nhóm, tự thêm người tạo; mọi thành viên thêm được bạn của mình; chủ nhóm xóa thành viên và đổi tên; ai cũng rời được nhóm; nhóm tồn tại sau restart | `CriteriaEndToEndTest.groupIncludesCreatorAndSelectedMembers`, `GroupStoreTest`, `ChatServerGroupTest` |
| File | Upload/download theo chunk trên TLS, giữ chỗ hàng đợi cho chat | `CriteriaEndToEndTest.arbitraryFileRoundTrips`, `ChatServerFileTest` |
| Emoji | Bảng emoji; giữ nguyên code point UTF-8 | `CriteriaEndToEndTest.unicodeEmojiSurvivesTransport` |
| History | JSONL trên server; tối đa 50 tin khi mở hội thoại | `CriteriaEndToEndTest.offlineRecipientCanReadPersistedHistory`, `HistoryStoreTest` |
| Image | Thumbnail, mở ảnh lớn, lưu ảnh gốc | `CriteriaEndToEndTest.pngImageRoundTrips` |
| Video | Video trong bong bóng, điều khiển phát và thanh thời gian | `CriteriaEndToEndTest.videoAttachmentRoundTrips` |
| Sound | Ghi âm WAV và phát tin nhắn thoại | `CriteriaEndToEndTest.oneSecondWavRoundTrips` |
| State | Danh sách user và presence online/offline tức thời | `CriteriaEndToEndTest.presenceReflectsDisconnectAndReconnect`, `ChatStateTest` |
| Time | Server đóng dấu epoch ms; GUI hiển thị giờ và vạch ngày | `CriteriaEndToEndTest.serverTimestampMatchesSendWindow` |
| Sender | Tên/avatar chữ cái; tin mình bên phải | `CriteriaEndToEndTest.serverSetsAuthenticatedSender`, `ChatStateTest` |

Test image/video/sound kiểm tra truyền đúng byte và metadata. Việc hiển thị, phát codec, thu micro và tương tác GUI được ghi riêng tại [`docs/acceptance-zalo.md`](docs/acceptance-zalo.md); kết quả chưa kiểm tra được không được xem là PASS.

`data/history/` chứa lịch sử, `data/groups.json` chứa nhóm, `data/files/` chứa file gốc và metadata. Không commit dữ liệu này. FileId luôn là UUID chuẩn; tên file người gửi không được dùng làm đường dẫn server. Message có khoảng trống cho metadata lịch sử để cả tin trực tiếp và replay luôn tuân giới hạn 4096 byte. File cache của GUI nằm trong `%TEMP%/securechat-cache/<username>`.

Phân công agent và các quyết định tích hợp nằm tại [`docs/agent-workflow.md`](docs/agent-workflow.md).

### Kết bạn, tìm kiếm và hồ sơ (thử nghiệm trên `feat/zalo-social`)

> **Nhánh này khác `main`:** chat riêng (P2P, kể cả gửi file vào DM) yêu cầu hai người là bạn bè. Trên `main` không có điều kiện này. Nhánh chưa được merge vào `main`.

**Quy tắc bạn bè**

- Gửi tin hoặc file vào DM khi chưa là bạn: server trả lỗi `NOT_FRIENDS`, khung chat hiện `Hai bạn chưa là bạn bè`.
- Tạo nhóm: mọi thành viên được mời phải là bạn của người tạo, nếu không server trả `NOT_FRIENDS`.
- Không đổi: trạng thái online vẫn gửi cho tất cả; luật file theo từng hội thoại (dung lượng, loại file, nhóm, DM).
- GUI không còn **Phòng chung**. Kênh lobby vẫn nằm trên server cho client console `ClientMain` và TC01–TC06 (mục 9); GUI không hiển thị và không gửi tin vào kênh này.
- Lịch sử DM cũ vẫn nằm trên server và chỉ hiện lại trong ứng dụng khi hai người đã là bạn bè (người lạ không thấy DM trong danh sách hội thoại). Không có bước chuyển DM cũ thành quan hệ bạn bè.
- `ServerMain` kết bạn sẵn `an`, `binh`, `chi` với nhau **một lần** cho mỗi thư mục dữ liệu `data/`: lần khởi động đầu tiên (khi chưa có file `data/friends-seeded`) chỉ kết bạn các tài khoản đã tồn tại, rồi tạo file đánh dấu đó. Các lần khởi động sau không kết bạn lại, nên hủy kết bạn với tài khoản mẫu vẫn giữ nguyên sau khi khởi động lại server. Muốn kết bạn mẫu lại: xóa `data/friends-seeded` rồi khởi động lại server. Tài khoản mới đăng ký bắt đầu chưa có bạn. Để thử DM với tài khoản chưa là bạn: tìm `@<username>` (hoặc tên hiển thị), bấm **Kết bạn**; bên kia bấm **Đồng ý** trong mục **Lời mời kết bạn** (mục này hiển thị in hoa).

**Tìm kiếm** (nút **Thêm bạn**, ô **Tìm theo ID hoặc tên**)

- Theo ID: khớp chính xác username, không phân biệt hoa thường; có hoặc không có `@` ở đầu.
- Theo tên hiển thị: chứa chuỗi cần tìm, không phân biệt hoa thường và dấu. Ví dụ `duc` tìm được `Đức`.
- Tối đa 10 kết quả, không tính chính mình; bạn bè hiện trước, sau đó sắp theo tên hiển thị. Truy vấn dài 1–30 ký tự; ngoài khoảng này server trả `INVALID_QUERY`.

**Lời mời kết bạn**

- Trạng thái của từng cặp: chưa có quan hệ (**Kết bạn**), đã gửi lời mời (**Đã gửi lời mời**), có lời mời đến (**Đồng ý** / **Từ chối**), hoặc **Bạn bè**.
- Hai bên cùng gửi lời mời cho nhau thì tự động thành bạn bè. Gửi lại lời mời đang chờ không gây thay đổi gì.
- Chưa có: hủy lời mời, chặn, gợi ý bạn bè.

**Hủy kết bạn**

- Chuột phải một chat riêng trong cột trái, chọn **Hủy kết bạn**, rồi xác nhận `Bạn có chắc muốn hủy kết bạn với {tên}?`. DM biến mất ở cả hai bên; nếu đang mở, khung chat quay về `Chọn một cuộc trò chuyện để bắt đầu`.
- Sau đó DM không gửi được nữa (server trả `NOT_FRIENDS`). Lịch sử DM vẫn nằm trên server và hiện lại khi hai người kết bạn lần nữa. Nhóm không thay đổi; hai bên đều có thể gửi lời mời mới.
- Hủy kết bạn không hủy lời mời đang chờ.

**Hồ sơ** (**Thông tin tài khoản** của mình, rồi **Chỉnh sửa**)

- **Tên hiển thị** (`Tên hiển thị`): 1–30 ký tự Unicode (đếm theo code point, một emoji là một ký tự) sau khi bỏ khoảng trắng đầu/cuối, không chứa ký tự điều khiển. Mặc định là username. Giá trị sai bị server từ chối với `INVALID_PROFILE`.
- **Đổi ảnh đại diện**: GUI cắt và thu ảnh thành PNG 128×128, tối đa 256 KB, rồi gửi qua kênh truyền file TLS sẵn có vào hội thoại `avatar:<username>`. Server kiểm tra khi nhận xong: phải là PNG (đúng chữ ký 8 byte) và IHDR khai báo rộng/cao tối đa 128, nếu không trả `FILE_INVALID` và xóa file. Sau đó client gửi `profile_update`. Chưa có ảnh thì vẫn hiện chữ cái đại diện.
- Tên hiển thị và ảnh đại diện hiển thị cho mọi người đăng nhập (kể cả khi chưa là bạn): trong nhóm và trong kết quả tìm kiếm. Ảnh bìa cũng công khai nhưng chỉ hiện trong cửa sổ hồ sơ. Server gửi hồ sơ mới tới mọi người đang online ngay khi đổi, và gửi hồ sơ đã chỉnh sửa của những người khác khi bạn đăng nhập. Chỉ chủ tài khoản mới đổi được ảnh; tải lên `avatar:<người khác>` bị từ chối với `NOT_MEMBER`.
- Dữ liệu lưu tại `data/profiles.json` và `data/friends.json`, ghi qua file tạm rồi đổi tên nguyên tử. Ảnh bìa và ảnh album là file trong `data/files/` như mọi file khác; ảnh album có thêm `caption` trong metadata. Thư mục `data/` đã nằm trong `.gitignore`.

**Trang hồ sơ** (cửa sổ **Thông tin tài khoản**, xem hồ sơ của mình và của người khác)

- Mở hồ sơ bằng cách bấm: tên hoặc ảnh của mình ở cột trái; ảnh hoặc tên trong tiêu đề chat riêng; ảnh người gửi trong nhóm; một thành viên trong **Thông tin nhóm**; một kết quả trong **Thêm bạn**. Mỗi người chỉ có một cửa sổ, mở lại không tạo thêm.
- Bạn bè xem được **Thông tin cá nhân** (giới tính, ngày sinh `dd/MM/yyyy`, giới thiệu) và mục **Hình ảnh**. Người chưa là bạn chỉ thấy tên, ảnh đại diện, ảnh bìa và dòng `Kết bạn để xem thông tin và hình ảnh`. Mọi người khác đều thấy `Nhóm chung (N)`, N là số nhóm hai người cùng ở.
- Nút theo quan hệ: **Kết bạn**, **Đã gửi lời mời** (không bấm được), **Đồng ý** hoặc **Hủy kết bạn**. Khi đã là bạn, **Nhắn tin** mở chat riêng và đóng cửa sổ hồ sơ. **Hủy kết bạn** hỏi xác nhận như ở trên; sau khi hủy, cửa sổ chuyển sang chế độ người lạ và chat riêng đang mở sẽ đóng.
- Hồ sơ của mình có **Chỉnh sửa** và **Đăng ảnh**. **Chỉnh sửa** mở hộp thoại gồm tên hiển thị, **Ngày sinh** (từ 01/01/1900 đến hôm nay; nút **✕** để xóa), **Giới tính** (Nam, Nữ, Khác; để trống để xóa), **Giới thiệu** (tối đa 100 ký tự), **Đổi ảnh đại diện** và **Đổi ảnh bìa**. Trường không sửa giữ nguyên; trường bị xóa được gửi rỗng.
- **Đổi ảnh bìa**: ảnh được cắt tỷ lệ 3:1 và thu về PNG rộng tối đa 960 px, không quá 512 KB. Ảnh không đọc được hoặc không đạt giới hạn báo `Không thể dùng ảnh này làm ảnh bìa`.
- **Đăng ảnh** (chỉ hồ sơ của mình): chọn ảnh (png, jpg, jpeg, gif), nhập **Chú thích** (tối đa 200 ký tự, có thể để trống), rồi bấm **Đăng ảnh**. Ảnh tối đa 10 MB, quá thì báo `Ảnh vượt quá 10 MB`. Upload chạy ngoài luồng lệnh chung nên không chặn các lệnh thường khác.
- **Hình ảnh**: ảnh được gộp theo ngày đăng (`Hôm nay`, `Hôm qua`, rồi `dd/MM/yyyy`), mới nhất trước, tối đa 200 ảnh. Bấm ảnh để xem lớn; chú thích hiện dưới ảnh. Chủ album bấm **Xóa ảnh** (hỏi `Bạn có chắc muốn xóa ảnh này?`) thì ảnh biến khỏi album, người khác tải lại danh sách sẽ không còn thấy ảnh đó. Lúc đầu chỉ hiện (và tải) 24 ảnh mới nhất, mỗi lần bấm **Xem thêm** hiện thêm 24 ảnh.
- Album chỉ chủ album đăng hoặc xóa được. Chủ album và bạn bè xem được; người lạ không lấy được danh sách hay file, kể cả khi biết `fileId`.

**Giao thức**

- Mỗi quan hệ và mỗi hồ sơ gửi trong một dòng riêng (`friend`, `profile`), nên dòng không vượt 4096 byte dù có nhiều bạn.
- Khi đăng nhập, server gửi hồ sơ của chính mình, rồi một dòng `friend` cho mỗi quan hệ, sau đó `friend_list_end`, cuối cùng là một dòng `profile` cho mỗi người khác đã đổi tên hiển thị, ảnh đại diện hoặc ảnh bìa (người còn hồ sơ mặc định không được gửi).
- Khi `profile_update` thành công, dòng `profile` được gửi tới mọi người đang online (người gửi nhận đúng một lần), không chỉ bạn bè.
- Client gửi `friend_remove` với `to` là username để hủy kết bạn. Server trả `USER_NOT_FOUND` (không có tài khoản), `INVALID_QUERY` (tự hủy chính mình) hoặc `NOT_FRIENDS` (chưa là bạn); nếu thành công, cả hai bên nhận dòng `friend` với quan hệ `none`.
- `profile` (dòng công khai) có thêm `coverFileId`, nên ảnh bìa đi cùng tên và ảnh đại diện; dòng này không bao giờ mang ngày sinh, giới tính hay giới thiệu.
- Client gửi `profile_request` với `to` là username; server trả `profile_info` gồm `username`, `displayName`, `avatarFileId`, `coverFileId` và `relation` (`self`, `friends`, `incoming`, `outgoing`, `none`). Ai cũng xin được hồ sơ (khác với quan hệ bạn bè, không cần là bạn); `birthDate`, `gender` và `bio` chỉ có khi người xin là chủ hoặc bạn bè, còn lại là null. Username không tồn tại trả `USER_NOT_FOUND`.
- `profile_update` nhận thêm các trường tùy chọn: `birthDate` (`yyyy-MM-dd`, từ 1900-01-01 đến hôm nay theo đồng hồ server), `gender` (`male`, `female` hoặc `other`), `bio` (tối đa 100 code point sau khi bỏ khoảng trắng đầu/cuối, không có ký tự điều khiển) và `coverFileId`. Trường vắng mặt (null) giữ nguyên; `""` xóa `birthDate`, `gender` hoặc `bio`. Giá trị sai, hoặc `avatarFileId`/`coverFileId` không phải file kind `avatar`/`cover` do chính mình tải lên, trả `INVALID_PROFILE`. Khi thành công, `profile` công khai gửi tới mọi người đang online.
- `file_start` và `file_info` có `caption` tùy chọn: tối đa 200 code point sau khi `strip()`, không có ký tự điều khiển; chuỗi rỗng coi như không có chú thích. Chỉ upload vào album mới dùng `caption`: chú thích sai trả `FILE_INVALID`; upload khác bỏ qua trường này.
- Album `album:<username>` (không phải hội thoại chat): chỉ chủ album gửi `file_start` với kind `image`, tối đa 10 MB (`10 * 1024 * 1024`); người khác trả `NOT_MEMBER`, kind khác trả `FILE_INVALID`, quá dung lượng trả `FILE_TOO_LARGE`. Upload xong không phát vào chat, người gửi chỉ nhận thông báo hoàn tất. `file_list_request` và `file_get` trên album: chủ album hoặc bạn bè được xem (danh sách tối đa 200 mục mới nhất, kết thúc bằng `file_list_end`); người khác trả `NOT_FRIENDS`.
- Ảnh bìa: `file_start` với kind `cover` và `to` là `avatar:<username>` (chủ tài khoản), tối đa 512 KB (`512 * 1024`, `FILE_TOO_LARGE` nếu quá), PNG có IHDR rộng tối đa 960 và cao tối đa 320. Không phải PNG hoặc vượt kích thước trả `FILE_INVALID`.
- Mọi upload kind `image` (album và chat, bất kỳ hội thoại nào) bị giới hạn 64 triệu pixel (`MAX_IMAGE_PIXELS = 64_000_000`, rộng × cao đọc từ header PNG, JPEG, GIF, BMP; GIF động tính số frame × rộng × cao; BMP top-down có chiều cao âm được tính theo giá trị tuyệt đối): quá giới hạn, rộng/cao ≤ 0 hoặc header không đọc được trả `FILE_INVALID` và không lưu gì; định dạng khác được nhận như trước.
- `file_delete` với `fileId` xóa một ảnh trong album của chính mình và nhận `file_deleted` với cùng `fileId`. Lỗi: `NOT_MEMBER` (không phải chủ album), `FILE_INVALID` (file không phải ảnh album, không tồn tại hoặc không xóa được). Sau khi xóa, `file_get` trả `FILE_NOT_FOUND`.

**Kiểm thử**

- `mvn -q test` trên nhánh này: **804 test, 0 failure** (đếm từ `target/surefire-reports`), trong đó 133 test MySQL được bỏ qua khi không đặt biến `CHAT_TEST_DB_*` và không test nào bị bỏ qua khi đặt đủ; khớp với con số ở mục 9.
- Test mới cho tính năng này: `ChatServerFriendTest`, `ChatServerProfileTest`, `ChatClientExtTest`, `ChatStateTest`, `AvatarImagesTest`.
- Chưa kiểm tra bằng tay: các thao tác GUI của kết bạn, hủy kết bạn, đăng xuất, tìm kiếm và hồ sơ. Trạng thái nằm tại [`docs/acceptance-zalo.md`](docs/acceptance-zalo.md) (**Chờ kiểm tra thủ công**).

### Nhóm và thông tin nhóm (thử nghiệm trên `feat/zalo-social`)

**Chủ nhóm (owner)**

- Người tạo nhóm là chủ nhóm. Thành viên xếp theo thứ tự vào nhóm: người tạo đứng đầu, rồi người được mời theo thứ tự client gửi lên (GUI **Tạo nhóm** gửi theo thứ tự bảng chữ cái của username, không theo thứ tự bấm chọn), người thêm sau được nối vào cuối. Thứ tự này quyết định chủ nhóm kế tiếp.
- Chủ nhóm rời nhóm thì thành viên đầu tiên còn lại theo thứ tự vào nhóm thành chủ nhóm. Khi thành viên cuối cùng rời đi, nhóm bị xóa.
- Nhóm bị xóa thì các file của nhóm trong `data/files/` cũng bị xóa; nếu xóa file lỗi, server chỉ ghi log và việc rời nhóm vẫn thành công.
- `groups.json` cũ không có trường `owner` vẫn đọc được: thành viên đầu tiên trong dữ liệu được coi là chủ nhóm. Với dữ liệu do `main` lưu, đó là người đứng đầu bảng chữ cái (`main` lưu thành viên theo bảng chữ cái), không phải người tạo.

**Quyền và thông báo**

- Tên nhóm (khi tạo và đổi tên) không được chứa ký tự điều khiển, nếu có server trả `INVALID_GROUP`; tên đã lưu trong `groups.json` cũ vẫn được đọc.
- Mọi thành viên: **Thêm thành viên** (chỉ thêm được bạn của chính mình) và **Rời nhóm** (hộp xác nhận `Bạn có chắc muốn rời nhóm này?`).
- Chỉ chủ nhóm: **Xóa khỏi nhóm** và **Đổi tên nhóm** (1–50 ký tự sau khi bỏ khoảng trắng đầu/cuối). GUI ẩn **Đổi tên nhóm** và **Xóa khỏi nhóm** với người không phải chủ, nên người dùng thường không bấm được hai nút này. Server trả `NOT_OWNER` và GUI hiện `Chỉ trưởng nhóm mới làm được việc này` chỉ khi cửa sổ chưa kịp cập nhật quyền sau khi quyền chủ nhóm đổi.
- Người bị xóa hoặc vừa rời nhóm mất nhóm khỏi danh sách ngay; yêu cầu lịch sử hoặc danh sách file của nhóm đó nhận `NOT_MEMBER`.
- Mỗi sự kiện phát một thông báo vào nhóm (lưu vào lịch sử, gửi trực tiếp cho thành viên), dùng tên hiển thị tại thời điểm xảy ra. Khi chủ nhóm rời nhóm, có hai thông báo liên tiếp: `đã rời nhóm` rồi `trở thành trưởng nhóm`. Năm mẫu:
  - `{actor} đã thêm {name1, name2} vào nhóm`
  - `{actor} đã xóa {target} khỏi nhóm`
  - `{user} đã rời nhóm`
  - `{user} trở thành trưởng nhóm`
  - `{actor} đã đổi tên nhóm thành "{name}"`

**Cửa sổ thông tin nhóm** (nút **ⓘ** ở đầu khung chat nhóm, không có cho chat riêng)

- Tab **Thành viên**: danh sách thành viên, huy hiệu **Trưởng nhóm** và các nút theo quyền nêu trên.
- Tab **Ảnh/Video** (ảnh và video) và **File** (file và âm thanh): tối đa 200 file hoàn tất gần nhất của nhóm, mới nhất trước, rồi chia vào hai tab (giới hạn 200 là tổng cho cả nhóm, không phải cho mỗi tab); mỗi file có nút **Lưu về máy**. Tab trống hiện `Chưa có ảnh hoặc video` hoặc `Chưa có file`. Ảnh chỉ được tải khi mở tab **Ảnh/Video**: lúc đầu 24 ô, mỗi lần bấm **Xem thêm** hiện thêm 24 ô.

**Giao thức** (mỗi dòng một JSON, tối đa 4096 byte)

- Client gửi: `group_add`, `group_remove`, `group_leave`, `group_rename`, `file_list_request`.
- Server gửi: `group_info` (nay có trường `owner`) cho thành viên hiện tại và cho người vừa bị xóa hoặc rời nhóm; `group_notice` cho thông báo; danh sách file là một dòng `file_info` cho mỗi file, kết thúc bằng `file_list_end`.

**Ngoài phạm vi:** xóa nhóm khi là chủ nhóm, ảnh đại diện nhóm, tắt thông báo, ghim, link mời, nhiều quản trị viên (chỉ có một chủ nhóm), cửa sổ thông tin cho chat riêng, gỡ kênh lobby khỏi server và chặn.

**Kiểm thử:** test chính gồm `ChatServerGroupTest`, `GroupInfoDialogTest`, `GroupStoreTest`, `ChatServerFileTest`, `FileStoreTest`, `ChatStateTest`.

**Chưa kiểm tra bằng tay:** thao tác GUI của nhóm. Trạng thái nằm tại [`docs/acceptance-zalo.md`](docs/acceptance-zalo.md) (**Chờ kiểm tra thủ công**).

## 11. Cảnh báo về chứng chỉ tự ký

- `server.crt` là chứng chỉ **tự ký**, không có CA nào xác nhận. Client tin đúng chứng chỉ này (không có chế độ "trust all"), nên **phải lấy `server.crt` qua kênh đáng tin** (copy trực tiếp, so khớp fingerprint SHA-256 bằng `keytool -printcert -file server.crt`). Ai thay được `server.crt` trên máy client thì có thể giả mạo server.
- Client bắt buộc kiểm tra hostname (SAN), chuỗi tin cậy và thời hạn chứng chỉ. Chứng chỉ chỉ có hiệu lực 365 ngày; hết hạn thì tạo lại bằng `gen-certs.ps1` và phát lại `server.crt`.
- **Không commit** `server.p12`, `*.key`, `*.jks`, `*.pfx`, thư mục `certificates*/` hay mật khẩu keystore (đã có trong `.gitignore`). Keystore chứa private key: ai có file và mật khẩu đều giả mạo được server.
- Dự án không kiểm tra thu hồi chứng chỉ (OCSP/CRL) và không dùng client certificate (mTLS).
- Chỉ giới hạn đăng nhập sai theo cặp (IP, username): tối đa 5 lần sai trong 5 phút, sau đó khóa 60 giây.

## 12. Chạy với MySQL

Mặc định server lưu dữ liệu bằng file JSON. Chế độ MySQL (tùy chọn, cần MySQL Server 8 trở lên) lưu tài khoản, bạn bè, hồ sơ, nhóm, lịch sử và metadata file trong database; nội dung file đính kèm vẫn nằm trên đĩa, trong `data-mysql/files/`.

1. **Tạo database (một lần).** Mở `scripts/mysql-setup.sql` trong MySQL Workbench bằng tài khoản `root`, đổi `DOI_MAT_KHAU_NAY` thành mật khẩu của bạn **trước khi** chạy. Script tạo `securechat`, `securechat_test` (chỉ dùng cho test) và user `chatapp`. Không commit mật khẩu.
2. **Chuyển dữ liệu JSON cũ (tùy chọn)** bằng `DbImportTool`. Phải làm **trước lần chạy server MySQL đầu tiên**: công cụ chỉ nhập vào database trống và thư mục đích trống, còn server tự nạp tài khoản khi khởi động. Tắt server JSON, chạy `mvn package -DskipTests`, rồi trong PowerShell:
   ```powershell
   $env:CHAT_DB_PASSWORD = "<mật-khẩu-chatapp>"
   java -cp target/secure-tcp-chat.jar com.example.securechat.server.DbImportTool
   ```
   Tham số tùy chọn: `--users` (mặc định `config/users.properties`), `--from` (`data`), `--to` (`data-mysql`), `--db-url`, `--db-user`. Nếu dùng `--to` khác mặc định, hãy chạy server với `--data <thư mục đó>`.

   Công cụ không thay đổi gì trong `data/` và file tài khoản; khi thất bại, nó báo cần xóa hoặc sửa gì. Nếu bị ngắt giữa chừng thì chạy lại: báo `Thư mục đích không trống` thì xóa thư mục đích rồi chạy tiếp, còn báo `Cơ sở dữ liệu đã có dữ liệu` nghĩa là lần trước đã nhập xong, **đừng xóa** thư mục đích.
3. **Chạy server.** Bấm đúp `run-server-mysql.bat`, nhập mật khẩu keystore rồi mật khẩu MySQL (không hiện ký tự). Nếu đã đặt `CHAT_CERT_PASSWORD` hoặc `CHAT_DB_PASSWORD` thì script không hỏi mật khẩu tương ứng. Tham số thêm được chuyển cho server, ví dụ `run-server-mysql.bat --port 5001`. Script chỉ build khi chưa có jar, nên sau khi cập nhật code hãy chạy `mvn package -DskipTests` trước.
   - Khi bảng `users` còn trống, server nạp các tài khoản trong `config/users.properties` (giữ nguyên hash). Sau đó tài khoản chỉ nằm trong database: sửa file này không còn tác dụng, và tài khoản đăng ký mới không được ghi vào file. Nếu thiếu `config/users.properties` ở lần chạy MySQL đầu tiên, database khởi động mà không có tài khoản nào.
   - Mật khẩu MySQL chỉ đọc từ biến môi trường `CHAT_DB_PASSWORD`; thiếu biến này server báo `Thiếu CHAT_DB_PASSWORD`.
4. **Xem ERD** (sơ đồ quan hệ giữa các bảng): sau khi server đã chạy ít nhất một lần, trong Workbench chọn **Database → Reverse Engineer** rồi chọn `securechat`.

**Quy tắc để không mất dữ liệu**

- **Không sửa bảng khi server đang chạy**: server giữ một phần dữ liệu trong bộ nhớ.
- Database và `data-mysql/` là **một cặp**: sao lưu và khôi phục **cùng nhau**. Khi khôi phục database, chép đúng `data-mysql/files/` của lần sao lưu đó vào chỗ cũ **trước khi** chạy server.
- Chế độ MySQL dùng thư mục riêng. Server từ chối chạy (`Thư mục dữ liệu không khớp với cơ sở dữ liệu: ...`) khi thư mục không thuộc database đang dùng; chế độ JSON cũng từ chối thư mục đã dùng cho MySQL. Đừng xóa hay sửa `data-mysql/files/.store-id`.
- File `.bin` mà database không biết (ví dụ sau khi khôi phục database cũ hơn) được **chuyển** vào `data-mysql/files/orphaned/`, không bị xóa. Chế độ JSON cũng chuyển file `.bin` không có metadata vào `data/files/orphaned/`. Kiểm tra xong thì xóa bằng tay.
- Chuyển lại chế độ JSON (`run-server.bat`) thì server dùng `data/` và dữ liệu JSON cũ; những gì tạo trong chế độ MySQL không có ở đó.
- Mỗi database chỉ cho một server: server thứ hai báo `Đã có một server khác đang dùng cơ sở dữ liệu này`.

**Lỗi `Public Key Retrieval is not allowed`:** bật SSL trên MySQL Server. Chỉ khi MySQL chạy ngay trên máy này, có thể thay bằng cách thêm `allowPublicKeyRetrieval=true` vào `--db-url` (giữ dấu ngoặc kép):

```powershell
.\run-server-mysql.bat --db-url "jdbc:mysql://localhost:3306/securechat?allowPublicKeyRetrieval=true"
```

## Ghi công emoji

Ảnh emoji màu trong `src/main/resources/com/example/securechat/gui/emoji/` lấy từ [Twemoji](https://github.com/jdecked/twemoji) (bản 15.1.0), © Twitter, Inc và các cộng tác viên, cấp phép [CC-BY 4.0](https://creativecommons.org/licenses/by/4.0/). Ảnh được đóng gói sẵn trong ứng dụng, không tải từ mạng lúc chạy.
