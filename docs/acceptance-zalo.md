# Nghiệm thu Secure Chat kiểu Zalo

Ngày kiểm tra: **21/11/2026**. Môi trường: Windows x64, JDK 25, Maven 3.10.1; source vẫn biên dịch với `release=17`, JavaFX 21.0.5.

## Kiểm thử tự động

| Lệnh / phạm vi | Kết quả |
| --- | --- |
| `mvn -q test` trên mã tích hợp cuối | **142 test, 0 failure, 0 error, 0 skipped**, 23 test suite |
| Bộ test gốc | Giữ đủ 75 test và assertion hành vi; helper chờ message bỏ qua metadata mới, helper biên byte dùng message có timestamp/lịch sử |
| `CriteriaEndToEndTest` | **11/11 PASS**: p2p, group, file, emoji, history, image, video, sound, state, time, sender |
| `ChatServerConversationTest`, `ChatServerFileTest` | 8 + 7 test PASS trong hai lần chạy toàn bộ và một lượt chạy riêng; gồm ACL, restart, lịch sử offline, upload lỗi/dở và tải 2 MB đồng thời chat |
| `MediaCacheTest` | 2/2 PASS: đường dẫn an toàn, hai caller dùng chung future tải, byte khớp và không lộ `.part` |
| `ChatClientExtTest` | 9/9 PASS: DM, file 300 KB, lỗi quyền/file thiếu, bảo vệ file đích, upload đồng thời, giới hạn dung lượng/dòng và đóng nhiều download đang chờ |
| `mvn -q -DskipTests package` | PASS; tạo `target/secure-tcp-chat.jar` gồm JavaFX và `GuiLauncher` |
| `mvn -q javafx:run` | PASS; cửa sổ đăng nhập hiển thị, đóng cửa sổ thì Maven kết thúc exit 0 |
| Chạy lại `ChatClientTest` sau khi tách thư mục dữ liệu test | 9/9 PASS; test không ghi lịch sử vào `data/` của ứng dụng |

Các test media xác minh giao thức, metadata và nội dung byte. Video test dùng byte mẫu MP4; không dùng kết quả đó để xác nhận codec phát được. Test âm thanh tạo WAV một giây bằng code; không dùng micro thật.

## Những gì đã quan sát trên JavaFX

Đã mở jar bằng `GuiLauncher`, quan sát trực tiếp cửa sổ đăng nhập tiếng Việt và bố cục xanh/trắng. Dùng server kiểm thử cục bộ `localhost:5000`, chứng chỉ tạm trong `target/smoke/`, dữ liệu riêng trong `target/smoke/data/`.

- Đăng nhập tài khoản demo `an` thành công; danh sách hiện Phòng chung, `binh`, `chi`.
- Gửi `Kiểm tra GUI qua TLS 😀` trong Phòng chung; nhận server echo, bong bóng bên phải, nền xanh nhạt, giờ và vạch **Hôm nay**.
- Mở bảng 40 emoji, chọn **👍**, thấy emoji chèn vào ô nhập; gửi và thấy echo trong timeline.
- Chọn `binh`; tên hội thoại đổi đúng, hiện **Không hoạt động** và chấm trạng thái xám.
- Mở hộp **Tạo nhóm**; thấy ô tên và checkbox `binh`, `chi`. Chưa hoàn tất tạo nhóm qua thao tác GUI; việc tạo/nhận/chat nhóm đã được test qua TLS.

Không có kết luận PASS cho thao tác chưa quan sát được.

Lần quan sát trên được ghi trước khi GUI bỏ Phòng chung; trên `feat/zalo-social`, GUI không còn hiển thị Phòng chung.

## Checklist thao tác GUI còn có thể chạy lại

Chuẩn bị server theo README, mở ba GUI `an`, `binh`, `chi`; mỗi client phải tin chứng chỉ của server đó. Cột tự động thể hiện kiểm thử giao thức; cột GUI chỉ phản ánh các bước quan sát thực tế.

