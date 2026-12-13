# Vault system: server, web quản trị, card agent, app Android

Phần mềm cho đồ án "Quản lý mật khẩu bằng Smart Card". Applet nằm ở `..\PasswordVault`.

```
Web quản trị (React)  ──/api──▶  Vault server (Go) ──▶ MySQL
        │                          ▲        ▲
        └──▶ Card Agent (Java) ────┘        │  xác thực RSA, nhật ký, sao lưu
                  │ APDU                    │
            Simulator / đầu đọc ◀──── App Android (Kotlin)
                                    qua agent (/dev/session) khi dùng simulator,
                                    hoặc trực tiếp bằng NFC khi dùng thẻ thật
```

| Thư mục | Thành phần | Cổng |
|---|---|---|
| `server/` | API + phục vụ web đã build. Go, MySQL, JWT, bcrypt | 8080 |
| `web/` | Web quản trị. React + TypeScript + Vite | 5173 khi dev |
| `agent/` | Cầu nối trình duyệt / app ↔ thẻ. Java, dùng lại `VaultCard.java` của bộ test applet | 8765 |
| `app/` | App người dùng. Android, Jetpack Compose, Hilt | |
| `scripts/` | Chạy MySQL, server, agent, nối app Android, test end-to-end | |

Tài liệu khác:

- [docs/HUONG_DAN_APP_ANDROID.md](docs/HUONG_DAN_APP_ANDROID.md): chạy và kiểm thử app Android.
- [docs/KICH_BAN_DEMO.md](docs/KICH_BAN_DEMO.md): kịch bản demo cho giảng viên.
- [docs/LUONG_NGHIEP_VU.md](docs/LUONG_NGHIEP_VU.md): từng luồng nghiệp vụ đi qua web, agent, server, app và applet, kèm link tới dòng code.
- [docs/postman/vault-system.postman_collection.json](docs/postman/vault-system.postman_collection.json): mọi API của server và agent
  để gọi thử bằng Postman (Import file này, gọi "Đăng nhập" trước).

---

## Chạy nhanh (máy đã cài đặt xong)

Mở PowerShell tại thư mục `vault-system`:

| # | Việc | Lệnh / thao tác |
|---|---|---|
| 1 | Bật simulator | Eclipse: bật Java Card Simulator (cổng 9025). Console APDU: **Connect** → **Load, Install, Select** applet PasswordVault → **Disconnect** |
| 2 | Bật hệ thống | `.\scripts\start-dev.ps1 -Dev` |
| 3 | Mở web | http://127.0.0.1:8080 (mặc định `admin` / `admin123`) |
| 4 | *(App Android)* | Bật emulator trong Android Studio, chạy `.\scripts\android.ps1`, rồi Run app |
| 5 | Tắt | `.\scripts\stop-dev.ps1` |

`start-dev.ps1` bật MySQL, build web và server nếu cần, rồi mở hai cửa sổ "Vault server :8080" và
"Card Agent :8765". Cứ để hai cửa sổ đó mở; log và lỗi hiện ở đó.

### Tắt

```powershell
.\scripts\stop-dev.ps1              # tắt server, agent, Vite, MySQL và đóng các cửa sổ start-dev đã mở
.\scripts\stop-dev.ps1 -KeepMySql   # như trên nhưng giữ MySQL (khi chỉ cần khởi động lại server / agent)
.\scripts\stop-dev.ps1 -Simulators  # tắt luôn mọi simulator jcsw.exe
```

Đang dùng app Android thì trước đó bấm **Đăng xuất & Ngắt kết nối thẻ** trên app và đóng emulator.

> **Simulator chỉ nhận một kết nối một lúc.** Web, app Android và console Eclipse dùng chung simulator:
> khi một bên đang giữ, các bên khác thấy "Đầu đọc đang bận". Dùng xong bên nào thì nhả ra
> (Disconnect trong Eclipse, Đăng xuất trong app).

### Nếu gặp "running scripts is disabled on this system"

