# Hướng dẫn chạy và kiểm thử app Android

App người dùng của hệ thống Vault. Người dùng mở két mật khẩu trên thẻ bằng PIN, xem, thêm và sửa mật khẩu,
sửa hồ sơ, đổi PIN, sao lưu và khôi phục. Mã nguồn ở `vault-system\app` (Kotlin, Jetpack Compose, Hilt, OkHttp).

## 1. App nói chuyện với thẻ thế nào

App có hai chế độ, chọn ở màn hình Kết nối:

| Chế độ | Thẻ | Đường đi | Cần gì trên PC |
|---|---|---|---|
| **Simulator (PC)** | Thẻ trên Java Card Simulator | App → Card Agent :8765 (`/dev/session/*`) → simulator :9025 | Server, agent chạy `-Dev` |
| **Thẻ NFC thật** | Thẻ Java Card áp vào điện thoại | App → NFC → thẻ | Chỉ server |

Ở cả hai chế độ, app gọi Vault server (:8080) để xác thực RSA, ghi nhật ký, đồng bộ trạng thái và lưu bản sao lưu.

Chế độ Simulator dùng một **phiên dev** trên agent. Agent giữ kết nối tới simulator từ lúc app kết nối đến lúc app
đăng xuất, để trạng thái PIN trên thẻ không bị mất giữa các lệnh. Trong suốt phiên đó:

- Web quản trị hiện "Đầu đọc đang bận" và coi như **thẻ không cắm**.
- Console APDU của Eclipse không Connect được.

Đây là thiết kế, không phải lỗi.

## 2. Chuẩn bị (làm một lần)

1. Cài Android Studio (bản mới; project dùng AGP 9.4 và compileSdk 37).
2. **File → Open**, chọn thư mục `vault-system\app` (đúng thư mục `app`, không phải `vault-system`). Đợi Gradle sync xong.
3. **Device Manager** → tạo một emulator, API 24 trở lên.

## 3. Chạy hằng ngày

Mở PowerShell tại `vault-system`.

1. **Eclipse**: bật Java Card Simulator (cổng 9025). Console APDU: **Connect** → **Load, Install, Select** applet → **Disconnect**.
2. **Bật hệ thống**, nhớ có `-Dev`:
   ```powershell
   .\scripts\start-dev.ps1 -Dev
   ```
3. **Phát hành thẻ** nếu thẻ trên simulator còn trắng: mở http://127.0.0.1:8080 → **Phát hành thẻ**. Ví dụ dùng PIN
   `123456`, PUK `12345678`. Phải phát hành **trước** khi kết nối app, vì lúc app giữ simulator thì web không đọc được thẻ.
4. **Bật emulator** trong Android Studio.
5. **Nối emulator với PC**:
   ```powershell
   .\scripts\android.ps1
   ```
   Script chạy `adb reverse` cho cổng 8080 và 8765, rồi kiểm tra server và agent có chạy đúng chế độ dev không.
   **Chạy lại mỗi khi emulator khởi động lại** (`adb reverse` mất khi emulator tắt).
6. **Run** app (nút ▶ trong Android Studio).
7. Trên app: chọn **Simulator (PC)** → **Kết nối thẻ & Xác thực RSA** → nhập PIN → vào két.
### Tắt

1. App: tab **Bảo mật** → **Đăng xuất & Ngắt kết nối thẻ**. Bước này nhả simulator cho web và Eclipse.
   Nếu tắt app ngang (Stop trong Android Studio) mà chưa đăng xuất, xem mục "Đầu đọc đang bận mãi" ở phần Xử lý sự cố.
2. Đóng emulator. `adb reverse` tự mất theo, không phải gỡ.
3. Tắt hệ thống trên PC:
   ```powershell
   .\scripts\stop-dev.ps1              # tắt server, agent, MySQL và các cửa sổ start-dev đã mở
   .\scripts\stop-dev.ps1 -KeepMySql   # giữ MySQL, khi chỉ cần khởi động lại server / agent
   ```

### Không dùng `android.ps1`

Ở màn hình Kết nối, bấm biểu tượng **Cấu hình kết nối** và sửa hai địa chỉ:

- Vault Server URL: `http://10.0.2.2:8080`
- Card Agent Bridge URL: `http://10.0.2.2:8765`

`10.0.2.2` là địa chỉ của PC khi nhìn từ emulator. Cách này chỉ dùng được với emulator.

### Điện thoại thật và thẻ NFC

1. Bật **USB debugging** trên điện thoại, cắm USB vào PC.
2. `.\scripts\android.ps1`. Lệnh này nối cổng 8080 để app gọi được server, vì server chỉ nghe `127.0.0.1`.
3. Trên app chọn **Thẻ NFC thật**, rồi áp thẻ vào mặt sau điện thoại.

Thẻ phải đã được phát hành trên web bằng đầu đọc thật (`.\scripts\start-dev.ps1 -Reader pcsc`).

## 4. Các bước kiểm thử