| Tiêu chí | Thao tác trên GUI | Kết quả mong đợi | Tự động | GUI |
| --- | --- | --- | --- | --- |
| P2P | `an` và `binh` đã là bạn sẵn khi server khởi động; `an` chọn `binh`, gửi một tin; đối chiếu cả ba cửa sổ | Chỉ `an` và `binh` thấy tin, `chi` không thấy | PASS | Đã mở DM; gửi/nhận hai GUI chờ kiểm tra thủ công |
| Group | Bấm **+** cạnh tên mình, nhập tên, chọn `binh`, **Tạo nhóm**; gửi vào nhóm | Nhóm hiện ở hai thành viên, `chi` không nhận; vẫn còn sau restart | PASS | Đã mở hộp tạo nhóm; hoàn tất tạo/chat qua GUI chờ kiểm tra thủ công |
| File | Đính kèm → **File**, chọn PDF; `binh` bấm **Lưu về máy**, chọn nơi lưu | Lưu được file gốc, byte khớp; trạng thái **Đang lưu…** rồi **Đã lưu: tên file**; chat vẫn tiếp tục | PASS | Chờ kiểm tra thủ công |
| Emoji | Bấm **😊**, chọn **👍**, gửi | Chèn đúng tại caret và nhận đúng emoji | PASS | **PASS** cho chọn/chèn/gửi/echo |
| History | Đóng `binh`; `an` gửi DM; mở lại `binh`, chọn `an` | Hiện tin cũ và tin gửi lúc offline, không nhân đôi live/history | PASS | Chờ kiểm tra thủ công qua hai GUI |
| Image | Đính kèm → **Ảnh**, chọn PNG; bấm thumbnail phía nhận | Thumbnail giữ tỉ lệ, mở được ảnh lớn; **Lưu về máy** lưu đúng ảnh gốc, SHA256 khớp | PASS | Chờ kiểm tra thủ công |
| Video | Đính kèm → **Video**, chọn MP4 H.264/AAC; phía nhận bấm ▶, tua, tạm dừng | Phát trong khung chat; `binh` bấm **Lưu về máy** khi đang tải và sau khi phát, file lưu có SHA256 khớp; codec lỗi có thông báo và nút lưu | PASS | Chờ kiểm tra thủ công |
| Sound | Bấm micro, ghi 3 giây, bấm dừng; phía nhận bấm ▶; thử giới hạn 60 giây | Gửi WAV, nghe lại được; giới hạn thời gian đúng; thiếu micro có thông báo; **Lưu về máy** lưu đúng WAV, SHA256 khớp | PASS | Chờ kiểm tra thủ công |
| State | Giữ `an` mở; đăng nhập/đóng `binh` ở cửa sổ thứ hai | Chấm và nhãn đổi online/offline ngay | PASS | Đã thấy offline; chuyển trạng thái hai GUI chờ kiểm tra thủ công |
| Time | Gửi tin, quan sát giờ dưới bong bóng và vạch ngày | Hiện `HH:mm`, phân ngày; timestamp do server cấp | PASS | **PASS** cho giờ và vạch Hôm nay |
| Sender | `an` và `binh` cùng gửi vào nhóm | Tin mình phải, tin người khác trái; tên và avatar đúng người | PASS | Tin mình bên phải đã quan sát; tin người khác chờ kiểm tra thủ công |
| Friend | `moi` là tài khoản mới: chọn **Chưa có tài khoản? Đăng ký** (GUI tự đăng nhập sau khi đăng ký); xem cột trái của `moi`; `moi` tìm `@an` trong **Thêm bạn**, bấm **Kết bạn**; `an` bấm **Đồng ý** trong **Lời mời kết bạn** | Trước khi kết bạn, `moi` không có hội thoại riêng nào và nút đổi thành **Đã gửi lời mời** sau khi bấm; sau khi đồng ý, hai bên hiện **Bạn bè**, `an` xuất hiện ở cột trái của `moi` và DM gửi được. Việc server chặn DM giữa hai người chưa là bạn (`NOT_FRIENDS`, `Hai bạn chưa là bạn bè`) không có điểm vào trên GUI nên chỉ kiểm bằng test tự động | PASS (`ChatServerFriendTest`, `ChatClientExtTest`) | Chờ kiểm tra thủ công |
| Logout | `an` bấm **Đăng xuất** ở cuối cột trái, xác nhận; `binh` đang mở cửa sổ của mình, còn `chi` không mở ở cửa sổ nào (đóng cửa sổ `chi` nếu đang mở); sau đó đăng nhập `chi` trong cùng cửa sổ vừa đăng xuất | Về màn hình đăng nhập trong cùng cửa sổ; `binh` thấy `an` offline ngay; cửa sổ vừa đăng nhập `chi` không hiện gì từ phiên `an` cũ (hội thoại, tin nhắn, thông báo) | PASS (`CriteriaEndToEndTest.presenceReflectsDisconnectAndReconnect`, `SessionGuardTest.staleCallbacksIgnoredAfterLogout`) | Chờ kiểm tra thủ công |
| Unfriend | `an` và `binh` gửi cho nhau vài tin, `binh` để mở DM với `an`; `an` chuột phải hội thoại `binh` → **Hủy kết bạn**, xác nhận; kiểm tra DM ở cả hai bên; khởi động lại server, đăng nhập lại cả `an` và `binh`, kiểm tra hai người vẫn không là bạn; kết bạn lại | DM biến mất ở cả hai bên; khung chat đang mở của `binh` về `Chọn một cuộc trò chuyện để bắt đầu`; sau khi khởi động lại server vẫn không là bạn; kết bạn lại thì DM và các tin đã gửi trước đó quay lại | PASS (`ChatServerFriendTest`, `ChatStateTest`, `ChatClientExtTest`, `ServerMainSeedTest.seedRunsOncePerDataDirectory`); gửi DM khi chưa là bạn bị `NOT_FRIENDS` không có điểm vào trên GUI, chỉ kiểm bằng `ChatServerFriendTest.dmAfterUnfriendRejected` | Chờ kiểm tra thủ công |
| Search | Bấm **Thêm bạn**, gõ `@binh`; gõ một phần tên hiển thị có dấu đã đặt (ví dụ đặt `Đức`, gõ `duc`); thử truy vấn rỗng hoặc trên 30 ký tự | Tìm đúng theo ID và theo tên không dấu; tối đa 10 kết quả, không có chính mình, bạn bè lên trước; truy vấn rỗng/quá dài bị từ chối (`INVALID_QUERY`) | PASS (`ChatServerFriendTest`, `ChatStateTest`) | Chờ kiểm tra thủ công |
| Profile | Mở **Thông tin tài khoản** từ tên mình ở cột trái, bấm **Chỉnh sửa**; sửa **Tên hiển thị**, bấm **Đổi ảnh đại diện**, chọn ảnh lớn, rồi **Lưu**; `binh` xem avatar của `an` | Tên mới hiện ở hai bên và cho mọi người đang online (kể cả người chưa là bạn, trong nhóm); ảnh được cắt vuông, 128×128 PNG, không quá 256 KB; tên trống hoặc quá 30 ký tự Unicode bị từ chối (`INVALID_PROFILE`); ảnh không phải PNG hoặc lớn hơn 128×128 bị server từ chối (`FILE_INVALID`); `binh` xem được nhưng không đổi được ảnh của `an` | PASS (`ChatServerProfileTest`, `AvatarImagesTest`) | Chờ kiểm tra thủ công |
| Group info | Mở nhóm rồi bấm **ⓘ** ở đầu khung chat; xem danh sách thành viên và huy hiệu **Trưởng nhóm**; bấm **Thêm thành viên** rồi chọn một bạn của mình; chủ nhóm thử **Đổi tên nhóm** | Người được thêm hiện trong danh sách ở mọi cửa sổ và nhóm có thông báo `… đã thêm … vào nhóm`; tên mới hiện ở mọi cửa sổ; **ⓘ** không xuất hiện trong chat riêng | PASS (`ChatServerGroupTest`, `GroupInfoDialogTest`, `ChatStateTest`) | Chờ kiểm tra thủ công |
| Owner | `an` tạo nhóm với `binh` và `chi`; `binh` và `chi` mở **Thông tin nhóm**; `an` bấm **Rời nhóm** và xác nhận; sau đó `binh` (chủ nhóm mới) bấm **Xóa khỏi nhóm** với `chi`; cuối cùng `binh` thêm lại `chi` và `chi` mở nhóm | Huy hiệu **Trưởng nhóm** chuyển sang `binh` ngay trên các cửa sổ còn mở, không cần đăng nhập lại; có thông báo `an đã rời nhóm` và `binh trở thành trưởng nhóm`; `chi` không thấy **Đổi tên nhóm** hay **Xóa khỏi nhóm**; sau khi bị xóa, nhóm biến mất khỏi danh sách của `chi` ngay; sau mỗi thông báo, dòng xem trước trong sidebar chỉ hiện nội dung thông báo, không có tiền tố người gửi; khi được thêm lại, `chi` mở nhóm vẫn thấy lịch sử của nhóm. Nếu server từ chối một yêu cầu quyền, thông báo là `Chỉ trưởng nhóm mới làm được việc này` | PASS (`ChatServerGroupTest`, `ChatStateTest`) | Chờ kiểm tra thủ công |
| Shared files | `an` gửi vào nhóm một ảnh PNG, một video MP4 và một PDF; `binh` mở **Thông tin nhóm**, xem tab **Ảnh/Video** rồi **File**, bấm **Lưu về máy** ở PDF | Tab **Ảnh/Video** có ảnh và video, tab **File** có PDF, mới nhất trước; **Lưu về máy** lưu đúng bản gốc (SHA256 khớp); tab trống hiện `Chưa có ảnh hoặc video` hoặc `Chưa có file` | PASS (`ChatServerFileTest`, `ChatClientExtTest`, `GroupInfoDialogTest`) | Chờ kiểm tra thủ công |
| Edit profile | `an` bấm tên mình, **Chỉnh sửa**; đổi **Tên hiển thị**, **Ngày sinh** (`dd/MM/yyyy`), **Giới tính** thành Nữ, **Giới thiệu**; bấm **Lưu**. Mở lại **Chỉnh sửa**, bấm **✕** ở **Ngày sinh** rồi **Lưu**. Thử nhập ngày sau hôm nay vào **Ngày sinh**. `binh` đóng cửa sổ hồ sơ của `an` (nếu đang mở) rồi mở lại sau bước đầu. | Hồ sơ hiện giá trị mới; `binh` (bạn) thấy ngày sinh, giới tính và giới thiệu. Sau khi xóa ngày sinh hiện `Chưa cập nhật`. Ngày sai hiện `Ngày sinh không hợp lệ` và **Lưu** bị khóa. Giới thiệu quá 100 ký tự không nhập thêm được. Người lạ không thấy các trường này (kiểm ở hàng Profile view). | PASS (`ProfileWindowTest.editSavesTheChangesAndAsksForMyProfileAgain`, `ProfileStoreTest.birthDateRules`, `ProfileStoreTest.bioRules`) | Chờ kiểm tra thủ công |
| Cover | `an` bấm tên mình, **Chỉnh sửa**, **Đổi ảnh bìa**; chọn một ảnh ngang (ví dụ 1600×900) rồi **Lưu**. Mở lại **Chỉnh sửa**, **Đổi ảnh bìa**, chọn một file không phải ảnh (ví dụ file `.txt` đổi tên thành `.png`). Sau mỗi lần, `binh` đóng cửa sổ hồ sơ của `an` (nếu đang mở) rồi mở lại. | Ảnh bìa được cắt tỷ lệ 3:1 và hiện ở hồ sơ của `an` trên `binh`; người lạ cũng thấy ảnh bìa (kiểm ở hàng Profile view). File lỗi báo `Không thể dùng ảnh này làm ảnh bìa`, ảnh bìa cũ không đổi. | PASS (`ChatServerAlbumTest.coverUpload`, `AvatarImagesTest.coverIsThreeToOne`, `AvatarImagesTest.coverStepsDownWhenTooLarge`, `AvatarImagesTest.coverRejectsNonImage`) | Chờ kiểm tra thủ công |
| Album post + delete | `an` bấm tên mình, **Đăng ảnh**; chọn ảnh, nhập **Chú thích** 200 ký tự có dấu tiếng Việt, bấm **Đăng ảnh**. Đăng thêm một ảnh không có chú thích. Chọn một file trên 10 MB (ví dụ 11 MB) rồi **Đăng ảnh**. Bấm **Xóa ảnh** ở ảnh có chú thích, xác nhận; ảnh không chú thích còn lại trong album. `binh` đóng cửa sổ hồ sơ của `an` (nếu đang mở) rồi mở lại sau mỗi bước. | Ảnh có chú thích hiện dưới ảnh; ảnh không có chú thích không có dòng chú thích. File trên 10 MB báo `Ảnh vượt quá 10 MB` và không được đăng. `binh` thấy ảnh mới dưới `Hôm nay` khi mở lại hồ sơ; sau khi xóa, ảnh có chú thích biến khỏi hồ sơ của `an`, ảnh còn lại vẫn hiện. | PASS (`ChatServerAlbumTest.ownerUploadsAlbumPhotoWithCaption`, `ChatServerAlbumTest.ownerDeletesAlbumPhoto`, `ChatServerAlbumTest.albumRejectsOverTenMegabytes`, `ChatClientExtTest.albumPhotoOverTenMegabytesRejectedLocally`, `ProfileWindowTest.postedPhotoAppearsWithItsCaptionAndCanBeDeleted`) | Chờ kiểm tra thủ công |
| Profile view (bạn / người lạ / mình) | Chuẩn bị: mở GUI của `binh`, `an` và `la`; `la` là tài khoản mới (**Chưa có tài khoản? Đăng ký**, GUI tự đăng nhập), chưa có bạn nào. Mở DM `binh`–`an`. Đóng mọi cửa sổ hồ sơ đang mở. 1) `binh` bấm tên `an` trong tiêu đề DM, xem **Thông tin cá nhân**, `Nhóm chung (N)` và mục **Hình ảnh**; bấm một ảnh để xem lớn. 2) `la`: **Thêm bạn**, gõ `@an`, bấm kết quả. 3) `an` bấm tên mình ở cột trái. | 1) Thấy đủ thông tin và ảnh, có **Nhắn tin** và **Hủy kết bạn**. 2) Chỉ thấy tên, ảnh, ảnh bìa, **Kết bạn**, dòng `Kết bạn để xem thông tin và hình ảnh` và `Nhóm chung (0)`; không có mục **Hình ảnh**, nhưng ảnh bìa vẫn hiện. 3) Chỉ có **Chỉnh sửa** và **Đăng ảnh**; không có `Nhóm chung` và không có nút quan hệ. | PASS (`ChatServerProfileTest.unfriendHidesDetails`, `ChatServerAlbumTest.strangerCannotListOrDownloadAlbum`, `ProfileWindowTest.albumPhotosShowByDayWithCaptionAndOpenLarge`, `ProfileWindowTest.entryPointsOpenTheProfile`) | Chờ kiểm tra thủ công |
| Profile unfriend | Sau hàng Profile view, `binh` và `an` vẫn là bạn; `binh` bấm tiêu đề DM với `an` để mở hồ sơ, rồi bấm **Hủy kết bạn** trong cửa sổ hồ sơ và xác nhận. Sau đó kết bạn lại từ cửa sổ hồ sơ (`binh` bấm **Kết bạn**, `an` bấm **Đồng ý**). | Cửa sổ hồ sơ chuyển sang chế độ người lạ ngay: không còn **Nhắn tin**, không còn **Thông tin cá nhân** và **Hình ảnh**, hiện `Kết bạn để xem thông tin và hình ảnh`. DM đang mở của `binh` về `Chọn một cuộc trò chuyện để bắt đầu`, không có lỗi. DM biến mất ở cả hai bên, như hàng Unfriend ở trên. | PASS (`ProfileWindowTest.friendProfileTurnsIntoTheStrangerViewAfterUnfriend`, `ChatServerFriendTest.dmAfterUnfriendRejected`) | Chờ kiểm tra thủ công |
| No TLS text | Mở GUI, xem màn hình đăng nhập, màn hình chính, hộp **Thông tin nhóm**, **Thêm bạn**, **Thông tin tài khoản** và **Chỉnh sửa**; tìm chữ `TLS` trên giao diện. | Không có chữ `TLS` trên giao diện. README vẫn mô tả kết nối TLS (mục 1–8). | Không có test tự động; chuỗi giao diện kiểm bằng tay | Chờ kiểm tra thủ công |
| MySQL storage | Chạy `run-server-mysql.bat`, mở hai GUI (`an`, `binh`); `an` gửi một tin riêng, một tin vào nhóm và một ảnh. Trong Workbench, trên database `securechat`, chạy `SELECT * FROM messages ORDER BY id DESC LIMIT 5`. Khởi động lại server, đăng nhập lại và mở các hội thoại đó. Chi tiết ở mục **Lưu trữ MySQL** bên dưới | Hai bên nhận đủ tin và ảnh; câu truy vấn thấy các tin vừa gửi; sau khi khởi động lại server lịch sử vẫn còn | PASS (`MySqlUserStoreTest`, `MySqlFriendStoreTest`, `MySqlGroupStoreTest`, `MySqlProfileStoreTest`, `MySqlHistoryStoreTest`, `MySqlFileStoreTest`, `DatabaseTest`, `StorageTest`, `MySqlServerTest`, `ServerMainImportTest`) | Chờ kiểm tra thủ công |
| MySQL import | Khi database `securechat` còn trống (chưa chạy server MySQL lần nào) và `data-mysql/` chưa có hoặc trống: tắt server JSON, chạy `DbImportTool` theo README mục 12, rồi chạy `run-server-mysql.bat` và đăng nhập lại | Công cụ in số lượng đã nhập theo từng loại; tài khoản, bạn bè, hồ sơ, nhóm, lịch sử và file cũ hiện lại như ở chế độ JSON; `data/` không đổi | PASS (`DbImportToolTest`) | Chờ kiểm tra thủ công |