Windows mặc định chặn file `.ps1`. Chạy **một lần** (không cần quyền admin) rồi các lần sau không phải làm lại:

```powershell
Set-ExecutionPolicy -Scope CurrentUser RemoteSigned
```

Muốn chỉ mở cho cửa sổ hiện tại thì dùng `Set-ExecutionPolicy -Scope Process Bypass`. Cách này phải gõ lại mỗi lần mở PowerShell.

### Tuỳ chọn của các script

| Lệnh | Tác dụng |
|---|---|
| `.\scripts\start-dev.ps1 -Dev` | Chế độ dev: bật nút "Nạp thẻ trắng" trên web và cho app Android dùng simulator. **Nên luôn dùng khi phát triển.** |
| `.\scripts\start-dev.ps1 -Reader pcsc` | Dùng đầu đọc thẻ thật thay cho simulator |
| `.\scripts\start-dev.ps1 -Dev -WebDev` | Chạy thêm Vite ở http://localhost:5173 (sửa giao diện web, tự tải lại) |
| `.\scripts\stop-dev.ps1 -KeepMySql` | Tắt server và agent nhưng giữ MySQL chạy |
| `.\scripts\stop-dev.ps1 -Simulators` | Tắt luôn mọi simulator `jcsw.exe` |
| `.\scripts\android.ps1` | Nối emulator hoặc điện thoại với PC (`adb reverse` cổng 8080, 8765) và kiểm tra server, agent |
| `.\scripts\mysql.ps1 shell` | Mở mysql client vào CSDL `vault` (`status`, `start`, `stop` cũng có) |
| `.\scripts\agent.ps1 -Dev` | Chỉ chạy agent (khi đã có server chạy riêng) |

Sửa code server hoặc agent xong thì chạy `stop-dev.ps1 -KeepMySql` rồi `start-dev.ps1 -Dev`; script tự build lại.
Sửa code web: xoá `web\dist` để `start-dev.ps1` build lại, hoặc dùng `-WebDev`.

### Xem CSDL bằng giao diện (MySQL Workbench)

