# Chạy server với MySQL

Chế độ MySQL lưu tài khoản, bạn bè, hồ sơ, nhóm, lịch sử và thông tin file vào database. Nội dung file đính kèm vẫn nằm trên đĩa, trong `data-mysql/files/`. Câu SQL hay dùng khi demo: [`mysql-lenh-co-ban.txt`](mysql-lenh-co-ban.txt).

> MySQL chỉ cài trên **máy chạy server chat**, và phải cùng máy đó (user `chatapp` chỉ đăng nhập được từ `localhost`). Máy client không cần MySQL.

## Bước 1 – Cài MySQL (một lần)

1. Cài **MySQL Community Server 8 trở lên** (bản MSI): https://dev.mysql.com/downloads/mysql/. Khi cài, giữ cổng **3306**, đặt mật khẩu **root** (ghi nhớ mật khẩu này), chọn chạy như **Windows Service**.
2. Cài **MySQL Workbench**: https://dev.mysql.com/downloads/workbench/.
3. Kiểm tra MySQL đang chạy (PowerShell):
   ```powershell
   Get-Service MySQL*                       # Status: Running
   Test-NetConnection localhost -Port 3306  # TcpTestSucceeded : True
   ```

## Bước 2 – Đặt mật khẩu và chạy script (một lần)

Script `scripts/mysql-setup.sql` tạo hai database `securechat` và `securechat_test`, cùng user `chatapp` mà server chat dùng để đăng nhập MySQL.

1. Mở **MySQL Workbench**, bấm ô **Local instance** và nhập mật khẩu root.
2. Chọn **File → Open SQL Script…**, rồi mở `scripts/mysql-setup.sql` trong thư mục dự án.
3. Tìm dòng sau và thay `DOI_MAT_KHAU_NAY` bằng mật khẩu bạn chọn cho `chatapp`, giữ nguyên hai dấu nháy đơn:
   ```sql
   CREATE USER IF NOT EXISTS 'chatapp'@'localhost' IDENTIFIED BY 'DOI_MAT_KHAU_NAY';
   ```
   Ví dụ: `IDENTIFIED BY 'Chat@2026'`. Không dùng dấu `'` trong mật khẩu. Dòng chú thích ở đầu file cũng chứa chữ này nhưng không cần sửa.
4. Bấm biểu tượng **tia sét ⚡** (Execute) để chạy cả script. Ở khung **Output** bên dưới, mọi dòng phải có dấu tích xanh.
5. Đóng tab script và chọn **Don't Save**. Không lưu để mật khẩu không nằm trong repo. Nếu lỡ lưu, chạy `git checkout -- scripts/mysql-setup.sql` để trả file về như cũ.
6. Kiểm tra lại bằng câu `SHOW DATABASES;`: kết quả phải có `securechat` và `securechat_test`.

**Mật khẩu `chatapp` là mật khẩu `run-server-mysql.bat` sẽ hỏi ở bước 3.** Hai chỗ phải giống nhau.

> **Đã chạy script trước đó rồi?** Chạy lại script với mật khẩu khác **không** đổi được mật khẩu, vì script chỉ tạo user khi user chưa tồn tại. Hãy đổi mật khẩu bằng root:
> ```sql
> ALTER USER 'chatapp'@'localhost' IDENTIFIED BY '<mật-khẩu-mới>';
> ```

## Bước 3 – Chạy server và kiểm tra

1. Bấm đúp `run-server-mysql.bat`, nhập **mật khẩu keystore** (đặt lúc chạy `setup.bat`), rồi **mật khẩu `chatapp`** (đặt ở bước 2). Khi gõ mật khẩu, màn hình không hiện ký tự.
2. Ở lần chạy đầu, server tự tạo bảng và nạp các tài khoản trong `config/users.properties`. Kiểm tra trong Workbench bằng câu sau; kết quả phải có `an`, `binh`, `chi`:
   ```sql
   USE securechat;
   SELECT username FROM users;
   ```
3. Mở client như bình thường (`run-gui.bat` hoặc `connect.bat`).

## Lỗi thường gặp