Lưu ý nhánh `feat/zalo-social`: khác `main`, chat riêng (P2P, DM, kể cả gửi file vào DM) yêu cầu hai người là bạn bè. Các hàng P2P, History, File và phần kiểm tra thủ công bên dưới cần hai người là bạn; `an`, `binh`, `chi` đã là bạn của nhau từ lần khởi động đầu tiên với một thư mục dữ liệu (`ServerMain`, đánh dấu bằng `data/friends-seeded`); sau khi hủy kết bạn với tài khoản mẫu, họ vẫn không là bạn sau khi khởi động lại server. Tài khoản mới phải làm hàng Friend trước. GUI không còn Phòng chung; trạng thái online không đổi. Hồ sơ (tên hiển thị, ảnh) hiển thị cho mọi người đăng nhập, không chỉ bạn bè. Nên thử thêm bằng tay hai tình huống: đăng ký tài khoản mới rồi đặt ảnh đại diện ngay trong cùng phiên; đổi tên hiển thị rồi xem tên đó trong nhóm hoặc kết quả tìm kiếm từ một tài khoản chưa là bạn.

## Kiểm tra thủ công nút Lưu về máy

Trạng thái: **Chờ kiểm tra thủ công**. Chưa có người kiểm tra trên hai tài khoản, nên không bước nào trong mục này được ghi PASS; kết quả chỉ được điền sau khi thao tác thật được thực hiện.