MySQL của dự án là bản portable, chạy ngầm và không có giao diện. Muốn xem hoặc sửa dữ liệu bằng giao diện thì
cài thêm **MySQL Workbench** (https://dev.mysql.com/downloads/workbench/) rồi nối vào MySQL đó. Không phải
sửa code hay script nào.

1. Bật MySQL: `.\scripts\start-dev.ps1 -Dev`, hoặc chỉ `.\scripts\mysql.ps1 start`.
2. Trong Workbench, bấm dấu **+** cạnh *MySQL Connections* rồi điền:

   | Trường | Giá trị |
   |---|---|
   | Hostname | `127.0.0.1` |
   | Port | `3306` |
   | Username | `vault` (hoặc `root` nếu cần toàn quyền) |
   | Password | `vault_dev_pw` (với `root` thì để trống) |
   | Default Schema | `vault` |

3. **Test Connection** → **OK**, rồi mở kết nối vừa tạo.

Workbench chỉ nối được khi MySQL đang chạy. `stop-dev.ps1` tắt MySQL, nên muốn tắt server và agent mà vẫn
xem được dữ liệu thì dùng `stop-dev.ps1 -KeepMySql`.

---

## Cài đặt lần đầu (máy mới)

Cần có sẵn:

- JDK 17 trở lên (`java`, `javac` trong PATH).
- Java Card SDK: tools ở `C:\javacard\tools`, simulator ở `C:\javacard\simulator`. Nếu để chỗ khác thì đặt biến môi
  trường `JC_HOME_TOOLS` và `JC_HOME_SIMULATOR`.
- Eclipse có plugin Java Card (để bật simulator và dùng console APDU).
- Android Studio (chỉ cần nếu chạy app Android).

Các bước:

```powershell
Set-ExecutionPolicy -Scope CurrentUser RemoteSigned   # cho phép chạy script, 1 lần
cd C:\Users\<bạn>\eclipse-workspace\vault-system

# Go, Node.js, MySQL bản portable vào %USERPROFILE%\tools (không cần quyền admin).
# Script này đã bị xoá khỏi repo ở commit 5a8b01e; lấy lại từ lịch sử git rồi chạy:
git restore --source=71d62b6 -- scripts/setup-tools.ps1
.\scripts\setup-tools.ps1

.\scripts\mysql.ps1 init                   # tạo CSDL vault, user vault / vault_dev_pw
..\PasswordVault\scripts\build-applet.ps1  # build file CAP (agent -Dev cần file này)
.\scripts\start-dev.ps1 -Dev
```

Lần chạy đầu, server tự tạo `server\data\secrets.json` (ba khoá chủ: `jwtSecret`, `adminMasterKey`, `recoveryMasterKey`)
và tài khoản `admin` / `admin123`. File cũ thiếu `recoveryMasterKey` thì server tự thêm vào khi khởi động.
Đăng nhập web rồi đổi mật khẩu ở trang Tài khoản.

> **Sao lưu `server\data\secrets.json`.** Mất file này thì không khoá, thu hồi hay khôi phục được các thẻ đã phát hành.
> Lộ file này thì ai có thẻ trong tay cũng khôi phục được thẻ (đặt PIN mới, đọc két). File này không có trong git.

---

## Kiểm thử

```powershell
..\PasswordVault\scripts\test-applet.ps1     # 352 test applet trên simulator
cd server; go test ./...; cd ..              # mật mã (khớp với applet), challenge, đồng bộ thao tác chờ
.\scripts\e2e-test.ps1                       # 76 test end-to-end (server + agent -Dev + thẻ)
```

`e2e-test.ps1` nạp lại thẻ trắng trên simulator nó dùng, nên thẻ đang có trên simulator sẽ mất.
Bộ test applet xoá thẻ trên simulator nó chạy; xem mục 0 và 12 của kịch bản demo để dùng simulator riêng (cổng 9026).

Kiểm thử app Android: xem [docs/HUONG_DAN_APP_ANDROID.md](docs/HUONG_DAN_APP_ANDROID.md).

---

## Thiết kế bảo mật

- **adminKey riêng từng thẻ**: `HMAC-SHA256(khoá chủ, "VAULT-ADMIN-KEY" | cardId)[0..16]`. Khoá chủ nằm trong
  `server/data/secrets.json` (tự sinh lần đầu).
- Agent không giữ bí mật nào: mỗi thao tác admin là một request, trong đó agent gửi ADMIN_CHALLENGE, nhờ server tính
  phản hồi (bằng token admin của người đang đăng nhập web), gửi ADMIN_AUTH rồi thực hiện lệnh - không có APDU nào chen giữa.
- Agent chỉ nghe `127.0.0.1` và từ chối request có `Origin` lạ, để trang web khác không điều khiển được thẻ.
- Các endpoint `/dev/*` của agent (nạp thẻ trắng, phiên APDU cho app Android) chỉ bật khi chạy với `--dev`.
  Không dùng `-Dev` khi triển khai thật.
- Challenge RSA do **server** sinh (32 byte, dùng 1 lần, hạn 2 phút) và server kiểm chữ ký bằng khoá công khai trong CSDL.
- Thao tác khi thẻ không cắm được ghi vào `pending_action`; lần sau thẻ kết nối, server từ chối thẻ và cấp token hạn chế
  (scope `pending`) chỉ đủ để app ghi thao tác đó lên thẻ.
- **Quyền admin có phạm vi** (P1 của ADMIN_AUTH: 0 toàn quyền, 1 chỉ khoá, 2 chỉ mở khoá, 3 chỉ thu hồi). App nằm trong tay
  người dùng, nên `/pending/response` không trả `AES(adminKey, challenge)` mà trả `AES(K_scope, challenge)` với
  `K_scope = SHA256("VAULT-ADM-SCOPE" | phạm vi | adminKey)[0..15]`, phạm vi đúng thao tác đang chờ. Thẻ chỉ cho phiên đó
  làm đúng một việc: app không dùng phản hồi này để tự mở khoá thẻ, thu hồi hay khôi phục được (thẻ trả `6982`).
  Agent tại quầy (có token admin) dùng toàn quyền qua `/admin-response`.
- **Khôi phục khi quên cả PIN lẫn PUK** (chỉ admin, tại quầy): lúc phát hành, thẻ bọc Master Key thêm một lần bằng
  `recoveryKey = HMAC-SHA256(recoveryMasterKey, "VAULT-RECOVERY-KEY" | cardId)[0..16]` (thẻ không lưu recoveryKey).
  Sai PUK 5 lần thẻ chuyển sang **Khoá PUK (06)**, dữ liệu còn nguyên. Admin đối chiếu giấy tờ, nhập lý do; agent xin
  server blob `AES(K_tran, recoveryKey)`, xác thực admin toàn quyền rồi gửi ADMIN_RECOVER kèm PIN, PUK mới. Thẻ kiểm
  MK gỡ ra bằng `mkCheck` trước khi bọc lại, sai thì `6300` và không đổi gì. Mỗi lần xin blob đều ghi nhật ký `RECOVER_KEY`.
  Thẻ phát hành trước khi có tính năng này không khôi phục được.
- CSDL không chứa PIN, PUK hay mật khẩu két. Bản sao lưu là file VBK1 đã mã hoá trên thẻ.

## API chính

| Nhóm | Endpoint |
|---|---|
| Admin | `POST /api/admin/login`, `POST /api/admin/password`, `GET /api/stats`, `GET /api/logs` |
| Thẻ (admin) | `GET /api/cards`, `GET /api/cards/{id}`, `GET /api/cards/next-id`, `POST /api/cards`, `POST /api/cards/{id}/issue-key`, `/activate`, `/admin-response`, `/lock`, `/unlock`, `/revoke`, `/recovery-blob`, `/recovered`, `DELETE /api/cards/{id}` (chỉ thẻ chờ kích hoạt) |
| Xác thực thẻ (công khai) | `POST /api/auth/challenge`, `POST /api/auth/verify` → token thẻ |
| App người dùng (token thẻ) | `POST /api/app/logs`, `POST /api/app/state`, `GET/POST /api/app/backups`, `GET /api/app/backups/{bid}` |
| Đồng bộ thao tác chờ | `POST /api/cards/{id}/pending/response` (trả `action`, `scope`, `response`), `POST /api/cards/{id}/pending/done` |
| Card Agent | `GET /health`, `GET /card`, `POST /card/issue`, `POST /card/sign`, `POST /card/admin`, `POST /card/recover` |
| Card Agent (chỉ `--dev`) | `POST /dev/blank-card`, `POST /dev/session/open`, `POST /dev/session/apdu`, `POST /dev/session/close` |

## Cấu hình server (biến môi trường hoặc `server/.env`)

`VAULT_ADDR` (mặc định `127.0.0.1:8080`), `VAULT_DB_DSN`, `VAULT_SECRETS_FILE`, `VAULT_WEB_DIR`,
`VAULT_ADMIN_USER` / `VAULT_ADMIN_PASSWORD` (chỉ dùng để tạo admin đầu tiên).

## Giới hạn hiện tại

- `/pending/done` tin trạng thái thẻ app báo lên. App gian báo "đã khoá" mà không khoá thẻ thì cũng không được lợi:
  server vẫn giữ `LOCKED` / `REVOKED` và từ chối thẻ.
- Chưa giới hạn số lần đăng nhập sai của admin (nên thêm rate limit khi triển khai thật).
- Server chạy HTTP; triển khai thật cần HTTPS (reverse proxy).
- Kho challenge nằm trong RAM: khởi động lại server thì challenge đang chờ mất (thẻ chỉ cần xin challenge mới).
- Server và agent chỉ nghe `127.0.0.1`: app Android tới được qua `adb reverse` (emulator hoặc điện thoại cắm USB),
  hoặc qua `10.0.2.2` (chỉ emulator). Điện thoại dùng Wi-Fi không kết nối được.
