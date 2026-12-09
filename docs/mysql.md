# Lưu trữ MySQL chi tiết

Các bước rút gọn nằm ở [`README.md`](../README.md#4-chạy-với-mysql-tùy-chọn). Câu lệnh SQL hay dùng khi demo: [`mysql-lenh-co-ban.txt`](mysql-lenh-co-ban.txt).

Mặc định server lưu dữ liệu bằng file JSON. Chế độ MySQL (tùy chọn, cần MySQL Server 8 trở lên) lưu tài khoản, bạn bè, hồ sơ, nhóm, lịch sử và metadata file trong database; nội dung file đính kèm vẫn nằm trên đĩa, trong `data-mysql/files/`.

## Cài MySQL Server (làm một lần)

MySQL chỉ cần cài trên **máy chạy server chat**; máy client không cần. User `chatapp` do script tạo chỉ đăng nhập được từ `localhost`, nên MySQL và server chat phải nằm trên cùng một máy.

1. **Tải và cài MySQL Community Server 8 trở lên** (bản MSI cho Windows) tại https://dev.mysql.com/downloads/mysql/. Khi trình cài hỏi cấu hình:
   - giữ cổng **3306**;
   - đặt mật khẩu cho **root** và ghi nhớ mật khẩu này;
   - chọn chạy MySQL như **Windows Service**, tự khởi động cùng Windows.
2. **Tải và cài MySQL Workbench** tại https://dev.mysql.com/downloads/workbench/.
3. **Kiểm tra MySQL đang chạy** (PowerShell):
   ```powershell
   Get-Service MySQL*                       # Status phải là Running
   Test-NetConnection localhost -Port 3306  # TcpTestSucceeded : True
   ```
   Nếu dịch vụ đang dừng: `Start-Service <tên dịch vụ ở trên>` (cần quyền Administrator).
4. **Mở Workbench**, bấm vào kết nối **Local instance** (`root@localhost:3306`) và nhập mật khẩu root.

## Tạo database và chạy server

1. Trong Workbench: **File → Open SQL Script…**, chọn `scripts/mysql-setup.sql`. Đổi `DOI_MAT_KHAU_NAY` thành mật khẩu cho user `chatapp`, rồi bấm biểu tượng tia sét để chạy cả script.
2. Kiểm tra lại bằng `SHOW DATABASES;`: kết quả phải có `securechat` và `securechat_test`.
3. Bấm đúp `run-server-mysql.bat`, nhập mật khẩu keystore rồi mật khẩu `chatapp`. Ở lần chạy đầu, server tự tạo bảng và nạp tài khoản mẫu.
4. Kiểm tra trong Workbench bằng `USE securechat; SELECT username FROM users;`: kết quả phải có `an`, `binh`, `chi`.
5. Mở client như bình thường (`run-gui.bat` hoặc `connect.bat`).

Các lỗi hay gặp:
- `Access denied for user 'chatapp'@'localhost'`: mật khẩu `chatapp` sai. Đổi lại bằng root theo hướng dẫn trong [`mysql-lenh-co-ban.txt`](mysql-lenh-co-ban.txt).
- `Public Key Retrieval is not allowed`: xem cuối file này.

## Chi tiết từng bước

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