Thẻ dùng trong ví dụ: PIN `123456`, PUK `12345678`. Sau mỗi bước, kiểm tra thêm trang **Nhật ký** trên web. Trang này xem
được cả khi app đang kết nối; chỉ các thao tác cần đọc thẻ (phát hành, khoá trực tiếp trên thẻ…) mới phải đợi app đăng xuất.

### 4.1 Kết nối và xác thực

| # | Test | Thao tác | Kết quả đúng |
|---|---|---|---|
| 1 | Thẻ trắng | Web: **Phát hành thẻ → Nạp thẻ trắng**. App: kết nối | Báo "Thẻ trắng (chưa phát hành)" |
| 2 | Kết nối thành công | Phát hành thẻ trên web, rồi app kết nối | Sang màn hình "Mở khoá két mật khẩu", hiện mã thẻ và "Còn 3/3 lượt PIN". Web hiện "Đầu đọc đang bận" |
| 3 | Agent không ở chế độ dev | Chạy `start-dev.ps1` không có `-Dev`, app kết nối | Báo lỗi "Chỉ dùng được khi agent chạy với --dev" |
| 4 | Không tới được PC | Tắt emulator, bật lại, **không** chạy `android.ps1`, rồi kết nối | Báo "Không kết nối được" |

### 4.2 PIN và PUK

| # | Test | Thao tác | Kết quả đúng |
|---|---|---|---|
| 5 | PIN đúng | `123456` | Vào màn hình chính, 3 tab: Két mật khẩu / Hồ sơ / Bảo mật |
| 6 | PIN sai | Nhập sai 1 rồi 2 lần | Số lượt giảm còn 2/3, 1/3. Nhật ký web: `PIN_FAIL` |
| 7 | Khoá PIN | Nhập sai lần thứ 3 | Chuyển sang màn hình PUK. Web: thẻ ở trạng thái khoá PIN, nhật ký `PIN_BLOCKED` |
| 8 | Mở bằng PUK | PUK `12345678` + PIN mới (nhập 2 lần) → **Mở khoá & Đặt PIN mới** | Quay về màn hình PIN, đăng nhập được bằng PIN mới. Nhật ký: `PUK_UNBLOCK` |
| 9 | Quên PIN | Ở màn hình PIN bấm **Quên PIN? Mở khoá bằng PUK** | Sang màn hình PUK |
| 10 | Đổi PIN | Tab **Bảo mật → Đổi mã PIN**: PIN hiện tại + PIN mới → **Cập nhật PIN** | Thành công. Đăng xuất, kết nối lại, PIN mới dùng được. Nhật ký: `CHANGE_PIN` |

Sai PUK 5 lần thì thẻ chuyển sang **Khoá PUK**: app báo "mang thẻ tới quầy", không nhập PIN hay PUK được nữa.
Dữ liệu vẫn còn. Để mở lại: cắm thẻ vào agent, trên web vào chi tiết thẻ → **Khôi phục PIN và PUK** (nhập PIN mới,
PUK mới, lý do, xác nhận đã kiểm giấy tờ). Sau đó app đăng nhập được bằng PIN mới, két còn nguyên.
Nhật ký: `PUK_BLOCKED` (app), `RECOVER_KEY` và `RECOVER` (admin).

### 4.3 Két mật khẩu

| # | Test | Thao tác | Kết quả đúng |
|---|---|---|---|
| 11 | Thêm | Nút **+** → Dịch vụ, Tên đăng nhập, Mật khẩu, URL, Nhóm, Ghi chú → lưu | Mục mới hiện trong danh sách, kèm "Ô số …". Nhật ký: `ADD_ENTRY` |
| 12 | Sinh mật khẩu | Trong hộp thêm, bấm **Sinh mật khẩu trên thẻ** | Ô mật khẩu được điền bằng mật khẩu do thẻ sinh |
| 13 | Xem / sao chép | Biểu tượng **Hiện mật khẩu**, **Sao chép** | Hiện đúng mật khẩu, dán ra nơi khác được. Nhật ký: `VIEW_PASSWORD`, `COPY_PASSWORD` |
| 14 | Sửa | **Sửa** một mục, đổi vài trường (để trống mật khẩu thì giữ mật khẩu cũ) | Thông tin cập nhật. Nhật ký: `EDIT_ENTRY` |
| 15 | Xoá | **Xoá** một mục | Mục biến mất. Nhật ký: `DELETE_ENTRY` |
| 16 | Tìm kiếm | Gõ vào ô tìm → **Tìm trên thẻ** | Chỉ hiện mục khớp |
| 17 | Lọc nhóm | Chọn một nhóm, rồi **Tất cả** | Lọc đúng nhóm |
| 18 | Giới hạn | Tên dịch vụ dài hơn 32 byte (tiếng Việt có dấu tốn 2–3 byte mỗi chữ) | Báo lỗi, không làm hỏng thẻ |

### 4.4 Hồ sơ