- **`Access denied for user 'chatapp'@'localhost'`:** mật khẩu gõ vào `run-server-mysql.bat` khác mật khẩu đã đặt ở bước 2. Gõ lại cho đúng, hoặc đổi mật khẩu bằng `ALTER USER` như trên.
- **`Communications link failure` / không kết nối được MySQL:** MySQL chưa chạy. Kiểm tra bằng `Get-Service MySQL*`, rồi chạy `Start-Service <tên dịch vụ>` với quyền Administrator.
- **`Public Key Retrieval is not allowed`:** cách đúng là bật SSL trên MySQL. Nếu MySQL chạy ngay trên máy này, có thể dùng cách tắt kiểm tra sau (giữ nguyên dấu ngoặc kép):
  ```powershell
  .\run-server-mysql.bat --db-url "jdbc:mysql://localhost:3306/securechat?allowPublicKeyRetrieval=true"
  ```
- **`Thiếu CHAT_DB_PASSWORD`:** bạn đang chạy lệnh `java` trực tiếp. Hãy đặt `$env:CHAT_DB_PASSWORD` trước, hoặc dùng `run-server-mysql.bat`.
- **`Thư mục dữ liệu không khớp với cơ sở dữ liệu`:** thư mục `data-mysql/` không đi cùng database đang dùng. Xem phần "Giữ an toàn dữ liệu" bên dưới.
- **`Đã có một server khác đang dùng cơ sở dữ liệu này`:** một server chat khác đang chạy với database này; mỗi database chỉ cho một server.

## Nâng cao (có thể bỏ qua)

### Chuyển dữ liệu JSON cũ sang MySQL

Chỉ làm **trước lần chạy server MySQL đầu tiên**, vì công cụ chỉ nhập vào database trống và thư mục `data-mysql/` trống. Trước khi chạy, tắt server JSON rồi build jar bằng `mvn package -DskipTests`.

```powershell
$env:CHAT_DB_PASSWORD = "<mật-khẩu-chatapp>"
java -cp target/secure-tcp-chat.jar com.example.securechat.server.DbImportTool
```

- Công cụ không sửa `data/` hay file tài khoản.
- Tham số tùy chọn: `--users`, `--from` (mặc định `data`), `--to` (mặc định `data-mysql`), `--db-url`, `--db-user`. Nếu dùng `--to` khác mặc định thì chạy server với `--data <thư mục đó>`.
- Nếu bị ngắt giữa chừng:
  - Lỗi `Thư mục đích không trống`: xóa thư mục đích rồi chạy lại.
  - Lỗi `Cơ sở dữ liệu đã có dữ liệu`: lần trước đã nhập xong, **đừng xóa** gì cả.

### Tài khoản trong chế độ MySQL

- Sau lần nạp đầu tiên, tài khoản chỉ nằm trong database. Sửa `config/users.properties` không còn tác dụng, và tài khoản mới đăng ký không được ghi vào file.
- Nếu không có `config/users.properties` ở lần chạy đầu, database sẽ không có tài khoản nào.

### Xem ERD

Sau khi server đã chạy ít nhất một lần, trong Workbench chọn **Database → Reverse Engineer**, rồi chọn `securechat`. ERD là sơ đồ quan hệ giữa các bảng.

### Giữ an toàn dữ liệu

- Không sửa bảng khi server đang chạy, vì server giữ một phần dữ liệu trong bộ nhớ.
- Database và thư mục `data-mysql/` là **một cặp**: sao lưu và khôi phục cùng nhau. Đừng xóa hay sửa `data-mysql/files/.store-id`.
- File `.bin` mà database không biết được chuyển vào `data-mysql/files/orphaned/`, không bị xóa. Chế độ JSON cũng làm vậy với `data/files/orphaned/`. Kiểm tra xong thì tự xóa.
- Chạy lại chế độ JSON (`run-server.bat`) sẽ dùng `data/`; dữ liệu tạo trong chế độ MySQL không có ở đó.

### Tham số của `run-server-mysql.bat`

- Tham số thêm vào sau tên script được chuyển thẳng cho server, ví dụ `run-server-mysql.bat --port 5001`.
- Nếu đã đặt `CHAT_CERT_PASSWORD` hoặc `CHAT_DB_PASSWORD` thì script không hỏi mật khẩu tương ứng.
- Script chỉ build khi chưa có jar. Sau khi cập nhật code, chạy `mvn package -DskipTests` trước.