Chuẩn bị: chạy `run-server.bat`, mở hai GUI bằng `run-gui.bat` (`an` gửi, `binh` nhận, cùng mở hội thoại riêng giữa hai người; trên nhánh này `an` và `binh` đã là bạn sẵn nhờ `ServerMain` (nếu chưa hủy kết bạn trước đó); tài khoản mới (ví dụ `moi`) cần làm hàng Friend trước). Chuẩn bị một PDF và một MP4 cỡ 20–25 MB (để kịp quan sát lúc đang tải), một PNG, và micro để ghi tin nhắn thoại.

1. `an` gửi PDF bằng **Đính kèm → File**; `binh` bấm **Lưu về máy** và chọn nơi lưu. Trạng thái hiện **Đang lưu…** và nút bị khóa, sau đó hiện **Đã lưu: tên file** và nút bấm lại được. — **Chờ kiểm tra thủ công**
2. `an` gửi MP4 bằng **Đính kèm → Video**; `binh` bấm **Lưu về máy** ngay khi bong bóng còn **Đang tải …** và chọn nơi lưu (nếu tải xong trước khi kịp bấm thì gửi lại tệp). Cuối cùng trạng thái hiện **Đã lưu: tên file**, và file lưu đầy đủ (SHA256 khớp ở bước 6). — **Chờ kiểm tra thủ công**
3. `an` gửi MP4 bằng **Đính kèm → File**; bong bóng phát được. `binh` bấm **Lưu về máy**, sau đó bấm ▶ rồi lưu lại một lần nữa; cả hai lần đều hiện **Đã lưu: tên file**. — **Chờ kiểm tra thủ công**
4. `an` gửi PNG bằng **Đính kèm → Ảnh**; `binh` bấm **Lưu về máy** dưới thumbnail, file lưu mở được. — **Chờ kiểm tra thủ công**
5. `an` ghi và gửi một tin nhắn thoại; `binh` bấm **Lưu về máy** dưới bong bóng thoại, file WAV lưu nghe lại được. — **Chờ kiểm tra thủ công**
6. Chạy `certutil -hashfile "<đường dẫn tệp>" SHA256` cho tệp gốc và tệp đã lưu của từng bước; giá trị phải trùng nhau. Bản ghi thoại gốc bên gửi bị xóa sau khi gửi, nên so tệp WAV đã lưu với tệp `.bin` mới nhất trong `data\files` trên máy chạy server (ngay sau bước 5). — **Chờ kiểm tra thủ công**
7. Tạo lỗi tải rồi thử lại (giữ server chạy): — **Chờ kiểm tra thủ công**
   1. Đóng GUI của `binh`. `an` gửi một MP4 mới bằng **Đính kèm → Video** và chờ bong bóng bên `an` hiện nút ▶.
   2. Trên máy chạy server, thêm đuôi `.off` vào tệp `.bin` mới nhất trong `data\files`.
   3. Mở lại GUI của `binh` và chọn hội thoại với `an`: bong bóng hiện **Không tải được tệp này**, tên và dung lượng tệp, nút **Thử tải lại** và nút **Lưu về máy**.
   4. Bấm **Lưu về máy** và chọn một tên tệp mới: có hộp báo **Không thể hoàn tất thao tác**, trạng thái hiện **Không lưu được tệp này**, và không có tệp nào được tạo tại nơi đã chọn.
   5. Bỏ đuôi `.off`, rồi bấm **Thử tải lại**: không mở hộp thoại lưu, bong bóng tải lại và hiện nút ▶.
