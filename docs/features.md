# Tính năng và giao thức chi tiết

Tài liệu tham khảo cho giao diện kiểu Zalo, bạn bè, hồ sơ, nhóm và các message JSON tương ứng. Cách cài đặt và chạy nằm ở [`README.md`](../README.md).

## Giao diện

Cách mở giao diện và tài khoản demo: xem [`README.md`](../README.md). Có thể dùng GUI và client console cùng lúc.

- Cột trái có người dùng (chat riêng) và nhóm; GUI không còn **Phòng chung**. Chọn một người để chat riêng; nút **+** cạnh tên mình mở hộp **Tạo nhóm**. Khi chưa chọn hội thoại, khung chat hiện `Chọn một cuộc trò chuyện để bắt đầu`. Trong một nhóm, nút **ⓘ** ở đầu khung chat (tooltip **Thông tin nhóm**) mở cửa sổ thông tin nhóm.
- Nút **Đăng xuất** nằm ở cuối cột trái (dưới danh sách hội thoại); sau khi xác nhận, cửa sổ quay về màn hình đăng nhập. Chuột phải một chat riêng trong cột trái để chọn **Hủy kết bạn** (chi tiết ở phần bạn bè bên dưới).
- Chọn hội thoại để nạp tối đa 50 tin gần nhất từ server, kể cả tin gửi khi mình offline. Tin mới có số chưa đọc; chấm xanh/xám thể hiện online/offline.
- Nhập tin rồi Enter hoặc **Gửi**. Nút **😊** chèn emoji tại vị trí con trỏ.
- Nút đính kèm **+** cạnh ô nhập chọn **Ảnh**, **Video** hoặc **File**. File tối đa **25 MB**, không gửi file rỗng. Bấm ảnh để xem lớn. Mọi bong bóng đính kèm (ảnh, video, âm thanh, file) đều có nút **Lưu về máy** để lưu bản gốc, kể cả khi đang tải hoặc tải lỗi; khi lưu, trạng thái hiện **Đang lưu…** rồi **Đã lưu: tên file**, hoặc **Không lưu được tệp này** nếu lỗi (tệp cũ ở nơi lưu được giữ nguyên).
- Bấm micro để bắt đầu ghi, bấm lần nữa để gửi tin nhắn thoại. Ghi tối đa **60 giây**, WAV PCM 16 kHz, 16-bit mono; cần micro khả dụng.
- Bấm tên hoặc ảnh của mình ở cột trái để mở **Thông tin tài khoản** (hồ sơ của mình); chi tiết ở **Trang hồ sơ** bên dưới. Giao diện không hiển thị chữ **TLS** ở màn hình đăng nhập hay cửa sổ chính; kết nối vẫn đi qua TLS như các mục trên.
- Video (**MP4, M4V, MOV**) và âm thanh phát ngay trong khung chat (xem mục **Video/âm thanh** bên dưới). Tệp không giải mã được sẽ hiện thông báo cùng nút **Lưu về máy**. Nếu tải lỗi, bong bóng hiện **Không tải được tệp này**, tên và dung lượng tệp, cùng nút **Thử tải lại** (tải lại thật, không mở hộp thoại lưu). Emoji trong bảng chọn 😊 hiển thị bằng ảnh màu Twemoji; emoji khác hiển thị theo font, có thể đơn sắc.

## Video/âm thanh

- Video, tin nhắn thoại WAV, MP3 và M4A được giải mã bằng **FFmpeg 7.1** đóng gói sẵn qua **JavaCV 1.5.11** (bản FFmpeg của bytedeco, giấy phép **LGPL**). Không mở trình phát ngoài và không tải codec lúc chạy, nên không phụ thuộc codec của Windows.
- Chỉ đóng gói thư viện native cho **Windows x86_64**; trên hệ điều hành hoặc kiến trúc khác, video và âm thanh không phát được.
- Thư viện này làm jar nặng khoảng **42 MB**.
- Bong bóng video có ảnh xem trước, nút ▶/⏸, thanh tua và thời gian. Mỗi lúc chỉ một mục được phát; chuyển hội thoại hoặc đóng cửa sổ thì dừng.

## Tiêu chí chấm và test tự động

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

Test image/video/sound kiểm tra truyền đúng byte và metadata. Việc hiển thị, phát codec, thu micro và tương tác GUI được ghi riêng tại [`docs/acceptance-zalo.md`](acceptance-zalo.md); kết quả chưa kiểm tra được không được xem là PASS.

## Dữ liệu trên server

`data/history/` chứa lịch sử, `data/groups.json` chứa nhóm, `data/files/` chứa file gốc và metadata. Không commit dữ liệu này. FileId luôn là UUID chuẩn; tên file người gửi không được dùng làm đường dẫn server. Message có khoảng trống cho metadata lịch sử để cả tin trực tiếp và replay luôn tuân giới hạn 4096 byte. File cache của GUI nằm trong `%TEMP%/securechat-cache/<username>`.

Phân công agent và các quyết định tích hợp nằm tại [`docs/agent-workflow.md`](agent-workflow.md).

## Kết bạn, tìm kiếm và hồ sơ

> Chat riêng (P2P, kể cả gửi file vào DM) yêu cầu hai người là bạn bè.

**Quy tắc bạn bè**

- Gửi tin hoặc file vào DM khi chưa là bạn: server trả lỗi `NOT_FRIENDS`, khung chat hiện `Hai bạn chưa là bạn bè`.
- Tạo nhóm: mọi thành viên được mời phải là bạn của người tạo, nếu không server trả `NOT_FRIENDS`.
- Không đổi: trạng thái online vẫn gửi cho tất cả; luật file theo từng hội thoại (dung lượng, loại file, nhóm, DM).
- GUI không còn **Phòng chung**. Kênh lobby vẫn nằm trên server cho client console `ClientMain` và TC01–TC06 (README, mục Kiểm thử); GUI không hiển thị và không gửi tin vào kênh này.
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

- Số test tổng: xem README, mục Kiểm thử.
- Test mới cho tính năng này: `ChatServerFriendTest`, `ChatServerProfileTest`, `ChatClientExtTest`, `ChatStateTest`, `AvatarImagesTest`.
- Chưa kiểm tra bằng tay: các thao tác GUI của kết bạn, hủy kết bạn, đăng xuất, tìm kiếm và hồ sơ. Trạng thái nằm tại [`docs/acceptance-zalo.md`](acceptance-zalo.md) (**Chờ kiểm tra thủ công**).

## Nhóm và thông tin nhóm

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

**Chưa kiểm tra bằng tay:** thao tác GUI của nhóm. Trạng thái nằm tại [`docs/acceptance-zalo.md`](acceptance-zalo.md) (**Chờ kiểm tra thủ công**).
