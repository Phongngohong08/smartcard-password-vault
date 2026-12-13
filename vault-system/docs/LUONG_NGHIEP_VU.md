# Các luồng nghiệp vụ và đường đi trong code

Tài liệu này đi theo từng nghiệp vụ, từ lúc người dùng bấm nút đến lúc lệnh chạy trên thẻ và ghi vào CSDL.
Mỗi bước có link tới đúng dòng code; trong VS Code bấm vào link (hoặc Ctrl + click trong preview) để mở file tại dòng đó.

Applet nằm ở repo bên cạnh (`..\PasswordVault`), nên link tới applet có dạng `../../PasswordVault/...`.

## Mục lục

0. [Bản đồ hệ thống](#0-bản-đồ-hệ-thống)
1. [Khởi động: server, agent, web](#1-khởi-động-server-agent-web)
2. [Admin đăng nhập web](#2-admin-đăng-nhập-web)
3. [Phát hành thẻ (5 bước)](#3-phát-hành-thẻ-5-bước)
4. [Kiểm tra thẻ thật / giả trên web](#4-kiểm-tra-thẻ-thật--giả-trên-web)
5. [Khoá, mở khoá, thu hồi khi thẻ đang cắm](#5-khoá-mở-khoá-thu-hồi-khi-thẻ-đang-cắm)
6. [Khoá, thu hồi khi thẻ không cắm (thao tác chờ)](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ)
7. [App: kết nối thẻ và xác thực RSA](#7-app-kết-nối-thẻ-và-xác-thực-rsa)
8. [App: PIN, PUK, đổi PIN](#8-app-pin-puk-đổi-pin) (kèm [khôi phục khi quên cả PIN lẫn PUK](#quên-cả-pin-lẫn-puk-admin-khôi-phục-tại-quầy))
9. [App: két mật khẩu](#9-app-két-mật-khẩu)
10. [App: hồ sơ và ảnh](#10-app-hồ-sơ-và-ảnh)
11. [App: sao lưu và khôi phục](#11-app-sao-lưu-và-khôi-phục)
12. [App: đăng xuất](#12-app-đăng-xuất)
13. [Nhật ký và thống kê](#13-nhật-ký-và-thống-kê)
14. [Phụ lục: các khoá, các trạng thái, bảng tra lệnh](#14-phụ-lục)

---

## 0. Bản đồ hệ thống

```
 Web quản trị (React, trình duyệt)                         App Android (Kotlin)
   │  fetch /api/...        │  fetch http://127.0.0.1:8765      │  HTTP /api/...      │ APDU
   ▼                        ▼                                   ▼                     ▼
 Vault server (Go) ◀──── Card Agent (Java) ◀──/dev/session/*── (chế độ simulator)   NFC (thẻ thật)
   │  MySQL                 │  APDU                                                  │
   ▼                        ▼                                                        ▼
 bảng cards, audit_logs,  Simulator :9025 / đầu đọc PC/SC  ───────────────────▶  VaultApplet (trên thẻ)
 backups, admins
```

Mỗi tầng có một "cửa vào" duy nhất. Muốn biết một request đi đâu, bắt đầu từ cửa vào đó:

| Tầng | Cửa vào | Ghi chú |
|---|---|---|
| Server | [main.go `routes()`](../server/main.go#L59) | Bảng URL → hàm xử lý. Ba loại quyền: không cần token, `a.admin(...)`, `a.card(...)` |
| Agent | [CardAgent.java `handle()`](../agent/src/vault/agent/CardAgent.java#L128) | `switch (route)` ở [dòng 172](../agent/src/vault/agent/CardAgent.java#L172) |
| Applet | [VaultApplet.java `process()`](../../PasswordVault/src/vault/VaultApplet.java#L584) | `switch (ins)` ở [dòng 614](../../PasswordVault/src/vault/VaultApplet.java#L614) |
| Web | [api.ts `api`](../web/src/lib/api.ts#L165) (gọi server), [agent.tsx `agent`](../web/src/lib/agent.tsx#L58) (gọi agent) | Các trang ở `web/src/pages/` |
| App | [VaultRepository.kt](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt) | Mọi màn hình (ViewModel) đều gọi qua đây. Dưới nó là `VaultCardClient` (APDU) và `VaultApiClient` (HTTP) |

Quy tắc chung của cả hệ thống:

- **Bí mật của người dùng chỉ nằm trên thẻ.** Server không biết PIN, PUK, Master Key hay mật khẩu trong két.
  Ngoại lệ có chủ đích: server giữ `RecoveryMasterKey`, nên **server cộng với thẻ trong tay** thì đặt lại được PIN
  và mở được két (để cứu chủ thẻ quên cả PIN lẫn PUK). Server một mình, hay thẻ một mình, vẫn không lấy được MK.
  Vì vậy việc khôi phục chỉ làm tại quầy, qua agent, có ghi nhật ký (xem [khôi phục](#quên-cả-pin-lẫn-puk-admin-khôi-phục-tại-quầy)).
- **Bí mật quản trị chỉ nằm trên server.** Agent và app không giữ adminKey; lần nào cần đều phải nhờ server tính.
- **Server quyết định thẻ có được dùng hay không** (cột `cards.status`). Thẻ tự giữ trạng thái của nó (`cardState`
  trong applet). Hai bên được đồng bộ qua [luồng 5](#5-khoá-mở-khoá-thu-hồi-khi-thẻ-đang-cắm) và [luồng 6](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ).

---

## 1. Khởi động: server, agent, web

### Server

Bắt đầu ở [main.go `main()`](../server/main.go#L24):

1. [`loadConfig()`](../server/config.go#L30): đọc biến môi trường và `.env`. Hạn token admin 8 giờ, token thẻ 30 phút,
   challenge RSA 2 phút ([config.go:39-41](../server/config.go#L39-L41)).
2. [`loadOrCreateSecrets()`](../server/config.go#L96): đọc `data/secrets.json`. Lần đầu chạy thì sinh ngẫu nhiên
   ba khoá ([dòng 101-103](../server/config.go#L101-L103)):
   - `JWTSecret`: ký token đăng nhập.
   - `AdminMasterKey`: khoá chủ, từ đó suy ra adminKey riêng của từng thẻ. Mất file này thì không quản trị được các thẻ cũ.
   - `RecoveryMasterKey`: khoá chủ, từ đó suy ra recoveryKey riêng của từng thẻ (khôi phục khi quên cả PIN lẫn PUK).
     File tạo từ trước khi có tính năng này thì server tự thêm khoá vào ([dòng 121](../server/config.go#L121)).
3. [`migrate()`](../server/db.go#L42): chạy [schema.sql](../server/schema.sql) để tạo bảng nếu chưa có.
4. [`bootstrapAdmin()`](../server/admin.go#L15): bảng `admins` trống thì tạo `admin` / `admin123`.
5. [`routes()`](../server/main.go#L59): gắn URL với hàm xử lý rồi nghe ở `127.0.0.1:8080`.

### Card Agent

Bắt đầu ở [CardAgent.java `main()`](../agent/src/vault/agent/CardAgent.java#L96). Agent nghe `127.0.0.1:8765`.
Mỗi request đi qua [`handle()`](../agent/src/vault/agent/CardAgent.java#L128):

1. Kiểm `Origin` ([dòng 135](../agent/src/vault/agent/CardAgent.java#L135)): chỉ web quản trị được gọi, trang web lạ bị chặn.
2. `/card/issue`, `/card/admin` và `/card/recover` bắt buộc có token admin ([dòng 163](../agent/src/vault/agent/CardAgent.java#L163)).
   Agent không tự kiểm token; nó chuyển token cho server và server kiểm.
3. Chia theo route ([dòng 172](../agent/src/vault/agent/CardAgent.java#L172)).

Mọi thao tác thẻ của web đi qua [CardAccess `with()`](../agent/src/vault/agent/CardAccess.java#L147):
kết nối → SELECT applet → chạy thao tác → **luôn** ngắt kết nối. Hàm này `synchronized`, nên các lệnh của một
request không bị request khác chen vào giữa.

### Web

[AgentProvider](../web/src/lib/agent.tsx#L85) hỏi agent mỗi 4 giây (`/health` và `/card`,
[dòng 106-111](../web/src/lib/agent.tsx#L106-L111)) để hiện "Agent sẵn sàng / có thẻ". Khi đang chạy thao tác dài
trên thẻ, trang gọi `setBusy(true)` để tạm dừng việc hỏi này.

---

## 2. Admin đăng nhập web

```
LoginPage ──POST /api/admin/login──▶ handleAdminLogin ──bcrypt──▶ bảng admins
          ◀──────── JWT (8 giờ) ────
```

1. [LoginPage.tsx `submit()`](../web/src/pages/LoginPage.tsx#L14) → [`api.login()`](../web/src/lib/api.ts#L166).
2. Server: [`handleAdminLogin()`](../server/admin.go#L35) so mật khẩu bằng bcrypt
   ([dòng 47](../server/admin.go#L47)). Sai thì ghi nhật ký `ADMIN_LOGIN` FAIL.
3. Đúng thì [`signToken()`](../server/httpx.go#L105) tạo JWT loại `admin`. Web lưu token bằng
   [`saveSession()`](../web/src/lib/api.ts#L114).

Từ đó mọi request của web đi qua [`request()`](../web/src/lib/api.ts#L128), tự gắn `Authorization: Bearer <token>`.
Phía server, middleware [`a.admin()`](../server/httpx.go#L132) gọi [`parseToken()`](../server/httpx.go#L116) để kiểm.
Server trả 401 thì web tự đăng xuất ([api.ts:149-151](../web/src/lib/api.ts#L149-L151)).

Đổi mật khẩu admin: [AccountPage.tsx](../web/src/pages/AccountPage.tsx#L13) → [`handleAdminPassword()`](../server/admin.go#L68).

---

## 3. Phát hành thẻ (5 bước)

Đây là luồng dài nhất và đi qua cả 4 tầng. Trang "Phát hành thẻ" chạy 5 bước trong
[IssuePage.tsx `run()`](../web/src/pages/IssuePage.tsx#L117). Lỗi ở bước nào thì bấm "Thử lại" sẽ chạy tiếp từ bước đó
(`run(from)`).

```
 Web              Agent                     Thẻ (applet)                 Server
  │ 0. GET /card ──▶ GET_STATUS ───────────▶ state = 00 (trắng)?
  │ 1. POST /card/issue
  │        ──────▶ POST /issue-key ─────────────────────────────────────▶ adminKey = HMAC(khoá chủ, cardId)
  │                ISSUE(cardId,PIN,PUK,adminKey) ▶ sinh RSA, MK; lưu adminKey
  │                VERIFY_PIN, SET_PROFILE, SET_AVATAR
  │                GET_PUBKEY x3 ──────────▶ trả (n, e)
  │        ◀────── (n, e)
  │ 2. POST /api/cards (n, e) ──────────────────────────────────────────▶ lưu, status = PENDING
  │ 3. POST /api/auth/challenge ────────────────────────────────────────▶ sinh challenge 32 byte
  │    POST /card/sign ─▶ INTERNAL_AUTH + GET_SIGNATURE x2 ▶ ký bằng khoá bí mật
  │ 4. POST /api/cards/{id}/activate (chữ ký) ──────────────────────────▶ kiểm chữ ký → ACTIVE
```

### Bước 0: kiểm tra thẻ trắng

[IssuePage.tsx:125-133](../web/src/pages/IssuePage.tsx#L125-L133) gọi `agent.card()` →
agent [`cardStatus()`](../agent/src/vault/agent/CardAgent.java#L206) → APDU `GET_STATUS (0x11)` →
applet [`getStatus()`](../../PasswordVault/src/vault/VaultApplet.java#L778). Thẻ phải ở trạng thái `UNISSUED`.

Không có thẻ trắng trên simulator thì bấm "Nạp thẻ trắng" (chỉ có khi chạy `-Dev`): `POST /dev/blank-card` →
[`blankCard()`](../agent/src/vault/agent/CardAgent.java#L395) → [`CardAccess.redeploy()`](../agent/src/vault/agent/CardAccess.java#L281)
cài lại applet.

### Bước 1: ghi thẻ (agent làm, một kết nối duy nhất)

Web: [IssuePage.tsx:136](../web/src/pages/IssuePage.tsx#L136) → [`agent.issue()`](../web/src/lib/agent.tsx#L61) →
agent [`issue()`](../agent/src/vault/agent/CardAgent.java#L231). Trong `cards.with(...)`:

| # | Agent | Đi xuống | Ở đó làm gì |
|---|---|---|---|
| a | [kiểm thẻ trắng :248](../agent/src/vault/agent/CardAgent.java#L248) | `GET_STATUS` | Kiểm lần nữa ngay trong kết nối này |
| b | [xin adminKey, recoveryKey :257](../agent/src/vault/agent/CardAgent.java#L257) | `POST /api/cards/{id}/issue-key` | Server [`handleIssueKey()`](../server/cards.go#L159) → [`deriveAdminKey()`](../server/cardcrypto.go#L35) = `HMAC-SHA256(AdminMasterKey, "VAULT-ADMIN-KEY" \| cardId)[0..15]` và [`deriveRecoveryKey()`](../server/cardcrypto.go#L44) = `HMAC-SHA256(RecoveryMasterKey, "VAULT-RECOVERY-KEY" \| cardId)[0..15]`. Chỉ cấp cho mã thẻ chưa phát hành hoặc đang `PENDING` |
| c | [ISSUE :266](../agent/src/vault/agent/CardAgent.java#L266) → [VaultCard.issue()](../../PasswordVault/tester/src/vault/tester/VaultCard.java#L107) | APDU `0x10`: `cardId \| lenPIN \| PIN \| lenPUK \| PUK \| adminKey \| recoveryKey` | Applet [`issue()`](../../PasswordVault/src/vault/VaultApplet.java#L671), xem bên dưới |
| d | [VERIFY_PIN :269](../agent/src/vault/agent/CardAgent.java#L269) | `0x20` | Mở phiên PIN, vì SET_PROFILE cần PIN |
| e | [SET_PROFILE :272](../agent/src/vault/agent/CardAgent.java#L272) | `0x40` | Applet [`setProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L1043) mã hoá hồ sơ bằng MK |
| f | [SET_AVATAR :277](../agent/src/vault/agent/CardAgent.java#L277) → [VaultCard.writeAvatar()](../../PasswordVault/tester/src/vault/tester/VaultCard.java#L209) | `0x42` nhiều lần, mỗi lần 192 byte | Applet [`setAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1087) |
| g | [GET_PUBKEY :282](../agent/src/vault/agent/CardAgent.java#L282) → [VaultCard.getPublicKey()](../../PasswordVault/tester/src/vault/tester/VaultCard.java#L138) | `0x12` ba lần: P1 = 0, 1 (hai nửa modulus), 2 (số mũ) | Applet [`getPubKey()`](../../PasswordVault/src/vault/VaultApplet.java#L792) |
| h | [LOGOUT :286](../agent/src/vault/agent/CardAgent.java#L286) | `0x23` | Đóng phiên PIN trước khi giao thẻ |

Trả về web: modulus (chuẩn hoá đúng 256 byte bằng [`toFixed()`](../agent/src/vault/agent/CardAgent.java#L480)) và số mũ.

**Bên trong applet `issue()`** ([VaultApplet.java:671](../../PasswordVault/src/vault/VaultApplet.java#L671)):

1. Chỉ chạy khi `cardState == UNISSUED` ([dòng 672](../../PasswordVault/src/vault/VaultApplet.java#L672)).
2. Tách dữ liệu, kiểm định dạng mã thẻ, PIN, PUK ([dòng 682-715](../../PasswordVault/src/vault/VaultApplet.java#L682-L715)).
3. **Sinh cặp khoá RSA-2048 trên thẻ**: `rsaKeyPair.genKeyPair()` ([dòng 725](../../PasswordVault/src/vault/VaultApplet.java#L725)).
4. **Nạp adminKey nhận từ server**: `adminKey.setKey(...)` ([dòng 730](../../PasswordVault/src/vault/VaultApplet.java#L730)).
5. **Sinh Master Key (MK)** 16 byte ngẫu nhiên ([dòng 734](../../PasswordVault/src/vault/VaultApplet.java#L734)).
6. Bọc MK bằng khoá suy ra từ PIN và từ PUK: [`deriveCredential()`](../../PasswordVault/src/vault/VaultApplet.java#L1974)
   gọi hai lần ([dòng 736, 738](../../PasswordVault/src/vault/VaultApplet.java#L736-L738)). Kết quả: `mkByPin`, `mkByPuk`, hash của PIN và PUK.
   Thêm bản bọc thứ ba ([dòng 743-748](../../PasswordVault/src/vault/VaultApplet.java#L743-L748)):
   `mkByRecovery = AES(recoveryKey, MK)` và `mkCheck = AES(MK, "VAULTRECOVERCHK!")`. Thẻ **không lưu** recoveryKey,
   dùng xong là xoá khỏi RAM, nên sau bước này chỉ server mở lại được bản bọc đó.
7. Ghi tất cả vào EEPROM trong một transaction, trạng thái thành `ACTIVE`
   ([dòng 757-767](../../PasswordVault/src/vault/VaultApplet.java#L757-L767)).

### Bước 2: lưu khoá công khai lên server

[IssuePage.tsx:147](../web/src/pages/IssuePage.tsx#L147) → [`api.registerCard()`](../web/src/lib/api.ts#L175) →
`POST /api/cards` → [`handleRegisterCard()`](../server/cards.go#L179):

- [`parseRSAPublicKey()`](../server/cardcrypto.go#L105) kiểm khoá đúng 2048 bit.
- Ghi vào bảng `cards` với `status = 'PENDING'` ([cards.go:231](../server/cards.go#L231)).

Phải có bước này trước bước 3, vì `/api/auth/challenge` chỉ phát challenge cho mã thẻ đã có trong CSDL.

### Bước 3: thẻ ký challenge

[IssuePage.tsx:154-156](../web/src/pages/IssuePage.tsx#L154-L156):

1. `api.challenge(cardId)` → [`handleCardChallenge()`](../server/cardauth.go#L17) →
   [`challenges.issue()`](../server/cardcrypto.go#L158): sinh 32 byte ngẫu nhiên, nhớ trong RAM 2 phút, gắn với mã thẻ.
2. `agent.sign(challenge)` → agent [`sign()`](../agent/src/vault/agent/CardAgent.java#L299):
   - `INTERNAL_AUTH (0x30)` → applet [`internalAuth()`](../../PasswordVault/src/vault/VaultApplet.java#L983):
     ký `"VAULTAUTH" | cardId | challenge` bằng khoá bí mật RSA ([dòng 1000-1012](../../PasswordVault/src/vault/VaultApplet.java#L1000-L1012)).
   - `GET_SIGNATURE (0x31)` hai lần → [`getSignature()`](../../PasswordVault/src/vault/VaultApplet.java#L1021):
     đọc hai nửa 128 byte của chữ ký.

### Bước 4: kích hoạt

[IssuePage.tsx:159](../web/src/pages/IssuePage.tsx#L159) → [`api.activate()`](../web/src/lib/api.ts#L176) →
[`handleActivate()`](../server/cards.go#L250):

1. [`challenges.take()`](../server/cardcrypto.go#L176): challenge phải đúng của thẻ này, chưa hết hạn, và bị xoá ngay (dùng một lần).
2. [`verifyCardSignature()`](../server/cardcrypto.go#L121): dựng lại `"VAULTAUTH" | cardId | challenge`, kiểm chữ ký
   bằng khoá công khai vừa lưu ở bước 2.
3. Khớp thì `status = 'ACTIVE'` ([cards.go:289](../server/cards.go#L289)) và ghi nhật ký `ISSUE`.

Bước này chứng minh khoá công khai đã lưu đúng là của chiếc thẻ đang cắm. Nếu ai đó tráo khoá công khai ở bước 2,
chữ ký sẽ không khớp.

Phát hành dở (thẻ kẹt ở `PENDING`) thì trên trang chi tiết thẻ có nút kích hoạt lại
([CardDetailPage.tsx `activate`](../web/src/pages/CardDetailPage.tsx#L91)) hoặc xoá
([`handleDeletePendingCard()`](../server/cards.go#L308)).

---

## 4. Kiểm tra thẻ thật / giả trên web

Trang chi tiết thẻ, nút "Kiểm tra RSA": [CardDetailPage.tsx `checkRsa`](../web/src/pages/CardDetailPage.tsx#L75).

1. `api.challenge(id)` → [`handleCardChallenge()`](../server/cardauth.go#L17).
2. `agent.sign(challenge)` → giống bước 3 ở trên.
3. `api.verify(...)` → [`handleCardVerify()`](../server/cardauth.go#L46):
   - Chữ ký sai → `401 BAD_SIGNATURE`, nhật ký "nghi thẻ giả" ([dòng 79-81](../server/cardauth.go#L79-L81)).
   - Chữ ký đúng nhưng thẻ `LOCKED` / `REVOKED` → `403` ([dòng 88-104](../server/cardauth.go#L88-L104)).
     Web hiểu là "thẻ thật nhưng đang bị khoá / thu hồi" ([CardDetailPage.tsx:85](../web/src/pages/CardDetailPage.tsx#L85)).
   - Đúng và `ACTIVE` → cấp token thẻ ([dòng 107](../server/cardauth.go#L107)). Trên web token này không dùng tới; app thì dùng.

Thẻ giả là thẻ được nạp cùng mã thẻ (ví dụ `SC000001`) nhưng có cặp RSA khác. Nó không có khoá bí mật của thẻ thật,
nên không ký ra được chữ ký khớp với khoá công khai trong CSDL.

---

## 5. Khoá, mở khoá, thu hồi khi thẻ đang cắm

Trang chi tiết thẻ: [CardDetailPage.tsx `doAction`](../web/src/pages/CardDetailPage.tsx#L64). Có hai việc, làm theo thứ tự:

```
 Web ── POST /card/admin {LOCK} ─▶ Agent
                                     │ 1. ADMIN_CHALLENGE ─────────────────▶ Thẻ: sinh challenge 16 byte
                                     │ 2. POST /api/cards/{id}/admin-response ─▶ Server: AES(adminKey, challenge)
                                     │ 3. ADMIN_AUTH(response) ────────────▶ Thẻ: tự tính, so sánh → quyền admin
                                     │ 4. ADMIN_LOCK / REVOKE ─────────────▶ Thẻ: đổi trạng thái
 Web ── POST /api/cards/{id}/lock {onCard: true} ─▶ Server: cập nhật CSDL
```

### Việc 1: làm trên thẻ

[`agent.admin()`](../web/src/lib/agent.tsx#L64) → agent [`adminAction()`](../agent/src/vault/agent/CardAgent.java#L321):

1. Kiểm thẻ đang cắm đúng là thẻ đang xem ([dòng 330](../agent/src/vault/agent/CardAgent.java#L330)).
2. `ADMIN_CHALLENGE (0x70)` → applet [`adminChallenge()`](../../PasswordVault/src/vault/VaultApplet.java#L1632): sinh 16 byte ngẫu nhiên, bật cờ `SES_CHAL`.
3. Agent nhờ server tính phản hồi ([dòng 336](../agent/src/vault/agent/CardAgent.java#L336)) →
   [`handleAdminResponse()`](../server/cards.go#L327) → [`adminResponse(deriveAdminKey(...), challenge)`](../server/cardcrypto.go#L91) = `AES-128(adminKey, challenge)`.
4. `ADMIN_AUTH (0x71)`, P1 = 0 (toàn quyền) → applet [`adminAuth()`](../../PasswordVault/src/vault/VaultApplet.java#L1658): tự tính `AES(adminKey, challenge)`
   và so ([dòng 1686-1688](../../PasswordVault/src/vault/VaultApplet.java#L1686-L1688)). Khớp thì bật cờ `SES_ADMIN` và ghi phạm vi
   vào `session[1]` ([dòng 1696](../../PasswordVault/src/vault/VaultApplet.java#L1696)). Phạm vi khác 0 dành cho app, xem
   [luồng 6](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ).
5. Thao tác ([dòng 341-345](../agent/src/vault/agent/CardAgent.java#L341-L345)). Mỗi lệnh gọi
   [`requireAdmin(phạm vi)`](../../PasswordVault/src/vault/VaultApplet.java#L1844) trước, thiếu quyền thì `6982`:
   - `ADMIN_LOCK (0x72)` P1 = 1 / 0 → applet [`adminLock()`](../../PasswordVault/src/vault/VaultApplet.java#L1706): `ACTIVE ↔ ADMIN_LOCKED`.
   - `REVOKE (0x73)` → applet [`revoke()`](../../PasswordVault/src/vault/VaultApplet.java#L1737) →
     [`wipeKeysAndSetState()`](../../PasswordVault/src/vault/VaultApplet.java#L1939): xoá `mkByPin`, `mkByPuk` và `mkByRecovery`.
     Không còn cách nào lấy lại MK, nên toàn bộ dữ liệu trên thẻ coi như bị xoá.

**Vì sao bốn lệnh phải nằm trong một kết nối:** challenge admin chỉ sống đúng một lệnh. Lệnh nào khác `ADMIN_AUTH`
chen vào sau `ADMIN_CHALLENGE` đều xoá cờ `SES_CHAL` ([VaultApplet.java:606-608](../../PasswordVault/src/vault/VaultApplet.java#L606-L608)).
`cards.with()` giữ kết nối và khoá `synchronized` suốt chuỗi lệnh để không gì chen vào.

**adminKey không bao giờ đi qua đường truyền** sau lúc phát hành. Agent chỉ thấy challenge và phản hồi, mà phản hồi
chỉ dùng được cho đúng challenge đó.

### Việc 2: cập nhật CSDL

[`api.cardAction(id, kind, onCard = true)`](../web/src/lib/api.ts#L179) → [`handleCardAction()`](../server/cards.go#L356):
đổi `status` (`ACTIVE` / `LOCKED` / `REVOKED`), `card_state`, ghi nhật ký. Vì `onCard = true` nên `pending_action = NONE`.

---

## 6. Khoá, thu hồi khi thẻ không cắm (thao tác chờ)

Admin có thể khoá hoặc thu hồi thẻ đang nằm trong túi người dùng. Khi đó chỉ cập nhật được CSDL, còn thẻ được cập nhật
ở lần kết nối sau.

### Phía admin

[CardDetailPage.tsx:67-68](../web/src/pages/CardDetailPage.tsx#L67-L68): thẻ không cắm thì bỏ qua `agent.admin`, chỉ gọi
`api.cardAction(..., onCard = false)` → [`handleCardAction()`](../server/cards.go#L356):

- `status` đổi ngay, nên từ giờ server từ chối thẻ.
- `pending_action` = thao tác đó. [`pendingAfter()`](../server/cards.go#L495) xử lý trường hợp hai thao tác ngược nhau:
  đang chờ `LOCK` mà admin mở khoá lại thì hai cái triệt tiêu, thành `NONE`.

### Phía app, lần kết nối sau

Trong [luồng 7](#7-app-kết-nối-thẻ-và-xác-thực-rsa), sau khi thẻ qua RSA, server trả kèm `pendingAction`:

- Thẻ `LOCKED` / `REVOKED`: server trả 403 kèm **token hạn chế** (scope `pending`, chỉ dùng được cho hai endpoint đồng bộ)
  ([cardauth.go:97-104](../server/cardauth.go#L97-L104)).
- Thẻ `ACTIVE` nhưng đang chờ `UNLOCK`: server trả token thường kèm `pendingAction = UNLOCK`.

App gọi [`syncPendingAction()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L199),
lặp lại đúng chuỗi lệnh admin của luồng 5, chỉ khác người đưa thư là app thay cho agent:

1. `client.adminChallenge()` → applet `ADMIN_CHALLENGE`.
2. [`api.getPendingResponse()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L100) →
   [`handlePendingResponse()`](../server/cardauth.go#L138). Server chỉ trả lời khi thẻ thật sự có thao tác chờ
   ([dòng 157](../server/cardauth.go#L157)), và trả `{action, scope, response}` với
   `response = AES(K_scope, challenge)`, **không phải** `AES(adminKey, challenge)`:
   - `scope`: `LOCK` → 1, `UNLOCK` → 2, `REVOKE` → 3 ([`pendingScopes`](../server/cardcrypto.go#L76)).
   - `K_scope = SHA256("VAULT-ADM-SCOPE" | scope | adminKey)[0..15]` ([`adminScopeKey()`](../server/cardcrypto.go#L82)).
3. [`client.adminAuth(response, scope)`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L227) →
   `ADMIN_AUTH` với P1 = scope. Thẻ tính lại `K_scope` từ adminKey của nó ([dòng 1677](../../PasswordVault/src/vault/VaultApplet.java#L1677)),
   so khớp, rồi mở phiên admin **chỉ trong phạm vi đó**.
4. `adminLock(true/false)` hoặc `revoke()`. Lệnh khác phạm vi (đang chờ khoá mà gửi mở khoá, thu hồi, khôi phục) → `6982`.
5. [`api.markPendingDone()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L115) →
   [`handlePendingDone()`](../server/cardauth.go#L172): `pending_action = NONE`, lưu `card_state` mới.

Middleware [`a.card(anyCard, ...)`](../server/main.go#L96) cho hai endpoint này nhận cả token `card` lẫn `pending`.
Các endpoint khác của app chỉ nhận token `card` ([main.go:100-104](../server/main.go#L100-L104)).

**Vì sao phải có phạm vi:** server không kiểm được 16 byte app gửi lên có thật là challenge do thẻ sinh hay không.
Trước đây `/pending/response` trả `AES(adminKey, x)` với `x` tuỳ ý, nên người cầm thẻ (có token `pending`, hoặc token
thẻ thường khi đang chờ `UNLOCK`) xin được phản hồi toàn quyền cho challenge của chính thẻ mình, rồi tự mở khoá thẻ
đang bị admin khoá, hoặc chạy bất kỳ lệnh admin nào. Nay phản hồi tính bằng `K_scope`:

- Đưa phản hồi đó vào `ADMIN_AUTH` với P1 = 0 thì thẻ so với `AES(adminKey, challenge)`, không khớp → `6982`.
- Đưa với P1 khác phạm vi đang chờ thì thẻ tính ra `K_scope` khác, cũng không khớp → `6982`.
- `K_scope` suy ra từ adminKey qua SHA-256, nên bao nhiêu cặp `(x, AES(K_scope, x))` cũng không giúp tính adminKey
  hay khoá của phạm vi khác.

Bộ test applet (Stage4Test, mục "Phạm vi quyền admin") và [e2e-test.ps1](../scripts/e2e-test.ps1) kiểm cả ba đường trên.

**Giới hạn còn lại:** `/pending/done` tin `cardState` app báo lên. App gian có thể báo "đã khoá" mà không khoá thẻ, nhưng
không có lợi gì: `status` trên server vẫn là `LOCKED` / `REVOKED` nên server tiếp tục từ chối thẻ, và lần kết nối sau
app vẫn chỉ xin được phản hồi phạm vi khoá / thu hồi.

---

## 7. App: kết nối thẻ và xác thực RSA

### Điểm bắt đầu

- Chế độ Simulator: nút "Kết nối thẻ" → [ConnectViewModel `connect()`](../app/app/src/main/java/com/example/cardrecognition/ui/connect/ConnectViewModel.kt#L68).
- Chế độ NFC: áp thẻ → [MainActivity `enableReaderMode`](../app/app/src/main/java/com/example/cardrecognition/MainActivity.kt#L52) →
  [`onNfcTagDetected()`](../app/app/src/main/java/com/example/cardrecognition/ui/connect/ConnectViewModel.kt#L98) → `connect()`.

Cả hai đi vào [VaultRepository `connectAndVerify()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L82).

### Hai đường tới thẻ

App chỉ có một lớp soạn APDU là [VaultCardClient](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt).
Mọi lệnh đi qua [`send()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L23), rồi xuống một trong hai "transport":

| Chế độ | Transport | Đường đi của một APDU |
|---|---|---|
| Simulator | [SimulatorBridgeTransport](../app/app/src/main/java/com/example/cardrecognition/card/SimulatorBridgeTransport.kt#L15) | `POST /dev/session/apdu` → agent [`transmitDevApdu()`](../agent/src/vault/agent/CardAgent.java#L421) → [`CardAccess.transmitDevSession()`](../agent/src/vault/agent/CardAccess.java#L104) → simulator |
| NFC | [NfcIsoDepTransport](../app/app/src/main/java/com/example/cardrecognition/card/NfcIsoDepTransport.kt#L15) | `IsoDep.transceive()` thẳng xuống thẻ |

Ở chế độ Simulator, agent **giữ kết nối** suốt phiên ([`CardAccess.openDevSession()`](../agent/src/vault/agent/CardAccess.java#L74)),
vì phiên PIN của applet nằm trong RAM và sẽ mất nếu kết nối lại. Trong lúc đó web gọi agent sẽ nhận `READER_BUSY`
([CardAccess.java:148-151](../agent/src/vault/agent/CardAccess.java#L148-L151)).

### Các bước trong `connectAndVerify()`

1. Mở kết nối, SELECT, `GET_STATUS`: [`openAndSelect()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L13)
   ([VaultRepository:91](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L91)).
2. Thẻ trắng, đã thu hồi hoặc vô hiệu thì dừng luôn, không cần hỏi server ([dòng 94-122](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L94-L122)).
3. Xác thực RSA ([dòng 125-127](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L125-L127)):
   - [`api.requestChallenge()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L54) → [`handleCardChallenge()`](../server/cardauth.go#L17).
   - [`client.authenticateRsa()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L86) → `INTERNAL_AUTH` + `GET_SIGNATURE` x2.
   - [`api.verifyCard()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L63) → [`handleCardVerify()`](../server/cardauth.go#L46).
4. Xử lý kết quả:
   - `BAD_SIGNATURE` → màn hình "Cảnh báo thẻ giả" ([dòng 190](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L190)).
   - 403 `CARD_LOCKED` / `CARD_REVOKED` → đồng bộ thao tác chờ nếu có ([luồng 6](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ)), rồi báo bị chặn.
   - 200 → lưu **token thẻ** (30 phút) vào session, đồng bộ thao tác chờ nếu có, rồi:
     thẻ `ACTIVE` → màn hình nhập PIN; thẻ `PIN_BLOCKED` → màn hình nhập PUK; thẻ `PUK_BLOCKED` → báo mang thẻ tới quầy
     ([dòng 165-185](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L165-L185)).

Token thẻ dùng cho mọi API `/api/app/*` sau đó: ghi nhật ký, báo trạng thái, sao lưu.

---

## 8. App: PIN, PUK, đổi PIN

Phần này hầu như chỉ chạy trên thẻ. Server chỉ nhận nhật ký và trạng thái.

### Kiến trúc khoá trên thẻ (đọc trước)

Applet giải thích ở [VaultApplet.java:93-122](../../PasswordVault/src/vault/VaultApplet.java#L93-L122). Tóm tắt:

```
PIN ─SHA256(pinKekSalt|PIN)─▶ KEK_PIN ─AES─▶ mkByPin      ┐
PUK ─SHA256(pukKekSalt|PUK)─▶ KEK_PUK ─AES─▶ mkByPuk      ├─ cùng một MK ─AES─▶ toàn bộ dữ liệu két
recoveryKey (chỉ server có) ────────AES─▶ mkByRecovery ┘
```

- MK chỉ nằm dạng rõ trong RAM (`sessionMk`) sau khi nhập đúng PIN.
- `mkByRecovery` chỉ dùng khi chủ thẻ quên cả PIN lẫn PUK (xem [khôi phục](#quên-cả-pin-lẫn-puk-admin-khôi-phục-tại-quầy)).
  Không bọc MK bằng `adminKey`, vì `adminKey` nằm sẵn trong EEPROM: đọc trộm được EEPROM là gỡ được MK.
- Thẻ lưu `pinHash = SHA256(pinSalt | PIN)` để kiểm PIN, không lưu PIN.

### Nhập PIN

[PinViewModel (AuthViewModels.kt:58)](../app/app/src/main/java/com/example/cardrecognition/ui/auth/AuthViewModels.kt#L58) →
[`repository.verifyPin()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L219) →
[`client.verifyPin()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L73) → `VERIFY_PIN (0x20)` →
applet [`verifyPin()`](../../PasswordVault/src/vault/VaultApplet.java#L823):

1. [`checkPinOrThrow()`](../../PasswordVault/src/vault/VaultApplet.java#L1900): **trừ lượt trước rồi mới so** hash
   (rút thẻ giữa chừng cũng không gian lận được lượt). Sai trả `63Cx` (còn x lần); hết lượt thì
   [`blockPin()`](../../PasswordVault/src/vault/VaultApplet.java#L1928) → `PIN_BLOCKED`, trả `6983`.
2. Đúng: [`unwrapMk()`](../../PasswordVault/src/vault/VaultApplet.java#L2000) gỡ bọc `mkByPin` → `sessionMk`, bật cờ `SES_PIN`.

App sau đó ghi nhật ký `LOGIN` / `PIN_FAIL` / `PIN_BLOCKED` qua [`postLogQuietly()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L393).
Khi thẻ bị khoá PIN, app báo trạng thái mới cho server qua
[`syncStateQuietly()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L398) →
[`handleAppState()`](../server/cardauth.go#L222).

### Mở khoá bằng PUK

[PukViewModel (AuthViewModels.kt:146)](../app/app/src/main/java/com/example/cardrecognition/ui/auth/AuthViewModels.kt#L146) →
[`repository.unblockPuk()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L239) →
`UNBLOCK_PUK (0x22)` → applet [`unblockPuk()`](../../PasswordVault/src/vault/VaultApplet.java#L906):

1. Trừ lượt PUK, so hash PUK ([dòng 937-955](../../PasswordVault/src/vault/VaultApplet.java#L937-L955)).
   Sai 5 lần → [`wipeKeysAndSetState(PUK_BLOCKED)`](../../PasswordVault/src/vault/VaultApplet.java#L951): xoá
   `mkByPin`, `mkByPuk` nhưng **giữ** `mkByRecovery`. Thẻ chuyển sang `06 Khoá PUK`, chỉ admin khôi phục được.
   (Applet cũ chuyển sang `05 Vô hiệu` và mất dữ liệu; app vẫn hiểu trạng thái này.)
2. Đúng: gỡ MK từ `mkByPuk` ([dòng 960](../../PasswordVault/src/vault/VaultApplet.java#L960)), bọc lại bằng PIN mới
   ([dòng 961](../../PasswordVault/src/vault/VaultApplet.java#L961)), thẻ về `ACTIVE`. **Dữ liệu két không mất**, vì MK vẫn là MK cũ.

Sai PUK lần cuối (`6983`): [`repository.unblockPuk()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L239)
báo server trạng thái `PUK_BLOCKED` và ghi nhật ký `PUK_BLOCKED`. Lần kết nối sau, thẻ vẫn ký RSA được nên app nhận
token thẻ, báo lại trạng thái rồi hiện "Thẻ đang khoá PUK, mang thẻ tới quầy"
([VaultRepository.kt:168](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L168)).

### Quên cả PIN lẫn PUK: admin khôi phục tại quầy

Chủ thẻ mang thẻ và giấy tờ tới quầy. Thẻ phải đang `02 Khoá PIN` hoặc `06 Khoá PUK`; applet không cho khôi phục thẻ
đang hoạt động, để admin không lặng lẽ đổi PIN của một thẻ đang dùng bình thường.

```
 Web (CardDetailPage)     Agent (/card/recover)              Thẻ (applet)                      Server
  │ RecoverDialog: PIN mới, PUK mới, lý do, đã xác minh danh tính
  │ agent.recover ──────▶ GET_STATUS ──────────────────────▶ 02 hoặc 06?
  │                       POST /recovery-blob (lý do) ──────────────────────────────────────▶ blob = AES(K_tran, recoveryKey)
  │                                                                                          ghi nhật ký RECOVER_KEY
  │                       ADMIN_CHALLENGE ─────────────────▶ challenge
  │                       POST /admin-response ────────────────────────────────────────────▶ AES(adminKey, challenge)
  │                       ADMIN_AUTH ──────────────────────▶ quyền admin
  │                       ADMIN_RECOVER(blob, PIN, PUK) ───▶ gỡ recoveryKey → gỡ MK → so mkCheck
  │                                                          → bọc MK bằng PIN, PUK mới → 01
  │ api.recovered ───────────────────────────────────────────────────────────────────────▶ card_state = ACTIVE, nhật ký RECOVER
  │ hiện PUK mới một lần để giao cho chủ thẻ
```

1. Web: nút "Khôi phục PIN và PUK" chỉ hiện khi thẻ đang cắm, đọc trực tiếp từ thẻ thấy `PIN_BLOCKED`/`PUK_BLOCKED`, và
   trong CSDL thẻ `ACTIVE` ([CardDetailPage.tsx:213](../web/src/pages/CardDetailPage.tsx#L213)). Hộp thoại
   [`RecoverDialog`](../web/src/pages/CardDetailPage.tsx#L309) bắt nhập lý do và tích xác nhận đã kiểm giấy tờ.
   [`doRecover()`](../web/src/pages/CardDetailPage.tsx#L101) gọi [`agent.recover()`](../web/src/lib/agent.tsx#L67).
2. Agent [`recover()`](../agent/src/vault/agent/CardAgent.java#L359), một kết nối duy nhất: kiểm mã thẻ và trạng thái,
   xin blob từ server, xác thực admin như [luồng 5](#5-khoá-mở-khoá-thu-hồi-khi-thẻ-đang-cắm), rồi gửi `ADMIN_RECOVER (0x74)`.
3. Server [`handleRecoveryBlob()`](../server/cards.go#L461): chỉ cho token admin, thẻ phải `ACTIVE` trong CSDL, bắt buộc
   có lý do; mỗi lần cấp ghi nhật ký `RECOVER_KEY`. Blob tính bằng [`recoveryBlob()`](../server/cardcrypto.go#L58):
   `AES(K_tran, recoveryKey)` với `K_tran = SHA256("VAULT-RECOV-TRAN" | adminKey)[0..15]`. Agent chỉ thấy blob.
4. Applet [`adminRecover()`](../../PasswordVault/src/vault/VaultApplet.java#L1757): cần phiên admin (`6982`), thẻ
   `02`/`06` (`6985`). Tính `K_tran`, giải mã blob ra recoveryKey, gỡ `mkByRecovery` ra MK, rồi so
   `AES(MK, "VAULTRECOVERCHK!")` với `mkCheck` ([dòng 1802](../../PasswordVault/src/vault/VaultApplet.java#L1802)).
   Không khớp → `6300`, thẻ không đổi gì. Khớp → bọc MK bằng PIN mới và PUK mới, đặt lại lượt thử, về `01`, tất cả trong
   một transaction ([dòng 1812](../../PasswordVault/src/vault/VaultApplet.java#L1812)). `mkByRecovery` giữ nguyên nên lần
   sau vẫn khôi phục được.
5. Web gọi [`api.recovered()`](../web/src/lib/api.ts#L182) → [`handleRecovered()`](../server/cards.go#L476):
   `card_state = ACTIVE`, nhật ký `RECOVER`. PUK mới hiện một lần để giao cho chủ thẻ; hệ thống không lưu PUK.

**Vì sao cần `mkCheck`:** qua được `ADMIN_AUTH` chỉ chứng minh bên kia biết adminKey, không chứng minh recoveryKey đúng.
Sai recoveryKey thì giải mã ra MK rác; nếu không kiểm mà bọc MK rác bằng PIN mới thì dữ liệu mất vĩnh viễn.

**Hai lớp bảo vệ:** `ADMIN_RECOVER` đòi phiên admin **toàn quyền** (P1 = 0), mà phản hồi toàn quyền chỉ cấp qua endpoint
admin `/admin-response`. Phản hồi app xin được qua `/pending/response` mang phạm vi khoá / mở khoá / thu hồi
([luồng 6](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ)), không mở được lệnh này. Ngoài ra, kể cả khi có phiên admin,
vẫn phải có recoveryKey: blob chỉ cấp qua endpoint admin `/recovery-blob` (bắt buộc ghi lý do vào nhật ký), và `K_tran`
suy ra từ adminKey bằng SHA-256 với nhãn riêng, nên không tính được từ bất kỳ phản hồi AES nào của luồng xác thực admin.

**Giới hạn:** thẻ phát hành trước khi có tính năng này không có `mkByRecovery`, không khôi phục được; muốn có thì phải
phát hành lại (cài lại applet là mất dữ liệu, nên chủ thẻ cần sao lưu trước).

### Đổi PIN

[SecurityViewModel:84](../app/app/src/main/java/com/example/cardrecognition/ui/security/SecurityViewModel.kt#L84) →
[`repository.changePin()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L264) →
`CHANGE_PIN (0x21)` → applet [`changePin()`](../../PasswordVault/src/vault/VaultApplet.java#L856):
kiểm PIN cũ, gỡ MK, bọc lại MK bằng PIN mới. Chỉ ghi lại 16 byte `mkByPin`, không phải mã hoá lại cả két.

---

## 9. App: két mật khẩu

Mọi lệnh két cần phiên PIN: applet gọi [`requirePin()`](../../PasswordVault/src/vault/VaultApplet.java#L1829) đầu mỗi hàm.
Két có 32 ô; mỗi ô gồm phần thông tin (TLV: dịch vụ, URL, tên đăng nhập, ghi chú, nhóm) và phần mật khẩu, mã hoá riêng.

Mã hoá / giải mã đều qua hai hàm:
[`encryptToWork()`](../../PasswordVault/src/vault/VaultApplet.java#L2078) (IV ngẫu nhiên mới mỗi lần ghi, AES-128-CBC bằng `sessionMk`) và
[`decryptToScratch()`](../../PasswordVault/src/vault/VaultApplet.java#L2099).

| Thao tác | ViewModel | Repository | VaultCardClient | Applet |
|---|---|---|---|---|
| Xem danh sách | [VaultViewModel:66](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L66) | [`loadEntries()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L283) | [`listSlots()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L131) rồi [`getMeta()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L136) từng ô | [`listSlots()`](../../PasswordVault/src/vault/VaultApplet.java#L1156), [`getSlotBlob()`](../../PasswordVault/src/vault/VaultApplet.java#L1254) |
| Tìm kiếm, lọc nhóm | như trên | như trên | [`search()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L173) | [`search()`](../../PasswordVault/src/vault/VaultApplet.java#L1289): giải mã từng ô trên thẻ để so từ khoá |
| Xem mật khẩu | [VaultViewModel:113](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L113) | [`readPassword()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L294) (+ nhật ký `VIEW_PASSWORD`) | [`getPassword()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L141) | `GET_PASSWORD (0x55)` → [`getSlotBlob()`](../../PasswordVault/src/vault/VaultApplet.java#L1254) |
| Sao chép mật khẩu | [VaultViewModel:140](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L140) | `readPassword()` + [`logCopyPassword()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L300) | như trên | như trên |
| Thêm mới | [VaultViewModel:234](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L234) | [`saveEntry(null, ...)`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L304) | [`addEntry()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L148) = `ADD_ENTRY` rồi `SET_PASSWORD` | [`addEntry()`](../../PasswordVault/src/vault/VaultApplet.java#L1177), [`setPassword()`](../../PasswordVault/src/vault/VaultApplet.java#L1231) |
| Sửa | như trên | [`saveEntry(slot, ...)`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L311) | [`updateMeta()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L158), [`setPassword()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L163) | [`updateMeta()`](../../PasswordVault/src/vault/VaultApplet.java#L1213), [`setPassword()`](../../PasswordVault/src/vault/VaultApplet.java#L1231) |
| Xoá | [VaultViewModel:248](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L248) | [`deleteEntry()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L321) | [`deleteEntry()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L169) | [`deleteEntry()`](../../PasswordVault/src/vault/VaultApplet.java#L1272) |
| Sinh mật khẩu | [VaultViewModel:204](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L204) | [`generatePassword()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L326) | [`genPassword()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L184) | [`genPassword()`](../../PasswordVault/src/vault/VaultApplet.java#L1354): dùng bộ sinh số ngẫu nhiên của thẻ |

Các thao tác ghi két kết thúc bằng một transaction (ví dụ [VaultApplet.java:1197-1202](../../PasswordVault/src/vault/VaultApplet.java#L1197-L1202)),
nên rút thẻ giữa chừng không để lại ô hỏng.

Server không thấy nội dung két. Nó chỉ nhận nhật ký, và nhật ký chỉ có tên dịch vụ, không có mật khẩu.

---

## 10. App: hồ sơ và ảnh

Hồ sơ (họ tên, ngày sinh, email, SĐT) và ảnh đại diện nằm trên thẻ, mã hoá bằng MK.

| Thao tác | ViewModel | Repository | Applet |
|---|---|---|---|
| Đọc | [ProfileViewModel:65](../app/app/src/main/java/com/example/cardrecognition/ui/profile/ProfileViewModel.kt#L65) | [`loadProfileAndAvatar()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L330) | [`getProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L1067), [`getAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1125) (P1 = 0xFF hỏi số khối, rồi đọc từng khối) |
| Lưu hồ sơ | [ProfileViewModel:93](../app/app/src/main/java/com/example/cardrecognition/ui/profile/ProfileViewModel.kt#L93) | [`saveProfile()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L337) | [`setProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L1043) |
| Đổi ảnh | [ProfileViewModel:113](../app/app/src/main/java/com/example/cardrecognition/ui/profile/ProfileViewModel.kt#L113) | [`saveAvatarFromImageBytes()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L341): nén JPEG ≤ 3 072 byte ([`compressAvatarJpeg()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L403)) | [`setAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1087), gửi từng khối 192 byte ([`writeAvatar()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L116)) |

Lần đầu, hồ sơ và ảnh được ghi lúc phát hành thẻ ([luồng 3](#bước-1-ghi-thẻ-agent-làm-một-kết-nối-duy-nhất), bước e, f).

---

## 11. App: sao lưu và khôi phục

**Ý tưởng:** dữ liệu két đã được mã hoá bằng MK, nên sao lưu chỉ cần chép nguyên các blob đã mã hoá ra ngoài, cộng với
MK được bọc bằng khoá `BK` suy ra từ passphrase người dùng tự chọn. Server chỉ giữ file, không đọc được nội dung.

### Sao lưu

[SecurityViewModel:114](../app/app/src/main/java/com/example/cardrecognition/ui/security/SecurityViewModel.kt#L114) →
[`repository.createBackup()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L354) →
[`client.backup()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L192):

1. `BACKUP_BEGIN (0x60)` → applet [`backupBegin()`](../../PasswordVault/src/vault/VaultApplet.java#L1443). Trả 48 byte header:
   `backupSalt | AES(BK, MK) | AES(MK, "VAULTBACKUPCHECK")`, với `BK = SHA256(backupSalt | passphrase)[0..15]`.
2. `LIST_SLOTS`, rồi với mỗi ô: `BACKUP_READ (0x61)` P2 = 0 và 1 → applet [`backupRead()`](../../PasswordVault/src/vault/VaultApplet.java#L1490)
   trả nguyên blob đã mã hoá, không giải mã.
3. Gói thành file VBK1 ([BackupFile, CardModels.kt:81](../app/app/src/main/java/com/example/cardrecognition/card/CardModels.kt#L81)).
4. [`api.uploadBackup()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L177) →
   [`handleAppCreateBackup()`](../server/cardauth.go#L267): kiểm định dạng VBK1, lưu vào bảng `backups`.

### Khôi phục (thường lên một thẻ mới)

[SecurityViewModel:145](../app/app/src/main/java/com/example/cardrecognition/ui/security/SecurityViewModel.kt#L145) →
[`repository.restoreBackup()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L361):

1. [`api.downloadBackupBase64()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L187) →
   [`handleAppGetBackup()`](../server/cardauth.go#L290). Thẻ được tải bản sao lưu của chính nó và của thẻ cũ mà nó
   thay thế ([`backupOwners()`](../server/cardauth.go#L240), dựa vào cột `replaces_card_id` đặt lúc phát hành).
2. [`BackupFile.parse()`](../app/app/src/main/java/com/example/cardrecognition/card/CardModels.kt#L135).
3. [`client.restore()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L206):
   - `RESTORE_BEGIN (0x62)` → applet [`restoreBegin()`](../../PasswordVault/src/vault/VaultApplet.java#L1519): tính BK từ passphrase,
     gỡ MK cũ vào `restoreMk` (RAM), kiểm giá trị check. Sai passphrase trả `6300`.
   - `RESTORE_WRITE (0x63)` cho từng ô → applet [`restoreWrite()`](../../PasswordVault/src/vault/VaultApplet.java#L1565):
     giải mã bằng MK cũ, kiểm định dạng, **mã hoá lại bằng MK của thẻ này**.

MK cũ không bao giờ ra khỏi thẻ; thẻ mới tự chuyển dữ liệu sang MK của nó.

---

## 12. App: đăng xuất

[SecurityViewModel:165](../app/app/src/main/java/com/example/cardrecognition/ui/security/SecurityViewModel.kt#L165) →
[`repository.logoutAndDisconnect()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L369):

1. `LOGOUT (0x23)` → applet [`clearSession()`](../../PasswordVault/src/vault/VaultApplet.java#L2336): tắt mọi cờ phiên, xoá MK khỏi RAM.
2. Ghi nhật ký `LOGOUT`.
3. Đóng transport. Ở chế độ Simulator: `POST /dev/session/close` →
   [`CardAccess.closeDevSession()`](../agent/src/vault/agent/CardAccess.java#L117), nhả simulator cho web và Eclipse.

Không đăng xuất mà tắt app ngang thì agent vẫn giữ simulator. Lần `open` sau sẽ tự đóng phiên cũ
([CardAccess.java:75](../agent/src/vault/agent/CardAccess.java#L75)).

---

## 13. Nhật ký và thống kê

### Ghi

Mọi nơi ghi nhật ký đều gọi [`a.audit()`](../server/main.go#L142) → bảng `audit_logs`. Cột `actor` là `admin:<tên>` hoặc `card:<mã thẻ>`.

| Nguồn | Ví dụ action | Ghi ở đâu |
|---|---|---|
| Admin trên web | `ADMIN_LOGIN`, `ISSUE`, `LOCK`, `UNLOCK`, `REVOKE`, `RECOVER_KEY`, `RECOVER` | Trong từng handler phía server |
| Xác thực RSA | `RSA_AUTH` OK / FAIL | [`handleCardChallenge()`](../server/cardauth.go#L17), [`handleCardVerify()`](../server/cardauth.go#L72-L83) |
| App người dùng | `LOGIN`, `PIN_FAIL`, `VIEW_PASSWORD`, `ADD_ENTRY`, `BACKUP`... | App gọi [`api.postLog()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L126) → [`handleAppLog()`](../server/cardauth.go#L202). Chỉ nhận các action trong [`userActions`](../server/main.go#L135) |

Nhật ký không bao giờ chứa PIN hay mật khẩu ([main.go:141](../server/main.go#L141)).

### Đọc

- Trang tổng quan: [DashboardPage.tsx](../web/src/pages/DashboardPage.tsx#L14) → `GET /api/stats` → [`handleStats()`](../server/logs.go#L138).
- Trang nhật ký: [LogsPage.tsx](../web/src/pages/LogsPage.tsx#L25) → `GET /api/logs` → [`handleListLogs()`](../server/logs.go#L88) → [`queryLogs()`](../server/logs.go#L35).
- Danh sách thẻ: [CardsPage.tsx](../web/src/pages/CardsPage.tsx#L21) → [`handleListCards()`](../server/cards.go#L75).
- Chi tiết thẻ: [CardDetailPage.tsx](../web/src/pages/CardDetailPage.tsx#L36) → [`handleGetCard()`](../server/cards.go#L105).

---

## 14. Phụ lục

### 14.1. Các khoá: ai sinh, nằm ở đâu, có đi ra ngoài không

| Khoá | Sinh ở đâu | Nằm ở đâu | Có rời nơi sinh không |
|---|---|---|---|
| `AdminMasterKey` | Server, lần chạy đầu ([config.go:102](../server/config.go#L102)) | `server/data/secrets.json` | Không |
| `JWTSecret` | Server, lần chạy đầu ([config.go:101](../server/config.go#L101)) | `server/data/secrets.json` | Không |
| `RecoveryMasterKey` | Server, lần chạy đầu ([config.go:103](../server/config.go#L103)) | `server/data/secrets.json` | Không. Có khoá này cộng thẻ trong tay là khôi phục được thẻ: giữ kỹ như `AdminMasterKey` |
| adminKey (mỗi thẻ một khoá) | Server suy ra từ khoá chủ + mã thẻ ([cardcrypto.go:35](../server/cardcrypto.go#L35)) | Trên thẻ (EEPROM). Server không lưu, cần thì tính lại | **Một lần**, lúc phát hành: server → agent → thẻ |
| Khoá phạm vi `K_scope` (1 khoá / phạm vi / thẻ) | `SHA256("VAULT-ADM-SCOPE" \| scope \| adminKey)[0..15]`, server ([cardcrypto.go:82](../server/cardcrypto.go#L82)) và thẻ cùng tính | Không lưu, tính khi cần | Không. Chỉ phản hồi `AES(K_scope, challenge)` đi qua app |
| Khoá bí mật RSA | Thẻ, lúc ISSUE ([VaultApplet.java:725](../../PasswordVault/src/vault/VaultApplet.java#L725)) | Chỉ trên thẻ | Không bao giờ |
| Khoá công khai RSA | Thẻ, cùng lúc với khoá bí mật | Thẻ và cột `rsa_modulus`, `rsa_exponent` | Có: `GET_PUBKEY` → agent → server |
| recoveryKey (mỗi thẻ một khoá) | Server suy ra từ `RecoveryMasterKey` + mã thẻ ([cardcrypto.go:44](../server/cardcrypto.go#L44)) | Không ai lưu: thẻ dùng lúc ISSUE để bọc MK rồi xoá; server cần thì tính lại | Lúc phát hành: server → agent → thẻ (dạng rõ). Lúc khôi phục: chỉ đi dạng blob mã hoá bằng `K_tran`, agent không đọc được |
| Master Key (MK) | Thẻ, lúc ISSUE ([VaultApplet.java:734](../../PasswordVault/src/vault/VaultApplet.java#L734)) | EEPROM chỉ có bản bọc (`mkByPin`, `mkByPuk`, `mkByRecovery`); bản rõ chỉ trong RAM khi đã nhập PIN hoặc trong lúc `ADMIN_RECOVER` | Không. File sao lưu chỉ chứa MK đã bọc bằng BK |
| KEK_PIN, KEK_PUK | Tính lại mỗi lần từ PIN / PUK | Không lưu | Không |
| BK (khoá sao lưu) | Tính trên thẻ từ passphrase | Không lưu | Không |
| Challenge RSA (32 byte) | Server ([cardcrypto.go:158](../server/cardcrypto.go#L158)) | RAM server, 2 phút, dùng một lần | Có, nhưng công khai |
| Challenge admin (16 byte) | Thẻ ([VaultApplet.java:1632](../../PasswordVault/src/vault/VaultApplet.java#L1632)) | RAM thẻ, chỉ sống một lệnh | Có, nhưng công khai |

### 14.2. Ba loại trạng thái

| Ở đâu | Tên | Giá trị | Ai đổi |
|---|---|---|---|
| CSDL `cards.status` | Quyết định của server: thẻ có được dùng không | `PENDING`, `ACTIVE`, `LOCKED`, `REVOKED` | Phát hành ([luồng 3](#3-phát-hành-thẻ-5-bước)), admin ([luồng 5](#5-khoá-mở-khoá-thu-hồi-khi-thẻ-đang-cắm), [6](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ)) |
| CSDL `cards.card_state` | Trạng thái thẻ báo về lần gần nhất | `UNKNOWN`, `ACTIVE`, `PIN_BLOCKED`, `ADMIN_LOCKED`, `REVOKED`, `DISABLED`, `PUK_BLOCKED` | Admin thao tác trên thẻ (kể cả khôi phục), app báo qua `/api/app/state` và `/pending/done` |
| CSDL `cards.pending_action` | Thao tác admin chưa ghi được lên thẻ | `NONE`, `LOCK`, `UNLOCK`, `REVOKE` | [`handleCardAction()`](../server/cards.go#L356), [`handlePendingDone()`](../server/cardauth.go#L172) |
| Applet `cardState` | Trạng thái thật trên thẻ | `00` chưa phát hành, `01` hoạt động, `02` khoá PIN, `03` khoá admin, `04` thu hồi, `05` vô hiệu (applet cũ), `06` khoá PUK | Chỉ applet. Sơ đồ chuyển trạng thái ở [VaultApplet.java:134-143](../../PasswordVault/src/vault/VaultApplet.java#L134-L143) |

### 14.3. Bảng tra lệnh APDU

Định dạng dữ liệu chi tiết của từng lệnh: [VaultApplet.java:29-80](../../PasswordVault/src/vault/VaultApplet.java#L29-L80).

| INS | Lệnh | Hàm applet | Cần | Ai gọi |
|---|---|---|---|---|
| `10` | ISSUE | [`issue()`](../../PasswordVault/src/vault/VaultApplet.java#L671) | Thẻ trắng | Agent |
| `11` | GET_STATUS | [`getStatus()`](../../PasswordVault/src/vault/VaultApplet.java#L778) | | Agent, app |
| `12` | GET_PUBKEY | [`getPubKey()`](../../PasswordVault/src/vault/VaultApplet.java#L792) | | Agent |
| `20` | VERIFY_PIN | [`verifyPin()`](../../PasswordVault/src/vault/VaultApplet.java#L823) | | Agent (lúc phát hành), app |
| `21` | CHANGE_PIN | [`changePin()`](../../PasswordVault/src/vault/VaultApplet.java#L856) | PIN cũ | App |
| `22` | UNBLOCK_PUK | [`unblockPuk()`](../../PasswordVault/src/vault/VaultApplet.java#L906) | PUK | App |
| `23` | LOGOUT | [`clearSession()`](../../PasswordVault/src/vault/VaultApplet.java#L2336) | | Agent, app |
| `30` | INTERNAL_AUTH | [`internalAuth()`](../../PasswordVault/src/vault/VaultApplet.java#L983) | | Agent, app |
| `31` | GET_SIGNATURE | [`getSignature()`](../../PasswordVault/src/vault/VaultApplet.java#L1021) | Sau `30` | Agent, app |
| `40`–`43` | SET/GET_PROFILE, SET/GET_AVATAR | [`setProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L1043), [`getProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L1067), [`setAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1087), [`getAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1125) | PIN | Agent (lúc phát hành), app |
| `50`–`58` | Két mật khẩu | Xem [luồng 9](#9-app-két-mật-khẩu) | PIN (trừ `58`) | App |
| `60`–`63` | Sao lưu, khôi phục | Xem [luồng 11](#11-app-sao-lưu-và-khôi-phục) | PIN | App |
| `70` | ADMIN_CHALLENGE | [`adminChallenge()`](../../PasswordVault/src/vault/VaultApplet.java#L1632) | | Agent, app (đồng bộ) |
| `71` | ADMIN_AUTH | [`adminAuth()`](../../PasswordVault/src/vault/VaultApplet.java#L1658) | Ngay sau `70`. P1 = phạm vi: 0 toàn quyền (agent), 1 / 2 / 3 chỉ khoá / mở khoá / thu hồi (app) | Agent, app (đồng bộ) |
| `72` | ADMIN_LOCK | [`adminLock()`](../../PasswordVault/src/vault/VaultApplet.java#L1706) | Admin phạm vi 0, hoặc 1 (khoá) / 2 (mở khoá) | Agent, app (đồng bộ) |
| `73` | REVOKE | [`revoke()`](../../PasswordVault/src/vault/VaultApplet.java#L1737) | Admin phạm vi 0 hoặc 3 | Agent, app (đồng bộ) |
| `74` | ADMIN_RECOVER | [`adminRecover()`](../../PasswordVault/src/vault/VaultApplet.java#L1757) | Admin phạm vi 0, thẻ `02`/`06`, blob khôi phục | Agent (tại quầy) |

### 14.4. Bảng tra endpoint

Server (tất cả khai báo ở [main.go:59-111](../server/main.go#L59-L111)):

| Endpoint | Hàm | Quyền | Ai gọi |
|---|---|---|---|
| `POST /api/admin/login` | [`handleAdminLogin`](../server/admin.go#L35) | Không | Web |
| `POST /api/admin/password` | [`handleAdminPassword`](../server/admin.go#L68) | Admin | Web |
| `GET /api/stats`, `GET /api/logs` | [`handleStats`](../server/logs.go#L138), [`handleListLogs`](../server/logs.go#L88) | Admin | Web |
| `GET /api/cards`, `GET /api/cards/{id}` | [`handleListCards`](../server/cards.go#L75), [`handleGetCard`](../server/cards.go#L105) | Admin | Web |
| `GET /api/cards/next-id` | [`handleNextCardID`](../server/cards.go#L139) | Admin | Web |
| `POST /api/cards/{id}/issue-key` | [`handleIssueKey`](../server/cards.go#L159) | Admin | Agent |
| `POST /api/cards` | [`handleRegisterCard`](../server/cards.go#L179) | Admin | Web |
| `POST /api/cards/{id}/activate` | [`handleActivate`](../server/cards.go#L250) | Admin | Web |
| `DELETE /api/cards/{id}` | [`handleDeletePendingCard`](../server/cards.go#L308) | Admin | Web |
| `POST /api/cards/{id}/admin-response` | [`handleAdminResponse`](../server/cards.go#L327) | Admin | Agent |
| `POST /api/cards/{id}/lock`, `/unlock`, `/revoke` | [`handleCardAction`](../server/cards.go#L356) | Admin | Web |
| `POST /api/cards/{id}/recovery-blob` | [`handleRecoveryBlob`](../server/cards.go#L461) | Admin (kèm lý do, ghi nhật ký `RECOVER_KEY`) | Agent |
| `POST /api/cards/{id}/recovered` | [`handleRecovered`](../server/cards.go#L476) | Admin | Web |
| `POST /api/auth/challenge` | [`handleCardChallenge`](../server/cardauth.go#L17) | Không | Web, app |
| `POST /api/auth/verify` | [`handleCardVerify`](../server/cardauth.go#L46) | Không | Web, app |
| `POST /api/cards/{id}/pending/response` | [`handlePendingResponse`](../server/cardauth.go#L138): trả `{action, scope, response}`, phản hồi tính bằng khoá phạm vi | Token thẻ hoặc `pending` | App |
| `POST /api/cards/{id}/pending/done` | [`handlePendingDone`](../server/cardauth.go#L172) | Token thẻ hoặc `pending` | App |
| `POST /api/app/logs` | [`handleAppLog`](../server/cardauth.go#L202) | Token thẻ | App |
| `POST /api/app/state` | [`handleAppState`](../server/cardauth.go#L222) | Token thẻ | App |
| `GET/POST /api/app/backups`, `GET /api/app/backups/{bid}` | [`handleAppListBackups`](../server/cardauth.go#L252), [`handleAppCreateBackup`](../server/cardauth.go#L267), [`handleAppGetBackup`](../server/cardauth.go#L290) | Token thẻ | App |

Card Agent (tất cả ở [CardAgent.java:172-184](../agent/src/vault/agent/CardAgent.java#L172-L184)):

| Endpoint | Hàm | Ai gọi |
|---|---|---|
| `GET /health`, `GET /card` | [`cardStatus()`](../agent/src/vault/agent/CardAgent.java#L206) | Web (mỗi 4 giây) |
| `POST /card/issue` | [`issue()`](../agent/src/vault/agent/CardAgent.java#L231) | Web, trang Phát hành |
| `POST /card/sign` | [`sign()`](../agent/src/vault/agent/CardAgent.java#L299) | Web |
| `POST /card/admin` | [`adminAction()`](../agent/src/vault/agent/CardAgent.java#L321) | Web, trang chi tiết thẻ |
| `POST /card/recover` | [`recover()`](../agent/src/vault/agent/CardAgent.java#L359) | Web, trang chi tiết thẻ (khôi phục) |
| `POST /dev/blank-card` | [`blankCard()`](../agent/src/vault/agent/CardAgent.java#L395) | Web (chỉ `-Dev`) |
| `POST /dev/session/open`, `/apdu`, `/close` | [`openDevSession()`](../agent/src/vault/agent/CardAgent.java#L412), [`transmitDevApdu()`](../agent/src/vault/agent/CardAgent.java#L421), [`closeDevSession()`](../agent/src/vault/agent/CardAgent.java#L431) | App Android (chỉ `-Dev`) |