8. `an` gửi một tệp có tên tiếng Việt có dấu bằng **Đính kèm → File**; `binh` bấm **Lưu về máy**: tên gợi ý giữ đúng dấu, đổi sang tên khác rồi lưu thì trạng thái hiện **Đã lưu:** kèm đúng tên đã chọn. Windows không cho tạo tên chứa ký tự như `:` hoặc `?`, nên việc làm sạch ký tự không hợp lệ được kiểm bằng test tự động `suggestedNameSanitises`, không kiểm bằng tay. — **Chờ kiểm tra thủ công**

Ghi kết quả vào cuối từng bước và vào cột GUI của hàng tương ứng. Nếu thao tác lỗi, ghi nguyên văn thông báo lỗi và không đổi thành PASS.

## Lưu trữ MySQL

Ngày kiểm tra tự động: **09/12/2026**. Môi trường: Windows x64, JDK 24.0.2, Maven 3.9.12. Test MySQL chạy trên database `securechat_test` của MySQL cục bộ; database `securechat` không được dùng.

| Lệnh / phạm vi | Kết quả |
| --- | --- |
| `mvn -q clean test`, không đặt `CHAT_TEST_DB_*` | **813 test, 0 failure, 0 error, 139 skipped** (toàn bộ test MySQL), 674 test chạy |
| `mvn -q clean test`, có `CHAT_TEST_DB_*` | **813 test, 0 failure, 0 error, 0 skipped** |
| Sáu lớp `MySql*StoreTest` (kế thừa các lớp `*Contract` dùng chung với chế độ JSON) | 71/71 PASS |
| `DatabaseTest`, `StorageTest`, `MySqlServerTest`, `ServerMainImportTest` | 13 + 16 + 3 + 8 test PASS |
| `DbImportToolTest` | 28/28 PASS |
| `mvn -q -DskipTests package` | PASS; `target/secure-tcp-chat.jar` có đủ `com/mysql/cj/jdbc/Driver.class`, `com/zaxxer/hikari/HikariDataSource.class` và `securechat/schema.sql` (đếm được 3) |