| # | Test | Thao tác | Kết quả đúng |
|---|---|---|---|
| 19 | Sửa hồ sơ | Tab **Hồ sơ → Sửa hồ sơ**: Họ tên, Ngày sinh (`2004-05-17`), Email, Số điện thoại | Lưu được, kết nối lại vẫn còn |
| 20 | Ngày sinh sai | Ngày sinh không đúng 10 ký tự | Bị từ chối |
| 21 | Ảnh đại diện | Kéo một file ảnh vào cửa sổ emulator để có ảnh trong máy → **Đổi ảnh** | Ảnh hiện ra (đã nén xuống ≤ 3 KB), kết nối lại vẫn còn |

### 4.5 Sao lưu và khôi phục

| # | Test | Thao tác | Kết quả đúng |
|---|---|---|---|
| 22 | Sao lưu | Tab **Bảo mật**: nhập passphrase (8–64 ký tự) → **Tạo bản sao lưu** | Danh sách "Khôi phục từ Server" có thêm "Bản #…" |
| 23 | Khôi phục | Xoá vài mục trong két → chọn bản sao lưu → nhập đúng passphrase → **Khôi phục** | Các mục đã xoá quay lại. Nhật ký: `RESTORE` |
| 24 | Sai passphrase | Khôi phục với passphrase sai | Báo lỗi, két không đổi |

### 4.6 Quản trị viên tác động lên thẻ

| # | Test | Thao tác | Kết quả đúng |
|---|---|---|---|
| 25 | Khoá khi thẻ có mặt | App đăng xuất → web: thẻ → **Khoá thẻ** (báo "đã thực hiện trên thẻ") → app kết nối lại | App báo "Thẻ đang bị khoá". Web **Mở khoá** → app kết nối lại được |
| 26 | Khoá chờ đồng bộ | **Trong lúc app đang kết nối**, web: thẻ → **Khoá thẻ**. Web thấy thẻ "không cắm" nên báo "Chờ khoá trên thẻ". App đăng xuất rồi kết nối lại | App báo thẻ bị khoá, kèm "Đã đồng bộ lệnh LOCK…". Trên web, nhãn "Chờ khoá trên thẻ" biến mất |
| 27 | Khoá rồi mở khi thẻ vắng | Thẻ đang hoạt động, app đang kết nối. Web: **Khoá thẻ** rồi **Mở khoá** ngay. App đăng xuất rồi kết nối lại | Hai thao tác tự triệt tiêu: web không còn nhãn chờ, app vào thẳng màn hình PIN, không có thông báo đồng bộ |
| 28 | Thu hồi | Web: **Thu hồi** thẻ → app kết nối | App báo thẻ đã bị thu hồi. Thao tác này **không đảo ngược được**: nạp thẻ trắng và phát hành thẻ mới để test tiếp |

Với test 26 và 27: nếu web kịp ghi lệnh lên thẻ ngay lúc app vừa đăng xuất, thì app sẽ không còn thao tác chờ nào để
đồng bộ. Gặp trường hợp này, chuyển web sang trang khác (ví dụ Nhật ký) trước khi app kết nối lại.

## 5. Xử lý sự cố

| Hiện tượng | Nguyên nhân | Cách xử lý |
|---|---|---|
| "Không kết nối được", timeout | Emulator không tới được PC | Chạy lại `.\scripts\android.ps1`; kiểm tra cửa sổ server và agent còn mở |
| "Chỉ dùng được khi agent chạy với --dev" | Agent chạy thiếu `-Dev` | `.\scripts\stop-dev.ps1 -KeepMySql` rồi `.\scripts\start-dev.ps1 -Dev` |
| Web hoặc Eclipse báo "Đầu đọc đang bận" mãi | App vẫn giữ phiên, hoặc app bị tắt ngang (Stop trong Android Studio, kill app) mà chưa đăng xuất | Mở app → kết nối → **Đăng xuất & Ngắt kết nối thẻ**. Hoặc khởi động lại agent |
| App báo lỗi thẻ (ví dụ "Mất kết nối với thẻ") dù `android.ps1` báo server, agent đều chạy | Console Eclipse đang Connect, hoặc simulator chưa bật | Eclipse: **Disconnect**, hoặc bật simulator |
| "Thẻ không có applet Vault" | Simulator chưa Load/Install applet | Eclipse: Connect → Load, Install, Select → Disconnect; hoặc web **Nạp thẻ trắng** |
| "Cảnh báo thẻ giả" | Chữ ký RSA không khớp khoá công khai trong CSDL (thẻ giả, hoặc CSDL đã bị xoá thẻ rồi phát hành lại khác) | Nạp thẻ trắng và phát hành lại |
| `android.ps1` báo không thấy adb | Thiếu Android SDK Platform-Tools hoặc SDK ở chỗ khác | Cài trong Android Studio (SDK Manager → SDK Tools), hoặc `.\scripts\android.ps1 -Adb <đường dẫn adb.exe>` |

Khi cần báo lỗi, gửi kèm: thông báo trên app, log trong cửa sổ "Vault server :8080" và "Card Agent :8765", và Logcat
trong Android Studio (lọc theo `com.example.cardrecognition`).