### Kiểm tra thủ công trên MySQL

Trạng thái: **Chờ kiểm tra thủ công**. Chưa ai chạy hai GUI với `run-server-mysql.bat` trên database `securechat` thật, nên không bước nào được ghi PASS.

Chuẩn bị: làm bước tạo database ở README mục 12, chạy `mvn package -DskipTests` (script chỉ build khi chưa có jar). Muốn kiểm cả hàng **MySQL import** thì chạy `DbImportTool` **trước** lần chạy server MySQL đầu tiên.

1. Chạy `run-server-mysql.bat`, mở hai GUI bằng `run-gui.bat` (`an` và `binh`). — **Chờ kiểm tra thủ công**
2. `an` gửi `binh` một tin riêng (DM), gửi một tin vào một nhóm có `binh`, và gửi một ảnh; `binh` nhận đủ. — **Chờ kiểm tra thủ công**
3. Trong Workbench, chọn database `securechat`, chạy `SELECT * FROM messages ORDER BY id DESC LIMIT 5`: thấy các tin vừa gửi. — **Chờ kiểm tra thủ công**
4. Dừng server (Ctrl+C), chạy lại `run-server-mysql.bat`, đăng nhập lại: lịch sử DM, nhóm và ảnh vẫn còn. — **Chờ kiểm tra thủ công**

Ghi kết quả vào cuối từng bước và vào cột GUI của hàng tương ứng. Nếu thao tác lỗi, ghi nguyên văn thông báo lỗi và không đổi thành PASS.

## Giới hạn và lưu ý chạy lại

- File: trên 0 byte đến 25 MB; chunk raw 2048 byte; mọi dòng JSON ≤4096 byte. Có chừa chỗ cho cờ replay lịch sử.
- Ghi âm: WAV 16 kHz, 16-bit mono, tối đa 60 giây. Video và âm thanh giải mã bằng FFmpeg đóng gói sẵn, không phụ thuộc codec JavaFX hay codec của Windows; emoji trong bảng chọn 😊 hiển thị bằng ảnh màu Twemoji; emoji khác hiển thị theo font, có thể đơn sắc.
- Jar được build cho Windows x64. JavaFX có thể in cảnh báo unnamed-module/native-access/Unsafe trên JDK mới; cửa sổ và chat vẫn hoạt động ở lần kiểm tra. Có thể thêm `--enable-native-access=ALL-UNNAMED` khi chạy trên JDK 24+.
- Không lưu password kiểm thử hay chứng chỉ vào Git. Chỉ dừng các process được tạo cho lần nghiệm thu này; không dừng Java của ứng dụng khác trên máy.
- Sau nghiệm thu đã đóng cả GUI chạy từ jar và Maven, dừng server kiểm thử; cổng 5000 trống. Dữ liệu phát sinh từ test cũ đã chuyển vào `target/test-artifacts/`; các test hiện dùng thư mục tạm riêng.
- Workflow agent và lý do bổ sung bảo vệ collision lịch sử: [`agent-workflow.md`](agent-workflow.md).
