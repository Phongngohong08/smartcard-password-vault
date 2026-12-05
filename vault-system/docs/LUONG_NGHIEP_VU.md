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
8. [App: PIN, PUK, đổi PIN](#8-app-pin-puk-đổi-pin)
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
| Agent | [CardAgent.java `handle()`](../agent/src/vault/agent/CardAgent.java#L127) | `switch (route)` ở [dòng 170](../agent/src/vault/agent/CardAgent.java#L170) |
| Applet | [VaultApplet.java `process()`](../../PasswordVault/src/vault/VaultApplet.java#L535) | `switch (ins)` ở [dòng 565](../../PasswordVault/src/vault/VaultApplet.java#L565) |
| Web | [api.ts `api`](../web/src/lib/api.ts#L165) (gọi server), [agent.tsx `agent`](../web/src/lib/agent.tsx#L57) (gọi agent) | Các trang ở `web/src/pages/` |
| App | [VaultRepository.kt](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt) | Mọi màn hình (ViewModel) đều gọi qua đây. Dưới nó là `VaultCardClient` (APDU) và `VaultApiClient` (HTTP) |

Quy tắc chung của cả hệ thống:

- **Bí mật của người dùng chỉ nằm trên thẻ.** Server không biết PIN, PUK, Master Key hay mật khẩu trong két.
- **Bí mật quản trị chỉ nằm trên server.** Agent và app không giữ adminKey; lần nào cần đều phải nhờ server tính.
- **Server quyết định thẻ có được dùng hay không** (cột `cards.status`). Thẻ tự giữ trạng thái của nó (`cardState`
  trong applet). Hai bên được đồng bộ qua [luồng 5](#5-khoá-mở-khoá-thu-hồi-khi-thẻ-đang-cắm) và [luồng 6](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ).

---

## 1. Khởi động: server, agent, web

### Server

Bắt đầu ở [main.go `main()`](../server/main.go#L24):

1. [`loadConfig()`](../server/config.go#L30): đọc biến môi trường và `.env`. Hạn token admin 8 giờ, token thẻ 30 phút,
   challenge RSA 2 phút ([config.go:39-41](../server/config.go#L39-L41)).
2. [`loadOrCreateSecrets()`](../server/config.go#L91): đọc `data/secrets.json`. Lần đầu chạy thì sinh ngẫu nhiên
   hai khoá ([dòng 96-97](../server/config.go#L96-L97)):
   - `JWTSecret`: ký token đăng nhập.
   - `AdminMasterKey`: khoá chủ, từ đó suy ra adminKey riêng của từng thẻ. Mất file này thì không quản trị được các thẻ cũ.
3. [`migrate()`](../server/db.go#L42): chạy [schema.sql](../server/schema.sql) để tạo bảng nếu chưa có.
4. [`bootstrapAdmin()`](../server/admin.go#L15): bảng `admins` trống thì tạo `admin` / `admin123`.
5. [`routes()`](../server/main.go#L59): gắn URL với hàm xử lý rồi nghe ở `127.0.0.1:8080`.

### Card Agent

Bắt đầu ở [CardAgent.java `main()`](../agent/src/vault/agent/CardAgent.java#L95). Agent nghe `127.0.0.1:8765`.
Mỗi request đi qua [`handle()`](../agent/src/vault/agent/CardAgent.java#L127):

1. Kiểm `Origin` ([dòng 134](../agent/src/vault/agent/CardAgent.java#L134)): chỉ web quản trị được gọi, trang web lạ bị chặn.
2. `/card/issue` và `/card/admin` bắt buộc có token admin ([dòng 162](../agent/src/vault/agent/CardAgent.java#L162)).
   Agent không tự kiểm token; nó chuyển token cho server và server kiểm.
3. Chia theo route ([dòng 170](../agent/src/vault/agent/CardAgent.java#L170)).

Mọi thao tác thẻ của web đi qua [CardAccess `with()`](../agent/src/vault/agent/CardAccess.java#L147):
kết nối → SELECT applet → chạy thao tác → **luôn** ngắt kết nối. Hàm này `synchronized`, nên các lệnh của một
request không bị request khác chen vào giữa.

### Web

[AgentProvider](../web/src/lib/agent.tsx#L81) hỏi agent mỗi 4 giây (`/health` và `/card`,
[dòng 102-107](../web/src/lib/agent.tsx#L102-L107)) để hiện "Agent sẵn sàng / có thẻ". Khi đang chạy thao tác dài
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
[IssuePage.tsx `run()`](../web/src/pages/IssuePage.tsx#L128). Lỗi ở bước nào thì bấm "Thử lại" sẽ chạy tiếp từ bước đó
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

[IssuePage.tsx:136-144](../web/src/pages/IssuePage.tsx#L136-L144) gọi `agent.card()` →
agent [`cardStatus()`](../agent/src/vault/agent/CardAgent.java#L203) → APDU `GET_STATUS (0x11)` →
applet [`getStatus()`](../../PasswordVault/src/vault/VaultApplet.java#L726). Thẻ phải ở trạng thái `UNISSUED`.

Không có thẻ trắng trên simulator thì bấm "Nạp thẻ trắng" (chỉ có khi chạy `-Dev`): `POST /dev/blank-card` →
[`blankCard()`](../agent/src/vault/agent/CardAgent.java#L349) → [`CardAccess.redeploy()`](../agent/src/vault/agent/CardAccess.java#L281)
cài lại applet.

### Bước 1: ghi thẻ (agent làm, một kết nối duy nhất)

Web: [IssuePage.tsx:147](../web/src/pages/IssuePage.tsx#L147) → [`agent.issue()`](../web/src/lib/agent.tsx#L60) →
agent [`issue()`](../agent/src/vault/agent/CardAgent.java#L228). Trong `cards.with(...)`:

| # | Agent | Đi xuống | Ở đó làm gì |
|---|---|---|---|
| a | [kiểm thẻ trắng :245](../agent/src/vault/agent/CardAgent.java#L245) | `GET_STATUS` | Kiểm lần nữa ngay trong kết nối này |
| b | [xin adminKey :253](../agent/src/vault/agent/CardAgent.java#L253) | `POST /api/cards/{id}/issue-key` | Server [`handleIssueKey()`](../server/cards.go#L158) → [`deriveAdminKey()`](../server/cardcrypto.go#L35) = `HMAC-SHA256(AdminMasterKey, "VAULT-ADMIN-KEY" \| cardId)[0..15]`. Chỉ cấp cho mã thẻ chưa phát hành hoặc đang `PENDING` |
| c | [ISSUE :260](../agent/src/vault/agent/CardAgent.java#L260) → [VaultCard.issue()](../../PasswordVault/tester/src/vault/tester/VaultCard.java#L106) | APDU `0x10`: `cardId \| lenPIN \| PIN \| lenPUK \| PUK \| adminKey` | Applet [`issue()`](../../PasswordVault/src/vault/VaultApplet.java#L621), xem bên dưới |
| d | [VERIFY_PIN :262](../agent/src/vault/agent/CardAgent.java#L262) | `0x20` | Mở phiên PIN, vì SET_PROFILE cần PIN |
| e | [SET_PROFILE :265](../agent/src/vault/agent/CardAgent.java#L265) | `0x40` | Applet [`setProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L991) mã hoá hồ sơ bằng MK |
| f | [SET_AVATAR :270](../agent/src/vault/agent/CardAgent.java#L270) → [VaultCard.writeAvatar()](../../PasswordVault/tester/src/vault/tester/VaultCard.java#L206) | `0x42` nhiều lần, mỗi lần 192 byte | Applet [`setAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1035) |
| g | [GET_PUBKEY :275](../agent/src/vault/agent/CardAgent.java#L275) → [VaultCard.getPublicKey()](../../PasswordVault/tester/src/vault/tester/VaultCard.java#L135) | `0x12` ba lần: P1 = 0, 1 (hai nửa modulus), 2 (số mũ) | Applet [`getPubKey()`](../../PasswordVault/src/vault/VaultApplet.java#L740) |
| h | [LOGOUT :279](../agent/src/vault/agent/CardAgent.java#L279) | `0x23` | Đóng phiên PIN trước khi giao thẻ |

Trả về web: modulus (chuẩn hoá đúng 256 byte bằng [`toFixed()`](../agent/src/vault/agent/CardAgent.java#L433)) và số mũ.

**Bên trong applet `issue()`** ([VaultApplet.java:621](../../PasswordVault/src/vault/VaultApplet.java#L621)):

1. Chỉ chạy khi `cardState == UNISSUED` ([dòng 622](../../PasswordVault/src/vault/VaultApplet.java#L622)).
2. Tách dữ liệu, kiểm định dạng mã thẻ, PIN, PUK ([dòng 632-663](../../PasswordVault/src/vault/VaultApplet.java#L632-L663)).
3. **Sinh cặp khoá RSA-2048 trên thẻ**: `rsaKeyPair.genKeyPair()` ([dòng 673](../../PasswordVault/src/vault/VaultApplet.java#L673)).
4. **Nạp adminKey nhận từ server**: `adminKey.setKey(...)` ([dòng 678](../../PasswordVault/src/vault/VaultApplet.java#L678)).
5. **Sinh Master Key (MK)** 16 byte ngẫu nhiên ([dòng 682](../../PasswordVault/src/vault/VaultApplet.java#L682)).
6. Bọc MK bằng khoá suy ra từ PIN và từ PUK: [`deriveCredential()`](../../PasswordVault/src/vault/VaultApplet.java#L1791)
   gọi hai lần ([dòng 684, 686](../../PasswordVault/src/vault/VaultApplet.java#L684-L686)). Kết quả: `mkByPin`, `mkByPuk`, hash của PIN và PUK.
7. Ghi tất cả vào EEPROM trong một transaction, trạng thái thành `ACTIVE`
   ([dòng 695-715](../../PasswordVault/src/vault/VaultApplet.java#L695-L715)).

### Bước 2: lưu khoá công khai lên server

[IssuePage.tsx:158](../web/src/pages/IssuePage.tsx#L158) → [`api.registerCard()`](../web/src/lib/api.ts#L175) →
`POST /api/cards` → [`handleRegisterCard()`](../server/cards.go#L175):

- [`parseRSAPublicKey()`](../server/cardcrypto.go#L57) kiểm khoá đúng 2048 bit.
- Ghi vào bảng `cards` với `status = 'PENDING'` ([cards.go:227](../server/cards.go#L227)).

Phải có bước này trước bước 3, vì `/api/auth/challenge` chỉ phát challenge cho mã thẻ đã có trong CSDL.

### Bước 3: thẻ ký challenge

[IssuePage.tsx:165-167](../web/src/pages/IssuePage.tsx#L165-L167):

1. `api.challenge(cardId)` → [`handleCardChallenge()`](../server/cardauth.go#L17) →
   [`challenges.issue()`](../server/cardcrypto.go#L110): sinh 32 byte ngẫu nhiên, nhớ trong RAM 2 phút, gắn với mã thẻ.
2. `agent.sign(challenge)` → agent [`sign()`](../agent/src/vault/agent/CardAgent.java#L292):
   - `INTERNAL_AUTH (0x30)` → applet [`internalAuth()`](../../PasswordVault/src/vault/VaultApplet.java#L931):
     ký `"VAULTAUTH" | cardId | challenge` bằng khoá bí mật RSA ([dòng 948-960](../../PasswordVault/src/vault/VaultApplet.java#L948-L960)).
   - `GET_SIGNATURE (0x31)` hai lần → [`getSignature()`](../../PasswordVault/src/vault/VaultApplet.java#L969):
     đọc hai nửa 128 byte của chữ ký.

### Bước 4: kích hoạt

[IssuePage.tsx:170](../web/src/pages/IssuePage.tsx#L170) → [`api.activate()`](../web/src/lib/api.ts#L176) →
[`handleActivate()`](../server/cards.go#L246):

1. [`challenges.take()`](../server/cardcrypto.go#L128): challenge phải đúng của thẻ này, chưa hết hạn, và bị xoá ngay (dùng một lần).
2. [`verifyCardSignature()`](../server/cardcrypto.go#L73): dựng lại `"VAULTAUTH" | cardId | challenge`, kiểm chữ ký
   bằng khoá công khai vừa lưu ở bước 2.
3. Khớp thì `status = 'ACTIVE'` ([cards.go:285](../server/cards.go#L285)) và ghi nhật ký `ISSUE`.

Bước này chứng minh khoá công khai đã lưu đúng là của chiếc thẻ đang cắm. Nếu ai đó tráo khoá công khai ở bước 2,
chữ ký sẽ không khớp.

Phát hành dở (thẻ kẹt ở `PENDING`) thì trên trang chi tiết thẻ có nút kích hoạt lại
([CardDetailPage.tsx `activate`](../web/src/pages/CardDetailPage.tsx#L85)) hoặc xoá
([`handleDeletePendingCard()`](../server/cards.go#L304)).

---

## 4. Kiểm tra thẻ thật / giả trên web

Trang chi tiết thẻ, nút "Kiểm tra RSA": [CardDetailPage.tsx `checkRsa`](../web/src/pages/CardDetailPage.tsx#L69).

1. `api.challenge(id)` → [`handleCardChallenge()`](../server/cardauth.go#L17).
2. `agent.sign(challenge)` → giống bước 3 ở trên.
3. `api.verify(...)` → [`handleCardVerify()`](../server/cardauth.go#L46):
   - Chữ ký sai → `401 BAD_SIGNATURE`, nhật ký "nghi thẻ giả" ([dòng 79-81](../server/cardauth.go#L79-L81)).
   - Chữ ký đúng nhưng thẻ `LOCKED` / `REVOKED` → `403` ([dòng 90-105](../server/cardauth.go#L90-L105)).
     Web hiểu là "thẻ thật nhưng đang bị khoá / thu hồi" ([CardDetailPage.tsx:79](../web/src/pages/CardDetailPage.tsx#L79)).
   - Đúng và `ACTIVE` → cấp token thẻ ([dòng 108](../server/cardauth.go#L108)). Trên web token này không dùng tới; app thì dùng.

Thẻ giả là thẻ được nạp cùng mã thẻ (ví dụ `SC000001`) nhưng có cặp RSA khác. Nó không có khoá bí mật của thẻ thật,
nên không ký ra được chữ ký khớp với khoá công khai trong CSDL.

---

## 5. Khoá, mở khoá, thu hồi khi thẻ đang cắm

Trang chi tiết thẻ: [CardDetailPage.tsx `doAction`](../web/src/pages/CardDetailPage.tsx#L58). Có hai việc, làm theo thứ tự:

```
 Web ── POST /card/admin {LOCK} ─▶ Agent
                                     │ 1. ADMIN_CHALLENGE ─────────────────▶ Thẻ: sinh challenge 16 byte
                                     │ 2. POST /api/cards/{id}/admin-response ─▶ Server: AES(adminKey, challenge)
                                     │ 3. ADMIN_AUTH(response) ────────────▶ Thẻ: tự tính, so sánh → quyền admin
                                     │ 4. ADMIN_LOCK / REVOKE ─────────────▶ Thẻ: đổi trạng thái
 Web ── POST /api/cards/{id}/lock {onCard: true} ─▶ Server: cập nhật CSDL
```

### Việc 1: làm trên thẻ

[`agent.admin()`](../web/src/lib/agent.tsx#L63) → agent [`adminAction()`](../agent/src/vault/agent/CardAgent.java#L314):

1. Kiểm thẻ đang cắm đúng là thẻ đang xem ([dòng 323](../agent/src/vault/agent/CardAgent.java#L323)).
2. `ADMIN_CHALLENGE (0x70)` → applet [`adminChallenge()`](../../PasswordVault/src/vault/VaultApplet.java#L1580): sinh 16 byte ngẫu nhiên, bật cờ `SES_CHAL`.
3. Agent nhờ server tính phản hồi ([dòng 329](../agent/src/vault/agent/CardAgent.java#L329)) →
   [`handleAdminResponse()`](../server/cards.go#L323) → [`adminResponse(deriveAdminKey(...), challenge)`](../server/cardcrypto.go#L43) = `AES-128(adminKey, challenge)`.
4. `ADMIN_AUTH (0x71)` → applet [`adminAuth()`](../../PasswordVault/src/vault/VaultApplet.java#L1595): tự tính `AES(adminKey, challenge)`
   và so ([dòng 1608-1610](../../PasswordVault/src/vault/VaultApplet.java#L1608-L1610)). Khớp thì bật cờ `SES_ADMIN`.
5. Thao tác ([dòng 334-338](../agent/src/vault/agent/CardAgent.java#L334-L338)):
   - `ADMIN_LOCK (0x72)` P1 = 1 / 0 → applet [`adminLock()`](../../PasswordVault/src/vault/VaultApplet.java#L1626): `ACTIVE ↔ ADMIN_LOCKED`.
   - `REVOKE (0x73)` → applet [`revoke()`](../../PasswordVault/src/vault/VaultApplet.java#L1654) →
     [`wipeKeysAndSetState()`](../../PasswordVault/src/vault/VaultApplet.java#L1761): xoá `mkByPin` và `mkByPuk`.
     Không còn cách nào lấy lại MK, nên toàn bộ dữ liệu trên thẻ coi như bị xoá.

**Vì sao bốn lệnh phải nằm trong một kết nối:** challenge admin chỉ sống đúng một lệnh. Lệnh nào khác `ADMIN_AUTH`
chen vào sau `ADMIN_CHALLENGE` đều xoá cờ `SES_CHAL` ([VaultApplet.java:557-559](../../PasswordVault/src/vault/VaultApplet.java#L557-L559)).
`cards.with()` giữ kết nối và khoá `synchronized` suốt chuỗi lệnh để không gì chen vào.

**adminKey không bao giờ đi qua đường truyền** sau lúc phát hành. Agent chỉ thấy challenge và phản hồi, mà phản hồi
chỉ dùng được cho đúng challenge đó.

### Việc 2: cập nhật CSDL

[`api.cardAction(id, kind, onCard = true)`](../web/src/lib/api.ts#L179) → [`handleCardAction()`](../server/cards.go#L352):
đổi `status` (`ACTIVE` / `LOCKED` / `REVOKED`), `card_state`, ghi nhật ký. Vì `onCard = true` nên `pending_action = NONE`.

---

## 6. Khoá, thu hồi khi thẻ không cắm (thao tác chờ)

Admin có thể khoá hoặc thu hồi thẻ đang nằm trong túi người dùng. Khi đó chỉ cập nhật được CSDL, còn thẻ được cập nhật
ở lần kết nối sau.

### Phía admin

[CardDetailPage.tsx:61-62](../web/src/pages/CardDetailPage.tsx#L61-L62): thẻ không cắm thì bỏ qua `agent.admin`, chỉ gọi
`api.cardAction(..., onCard = false)` → [`handleCardAction()`](../server/cards.go#L352):

- `status` đổi ngay, nên từ giờ server từ chối thẻ.
- `pending_action` = thao tác đó. [`pendingAfter()`](../server/cards.go#L425) xử lý trường hợp hai thao tác ngược nhau:
  đang chờ `LOCK` mà admin mở khoá lại thì hai cái triệt tiêu, thành `NONE`.

### Phía app, lần kết nối sau

Trong [luồng 7](#7-app-kết-nối-thẻ-và-xác-thực-rsa), sau khi thẻ qua RSA, server trả kèm `pendingAction`:

- Thẻ `LOCKED` / `REVOKED`: server trả 403 kèm **token hạn chế** (scope `pending`, chỉ dùng được cho hai endpoint đồng bộ)
  ([cardauth.go:97-104](../server/cardauth.go#L97-L104)).
- Thẻ `ACTIVE` nhưng đang chờ `UNLOCK`: server trả token thường kèm `pendingAction = UNLOCK`.

App gọi [`syncPendingAction()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L189),
lặp lại đúng chuỗi lệnh admin của luồng 5, chỉ khác người đưa thư là app thay cho agent:

1. `client.adminChallenge()` → applet `ADMIN_CHALLENGE`.
2. [`api.getPendingResponse()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L90) →
   [`handlePendingResponse()`](../server/cardauth.go#L133). Server chỉ tính phản hồi khi thẻ thật sự có thao tác chờ
   ([dòng 152](../server/cardauth.go#L152)), nên app không tự ý khoá hay thu hồi được thẻ.
3. `client.adminAuth(...)` → `ADMIN_AUTH`.
4. `adminLock(true/false)` hoặc `revoke()`.
5. [`api.markPendingDone()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L103) →
   [`handlePendingDone()`](../server/cardauth.go#L166): `pending_action = NONE`, lưu `card_state` mới.

Middleware [`a.card(anyCard, ...)`](../server/main.go#L94) cho hai endpoint này nhận cả token `card` lẫn `pending`.
Các endpoint khác của app chỉ nhận token `card` ([main.go:98-102](../server/main.go#L98-L102)).

---

## 7. App: kết nối thẻ và xác thực RSA

### Điểm bắt đầu

- Chế độ Simulator: nút "Kết nối thẻ" → [ConnectViewModel `connect()`](../app/app/src/main/java/com/example/cardrecognition/ui/connect/ConnectViewModel.kt#L68).
- Chế độ NFC: áp thẻ → [MainActivity `enableReaderMode`](../app/app/src/main/java/com/example/cardrecognition/MainActivity.kt#L33) →
  [`onNfcTagDetected()`](../app/app/src/main/java/com/example/cardrecognition/ui/connect/ConnectViewModel.kt#L98) → `connect()`.

Cả hai đi vào [VaultRepository `connectAndVerify()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L82).

### Hai đường tới thẻ

App chỉ có một lớp soạn APDU là [VaultCardClient](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt).
Mọi lệnh đi qua [`send()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L23), rồi xuống một trong hai "transport":

| Chế độ | Transport | Đường đi của một APDU |
|---|---|---|
| Simulator | [SimulatorBridgeTransport](../app/app/src/main/java/com/example/cardrecognition/card/SimulatorBridgeTransport.kt#L15) | `POST /dev/session/apdu` → agent [`transmitDevApdu()`](../agent/src/vault/agent/CardAgent.java#L375) → [`CardAccess.transmitDevSession()`](../agent/src/vault/agent/CardAccess.java#L104) → simulator |
| NFC | [NfcIsoDepTransport](../app/app/src/main/java/com/example/cardrecognition/card/NfcIsoDepTransport.kt#L15) | `IsoDep.transceive()` thẳng xuống thẻ |

Ở chế độ Simulator, agent **giữ kết nối** suốt phiên ([`CardAccess.openDevSession()`](../agent/src/vault/agent/CardAccess.java#L74)),
vì phiên PIN của applet nằm trong RAM và sẽ mất nếu kết nối lại. Trong lúc đó web gọi agent sẽ nhận `READER_BUSY`
([CardAccess.java:148-151](../agent/src/vault/agent/CardAccess.java#L148-L151)).

### Các bước trong `connectAndVerify()`

1. Mở kết nối, SELECT, `GET_STATUS`: [`openAndSelect()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L13)
   ([VaultRepository:91](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L91)).
2. Thẻ trắng, đã thu hồi hoặc vô hiệu thì dừng luôn, không cần hỏi server ([dòng 94-122](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L94-L122)).
3. Xác thực RSA ([dòng 125-127](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L125-L127)):
   - [`api.requestChallenge()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L44) → [`handleCardChallenge()`](../server/cardauth.go#L17).
   - [`client.authenticateRsa()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L86) → `INTERNAL_AUTH` + `GET_SIGNATURE` x2.
   - [`api.verifyCard()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L53) → [`handleCardVerify()`](../server/cardauth.go#L46).
4. Xử lý kết quả:
   - `BAD_SIGNATURE` → màn hình "Cảnh báo thẻ giả" ([dòng 180](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L180)).
   - 403 `CARD_LOCKED` / `CARD_REVOKED` → đồng bộ thao tác chờ nếu có ([luồng 6](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ)), rồi báo bị chặn.
   - 200 → lưu **token thẻ** (30 phút) vào session, đồng bộ thao tác chờ nếu có, rồi:
     thẻ `ACTIVE` → màn hình nhập PIN; thẻ `PIN_BLOCKED` → màn hình nhập PUK
     ([dòng 165-175](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L165-L175)).

Token thẻ dùng cho mọi API `/api/app/*` sau đó: ghi nhật ký, báo trạng thái, sao lưu.

---

## 8. App: PIN, PUK, đổi PIN

Phần này hầu như chỉ chạy trên thẻ. Server chỉ nhận nhật ký và trạng thái.

### Kiến trúc khoá trên thẻ (đọc trước)

Applet giải thích ở [VaultApplet.java:87-110](../../PasswordVault/src/vault/VaultApplet.java#L87-L110). Tóm tắt:

```
PIN ─SHA256(pinKekSalt|PIN)─▶ KEK_PIN ─AES─▶ mkByPin ┐
PUK ─SHA256(pukKekSalt|PUK)─▶ KEK_PUK ─AES─▶ mkByPuk ┴─ cùng một MK ─AES─▶ toàn bộ dữ liệu két
```

- MK chỉ nằm dạng rõ trong RAM (`sessionMk`) sau khi nhập đúng PIN.
- Thẻ lưu `pinHash = SHA256(pinSalt | PIN)` để kiểm PIN, không lưu PIN.

### Nhập PIN

[PinViewModel (AuthViewModels.kt:58)](../app/app/src/main/java/com/example/cardrecognition/ui/auth/AuthViewModels.kt#L58) →
[`repository.verifyPin()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L209) →
[`client.verifyPin()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L73) → `VERIFY_PIN (0x20)` →
applet [`verifyPin()`](../../PasswordVault/src/vault/VaultApplet.java#L771):

1. [`checkPinOrThrow()`](../../PasswordVault/src/vault/VaultApplet.java#L1726): **trừ lượt trước rồi mới so** hash
   (rút thẻ giữa chừng cũng không gian lận được lượt). Sai trả `63Cx` (còn x lần); hết lượt thì
   [`blockPin()`](../../PasswordVault/src/vault/VaultApplet.java#L1754) → `PIN_BLOCKED`, trả `6983`.
2. Đúng: [`unwrapMk()`](../../PasswordVault/src/vault/VaultApplet.java#L1817) gỡ bọc `mkByPin` → `sessionMk`, bật cờ `SES_PIN`.

App sau đó ghi nhật ký `LOGIN` / `PIN_FAIL` / `PIN_BLOCKED` qua [`postLogQuietly()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L377).
Khi thẻ bị khoá PIN, app báo trạng thái mới cho server qua
[`syncStateQuietly()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L382) →
[`handleAppState()`](../server/cardauth.go#L216).

### Mở khoá bằng PUK

[PukViewModel (AuthViewModels.kt:146)](../app/app/src/main/java/com/example/cardrecognition/ui/auth/AuthViewModels.kt#L146) →
[`repository.unblockPuk()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L229) →
`UNBLOCK_PUK (0x22)` → applet [`unblockPuk()`](../../PasswordVault/src/vault/VaultApplet.java#L854):

1. Trừ lượt PUK, so hash PUK ([dòng 885-903](../../PasswordVault/src/vault/VaultApplet.java#L885-L903)).
   Sai 5 lần → `wipeKeysAndSetState(DISABLED)`: thẻ vô hiệu vĩnh viễn, MK bị xoá.
2. Đúng: gỡ MK từ `mkByPuk` ([dòng 908](../../PasswordVault/src/vault/VaultApplet.java#L908)), bọc lại bằng PIN mới
   ([dòng 909](../../PasswordVault/src/vault/VaultApplet.java#L909)), thẻ về `ACTIVE`. **Dữ liệu két không mất**, vì MK vẫn là MK cũ.

### Đổi PIN

[SecurityViewModel:84](../app/app/src/main/java/com/example/cardrecognition/ui/security/SecurityViewModel.kt#L84) →
[`repository.changePin()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L248) →
`CHANGE_PIN (0x21)` → applet [`changePin()`](../../PasswordVault/src/vault/VaultApplet.java#L804):
kiểm PIN cũ, gỡ MK, bọc lại MK bằng PIN mới. Chỉ ghi lại 16 byte `mkByPin`, không phải mã hoá lại cả két.

---

## 9. App: két mật khẩu

Mọi lệnh két cần phiên PIN: applet gọi [`requirePin()`](../../PasswordVault/src/vault/VaultApplet.java#L1665) đầu mỗi hàm.
Két có 32 ô; mỗi ô gồm phần thông tin (TLV: dịch vụ, URL, tên đăng nhập, ghi chú, nhóm) và phần mật khẩu, mã hoá riêng.

Mã hoá / giải mã đều qua hai hàm:
[`encryptToWork()`](../../PasswordVault/src/vault/VaultApplet.java#L1870) (IV ngẫu nhiên mới mỗi lần ghi, AES-128-CBC bằng `sessionMk`) và
[`decryptToScratch()`](../../PasswordVault/src/vault/VaultApplet.java#L1891).

| Thao tác | ViewModel | Repository | VaultCardClient | Applet |
|---|---|---|---|---|
| Xem danh sách | [VaultViewModel:66](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L66) | [`loadEntries()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L267) | [`listSlots()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L131) rồi [`getMeta()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L136) từng ô | [`listSlots()`](../../PasswordVault/src/vault/VaultApplet.java#L1104), [`getSlotBlob()`](../../PasswordVault/src/vault/VaultApplet.java#L1202) |
| Tìm kiếm, lọc nhóm | như trên | như trên | [`search()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L173) | [`search()`](../../PasswordVault/src/vault/VaultApplet.java#L1237): giải mã từng ô trên thẻ để so từ khoá |
| Xem mật khẩu | [VaultViewModel:113](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L113) | [`readPassword()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L278) (+ nhật ký `VIEW_PASSWORD`) | [`getPassword()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L141) | `GET_PASSWORD (0x55)` → [`getSlotBlob()`](../../PasswordVault/src/vault/VaultApplet.java#L1202) |
| Sao chép mật khẩu | [VaultViewModel:140](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L140) | `readPassword()` + [`logCopyPassword()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L284) | như trên | như trên |
| Thêm mới | [VaultViewModel:234](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L234) | [`saveEntry(null, ...)`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L288) | [`addEntry()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L148) = `ADD_ENTRY` rồi `SET_PASSWORD` | [`addEntry()`](../../PasswordVault/src/vault/VaultApplet.java#L1125), [`setPassword()`](../../PasswordVault/src/vault/VaultApplet.java#L1179) |
| Sửa | như trên | [`saveEntry(slot, ...)`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L295) | [`updateMeta()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L158), [`setPassword()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L163) | [`updateMeta()`](../../PasswordVault/src/vault/VaultApplet.java#L1161), [`setPassword()`](../../PasswordVault/src/vault/VaultApplet.java#L1179) |
| Xoá | [VaultViewModel:248](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L248) | [`deleteEntry()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L305) | [`deleteEntry()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L169) | [`deleteEntry()`](../../PasswordVault/src/vault/VaultApplet.java#L1220) |
| Sinh mật khẩu | [VaultViewModel:204](../app/app/src/main/java/com/example/cardrecognition/ui/vault/VaultViewModel.kt#L204) | [`generatePassword()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L310) | [`genPassword()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L184) | [`genPassword()`](../../PasswordVault/src/vault/VaultApplet.java#L1302): dùng bộ sinh số ngẫu nhiên của thẻ |

Các thao tác ghi két kết thúc bằng một transaction (ví dụ [VaultApplet.java:1145-1150](../../PasswordVault/src/vault/VaultApplet.java#L1145-L1150)),
nên rút thẻ giữa chừng không để lại ô hỏng.

Server không thấy nội dung két. Nó chỉ nhận nhật ký, và nhật ký chỉ có tên dịch vụ, không có mật khẩu.

---

## 10. App: hồ sơ và ảnh

Hồ sơ (họ tên, ngày sinh, email, SĐT) và ảnh đại diện nằm trên thẻ, mã hoá bằng MK.

| Thao tác | ViewModel | Repository | Applet |
|---|---|---|---|
| Đọc | [ProfileViewModel:65](../app/app/src/main/java/com/example/cardrecognition/ui/profile/ProfileViewModel.kt#L65) | [`loadProfileAndAvatar()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L314) | [`getProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L1015), [`getAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1073) (P1 = 0xFF hỏi số khối, rồi đọc từng khối) |
| Lưu hồ sơ | [ProfileViewModel:93](../app/app/src/main/java/com/example/cardrecognition/ui/profile/ProfileViewModel.kt#L93) | [`saveProfile()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L321) | [`setProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L991) |
| Đổi ảnh | [ProfileViewModel:113](../app/app/src/main/java/com/example/cardrecognition/ui/profile/ProfileViewModel.kt#L113) | [`saveAvatarFromImageBytes()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L325): nén JPEG ≤ 3 072 byte ([`compressAvatarJpeg()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L387)) | [`setAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1035), gửi từng khối 192 byte ([`writeAvatar()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L116)) |

Lần đầu, hồ sơ và ảnh được ghi lúc phát hành thẻ ([luồng 3](#bước-1-ghi-thẻ-agent-làm-một-kết-nối-duy-nhất), bước e, f).

---

## 11. App: sao lưu và khôi phục

**Ý tưởng:** dữ liệu két đã được mã hoá bằng MK, nên sao lưu chỉ cần chép nguyên các blob đã mã hoá ra ngoài, cộng với
MK được bọc bằng khoá `BK` suy ra từ passphrase người dùng tự chọn. Server chỉ giữ file, không đọc được nội dung.

### Sao lưu

[SecurityViewModel:114](../app/app/src/main/java/com/example/cardrecognition/ui/security/SecurityViewModel.kt#L114) →
[`repository.createBackup()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L338) →
[`client.backup()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L192):

1. `BACKUP_BEGIN (0x60)` → applet [`backupBegin()`](../../PasswordVault/src/vault/VaultApplet.java#L1391). Trả 48 byte header:
   `backupSalt | AES(BK, MK) | AES(MK, "VAULTBACKUPCHECK")`, với `BK = SHA256(backupSalt | passphrase)[0..15]`.
2. `LIST_SLOTS`, rồi với mỗi ô: `BACKUP_READ (0x61)` P2 = 0 và 1 → applet [`backupRead()`](../../PasswordVault/src/vault/VaultApplet.java#L1438)
   trả nguyên blob đã mã hoá, không giải mã.
3. Gói thành file VBK1 ([BackupFile, CardModels.kt:80](../app/app/src/main/java/com/example/cardrecognition/card/CardModels.kt#L80)).
4. [`api.uploadBackup()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L165) →
   [`handleAppCreateBackup()`](../server/cardauth.go#L261): kiểm định dạng VBK1, lưu vào bảng `backups`.

### Khôi phục (thường lên một thẻ mới)

[SecurityViewModel:145](../app/app/src/main/java/com/example/cardrecognition/ui/security/SecurityViewModel.kt#L145) →
[`repository.restoreBackup()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L345):

1. [`api.downloadBackupBase64()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L175) →
   [`handleAppGetBackup()`](../server/cardauth.go#L284). Thẻ được tải bản sao lưu của chính nó và của thẻ cũ mà nó
   thay thế ([`backupOwners()`](../server/cardauth.go#L234), dựa vào cột `replaces_card_id` đặt lúc phát hành).
2. [`BackupFile.parse()`](../app/app/src/main/java/com/example/cardrecognition/card/CardModels.kt#L134).
3. [`client.restore()`](../app/app/src/main/java/com/example/cardrecognition/card/VaultCardClient.kt#L206):
   - `RESTORE_BEGIN (0x62)` → applet [`restoreBegin()`](../../PasswordVault/src/vault/VaultApplet.java#L1467): tính BK từ passphrase,
     gỡ MK cũ vào `restoreMk` (RAM), kiểm giá trị check. Sai passphrase trả `6300`.
   - `RESTORE_WRITE (0x63)` cho từng ô → applet [`restoreWrite()`](../../PasswordVault/src/vault/VaultApplet.java#L1513):
     giải mã bằng MK cũ, kiểm định dạng, **mã hoá lại bằng MK của thẻ này**.

MK cũ không bao giờ ra khỏi thẻ; thẻ mới tự chuyển dữ liệu sang MK của nó.

---

## 12. App: đăng xuất

[SecurityViewModel:165](../app/app/src/main/java/com/example/cardrecognition/ui/security/SecurityViewModel.kt#L165) →
[`repository.logoutAndDisconnect()`](../app/app/src/main/java/com/example/cardrecognition/data/repository/VaultRepository.kt#L353):

1. `LOGOUT (0x23)` → applet [`clearSession()`](../../PasswordVault/src/vault/VaultApplet.java#L2128): tắt mọi cờ phiên, xoá MK khỏi RAM.
2. Ghi nhật ký `LOGOUT`.
3. Đóng transport. Ở chế độ Simulator: `POST /dev/session/close` →
   [`CardAccess.closeDevSession()`](../agent/src/vault/agent/CardAccess.java#L117), nhả simulator cho web và Eclipse.

Không đăng xuất mà tắt app ngang thì agent vẫn giữ simulator. Lần `open` sau sẽ tự đóng phiên cũ
([CardAccess.java:75](../agent/src/vault/agent/CardAccess.java#L75)).

---

## 13. Nhật ký và thống kê

### Ghi

Mọi nơi ghi nhật ký đều gọi [`a.audit()`](../server/main.go#L140) → bảng `audit_logs`. Cột `actor` là `admin:<tên>` hoặc `card:<mã thẻ>`.

| Nguồn | Ví dụ action | Ghi ở đâu |
|---|---|---|
| Admin trên web | `ADMIN_LOGIN`, `ISSUE`, `LOCK`, `UNLOCK`, `REVOKE` | Trong từng handler phía server |
| Xác thực RSA | `RSA_AUTH` OK / FAIL | [`handleCardChallenge()`](../server/cardauth.go#L31), [`handleCardVerify()`](../server/cardauth.go#L72-L83) |
| App người dùng | `LOGIN`, `PIN_FAIL`, `VIEW_PASSWORD`, `ADD_ENTRY`, `BACKUP`... | App gọi [`api.postLog()`](../app/app/src/main/java/com/example/cardrecognition/data/remote/VaultApiClient.kt#L114) → [`handleAppLog()`](../server/cardauth.go#L196). Chỉ nhận các action trong [`userActions`](../server/main.go#L133) |

Nhật ký không bao giờ chứa PIN hay mật khẩu ([main.go:139](../server/main.go#L139)).

### Đọc

- Trang tổng quan: [DashboardPage.tsx](../web/src/pages/DashboardPage.tsx#L14) → `GET /api/stats` → [`handleStats()`](../server/logs.go#L138).
- Trang nhật ký: [LogsPage.tsx](../web/src/pages/LogsPage.tsx#L25) → `GET /api/logs` → [`handleListLogs()`](../server/logs.go#L88) → [`queryLogs()`](../server/logs.go#L35).
- Danh sách thẻ: [CardsPage.tsx](../web/src/pages/CardsPage.tsx#L21) → [`handleListCards()`](../server/cards.go#L75).
- Chi tiết thẻ: [CardDetailPage.tsx](../web/src/pages/CardDetailPage.tsx#L30) → [`handleGetCard()`](../server/cards.go#L105).

---

## 14. Phụ lục

### 14.1. Các khoá: ai sinh, nằm ở đâu, có đi ra ngoài không

| Khoá | Sinh ở đâu | Nằm ở đâu | Có rời nơi sinh không |
|---|---|---|---|
| `AdminMasterKey` | Server, lần chạy đầu ([config.go:97](../server/config.go#L97)) | `server/data/secrets.json` | Không |
| `JWTSecret` | Server, lần chạy đầu ([config.go:96](../server/config.go#L96)) | `server/data/secrets.json` | Không |
| adminKey (mỗi thẻ một khoá) | Server suy ra từ khoá chủ + mã thẻ ([cardcrypto.go:35](../server/cardcrypto.go#L35)) | Trên thẻ (EEPROM). Server không lưu, cần thì tính lại | **Một lần**, lúc phát hành: server → agent → thẻ |
| Khoá bí mật RSA | Thẻ, lúc ISSUE ([VaultApplet.java:673](../../PasswordVault/src/vault/VaultApplet.java#L673)) | Chỉ trên thẻ | Không bao giờ |
| Khoá công khai RSA | Thẻ, cùng lúc với khoá bí mật | Thẻ và cột `rsa_modulus`, `rsa_exponent` | Có: `GET_PUBKEY` → agent → server |
| Master Key (MK) | Thẻ, lúc ISSUE ([VaultApplet.java:682](../../PasswordVault/src/vault/VaultApplet.java#L682)) | EEPROM chỉ có bản bọc (`mkByPin`, `mkByPuk`); bản rõ chỉ trong RAM khi đã nhập PIN | Không. File sao lưu chỉ chứa MK đã bọc bằng BK |
| KEK_PIN, KEK_PUK | Tính lại mỗi lần từ PIN / PUK | Không lưu | Không |
| BK (khoá sao lưu) | Tính trên thẻ từ passphrase | Không lưu | Không |
| Challenge RSA (32 byte) | Server ([cardcrypto.go:110](../server/cardcrypto.go#L110)) | RAM server, 2 phút, dùng một lần | Có, nhưng công khai |
| Challenge admin (16 byte) | Thẻ ([VaultApplet.java:1580](../../PasswordVault/src/vault/VaultApplet.java#L1580)) | RAM thẻ, chỉ sống một lệnh | Có, nhưng công khai |

### 14.2. Ba loại trạng thái

| Ở đâu | Tên | Giá trị | Ai đổi |
|---|---|---|---|
| CSDL `cards.status` | Quyết định của server: thẻ có được dùng không | `PENDING`, `ACTIVE`, `LOCKED`, `REVOKED` | Phát hành ([luồng 3](#3-phát-hành-thẻ-5-bước)), admin ([luồng 5](#5-khoá-mở-khoá-thu-hồi-khi-thẻ-đang-cắm), [6](#6-khoá-thu-hồi-khi-thẻ-không-cắm-thao-tác-chờ)) |
| CSDL `cards.card_state` | Trạng thái thẻ báo về lần gần nhất | `UNKNOWN`, `ACTIVE`, `PIN_BLOCKED`, `ADMIN_LOCKED`, `REVOKED`, `DISABLED` | Admin thao tác trên thẻ, app báo qua `/api/app/state` và `/pending/done` |
| CSDL `cards.pending_action` | Thao tác admin chưa ghi được lên thẻ | `NONE`, `LOCK`, `UNLOCK`, `REVOKE` | [`handleCardAction()`](../server/cards.go#L352), [`handlePendingDone()`](../server/cardauth.go#L166) |
| Applet `cardState` | Trạng thái thật trên thẻ | `00` chưa phát hành, `01` hoạt động, `02` khoá PIN, `03` khoá admin, `04` thu hồi, `05` vô hiệu | Chỉ applet. Sơ đồ chuyển trạng thái ở [VaultApplet.java:122-129](../../PasswordVault/src/vault/VaultApplet.java#L122-L129) |

### 14.3. Bảng tra lệnh APDU

Định dạng dữ liệu chi tiết của từng lệnh: [VaultApplet.java:29-72](../../PasswordVault/src/vault/VaultApplet.java#L29-L72).

| INS | Lệnh | Hàm applet | Cần | Ai gọi |
|---|---|---|---|---|
| `10` | ISSUE | [`issue()`](../../PasswordVault/src/vault/VaultApplet.java#L621) | Thẻ trắng | Agent |
| `11` | GET_STATUS | [`getStatus()`](../../PasswordVault/src/vault/VaultApplet.java#L726) | | Agent, app |
| `12` | GET_PUBKEY | [`getPubKey()`](../../PasswordVault/src/vault/VaultApplet.java#L740) | | Agent |
| `20` | VERIFY_PIN | [`verifyPin()`](../../PasswordVault/src/vault/VaultApplet.java#L771) | | Agent (lúc phát hành), app |
| `21` | CHANGE_PIN | [`changePin()`](../../PasswordVault/src/vault/VaultApplet.java#L804) | PIN cũ | App |
| `22` | UNBLOCK_PUK | [`unblockPuk()`](../../PasswordVault/src/vault/VaultApplet.java#L854) | PUK | App |
| `23` | LOGOUT | [`clearSession()`](../../PasswordVault/src/vault/VaultApplet.java#L2128) | | Agent, app |
| `30` | INTERNAL_AUTH | [`internalAuth()`](../../PasswordVault/src/vault/VaultApplet.java#L931) | | Agent, app |
| `31` | GET_SIGNATURE | [`getSignature()`](../../PasswordVault/src/vault/VaultApplet.java#L969) | Sau `30` | Agent, app |
| `40`–`43` | SET/GET_PROFILE, SET/GET_AVATAR | [`setProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L991), [`getProfile()`](../../PasswordVault/src/vault/VaultApplet.java#L1015), [`setAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1035), [`getAvatar()`](../../PasswordVault/src/vault/VaultApplet.java#L1073) | PIN | Agent (lúc phát hành), app |
| `50`–`58` | Két mật khẩu | Xem [luồng 9](#9-app-két-mật-khẩu) | PIN (trừ `58`) | App |
| `60`–`63` | Sao lưu, khôi phục | Xem [luồng 11](#11-app-sao-lưu-và-khôi-phục) | PIN | App |
| `70` | ADMIN_CHALLENGE | [`adminChallenge()`](../../PasswordVault/src/vault/VaultApplet.java#L1580) | | Agent, app (đồng bộ) |
| `71` | ADMIN_AUTH | [`adminAuth()`](../../PasswordVault/src/vault/VaultApplet.java#L1595) | Ngay sau `70` | Agent, app (đồng bộ) |
| `72` | ADMIN_LOCK | [`adminLock()`](../../PasswordVault/src/vault/VaultApplet.java#L1626) | Admin | Agent, app (đồng bộ) |
| `73` | REVOKE | [`revoke()`](../../PasswordVault/src/vault/VaultApplet.java#L1654) | Admin | Agent, app (đồng bộ) |

### 14.4. Bảng tra endpoint

Server (tất cả khai báo ở [main.go:59-109](../server/main.go#L59-L109)):

| Endpoint | Hàm | Quyền | Ai gọi |
|---|---|---|---|
| `POST /api/admin/login` | [`handleAdminLogin`](../server/admin.go#L35) | Không | Web |
| `POST /api/admin/password` | [`handleAdminPassword`](../server/admin.go#L68) | Admin | Web |
| `GET /api/stats`, `GET /api/logs` | [`handleStats`](../server/logs.go#L138), [`handleListLogs`](../server/logs.go#L88) | Admin | Web |
| `GET /api/cards`, `GET /api/cards/{id}` | [`handleListCards`](../server/cards.go#L75), [`handleGetCard`](../server/cards.go#L105) | Admin | Web |
| `GET /api/cards/next-id` | [`handleNextCardID`](../server/cards.go#L139) | Admin | Web |
| `POST /api/cards/{id}/issue-key` | [`handleIssueKey`](../server/cards.go#L158) | Admin | Agent |
| `POST /api/cards` | [`handleRegisterCard`](../server/cards.go#L175) | Admin | Web |
| `POST /api/cards/{id}/activate` | [`handleActivate`](../server/cards.go#L246) | Admin | Web |
| `DELETE /api/cards/{id}` | [`handleDeletePendingCard`](../server/cards.go#L304) | Admin | Web |
| `POST /api/cards/{id}/admin-response` | [`handleAdminResponse`](../server/cards.go#L323) | Admin | Agent |
| `POST /api/cards/{id}/lock`, `/unlock`, `/revoke` | [`handleCardAction`](../server/cards.go#L352) | Admin | Web |
| `POST /api/auth/challenge` | [`handleCardChallenge`](../server/cardauth.go#L17) | Không | Web, app |
| `POST /api/auth/verify` | [`handleCardVerify`](../server/cardauth.go#L46) | Không | Web, app |
| `POST /api/cards/{id}/pending/response` | [`handlePendingResponse`](../server/cardauth.go#L133) | Token thẻ hoặc `pending` | App |
| `POST /api/cards/{id}/pending/done` | [`handlePendingDone`](../server/cardauth.go#L166) | Token thẻ hoặc `pending` | App |
| `POST /api/app/logs` | [`handleAppLog`](../server/cardauth.go#L196) | Token thẻ | App |
| `POST /api/app/state` | [`handleAppState`](../server/cardauth.go#L216) | Token thẻ | App |
| `GET/POST /api/app/backups`, `GET /api/app/backups/{bid}` | [`handleAppListBackups`](../server/cardauth.go#L246), [`handleAppCreateBackup`](../server/cardauth.go#L261), [`handleAppGetBackup`](../server/cardauth.go#L284) | Token thẻ | App |

Card Agent (tất cả ở [CardAgent.java:170-181](../agent/src/vault/agent/CardAgent.java#L170-L181)):

| Endpoint | Hàm | Ai gọi |
|---|---|---|
| `GET /health`, `GET /card` | [`cardStatus()`](../agent/src/vault/agent/CardAgent.java#L203) | Web (mỗi 4 giây) |
| `POST /card/issue` | [`issue()`](../agent/src/vault/agent/CardAgent.java#L228) | Web, trang Phát hành |
| `POST /card/sign` | [`sign()`](../agent/src/vault/agent/CardAgent.java#L292) | Web |
| `POST /card/admin` | [`adminAction()`](../agent/src/vault/agent/CardAgent.java#L314) | Web, trang chi tiết thẻ |
| `POST /dev/blank-card` | [`blankCard()`](../agent/src/vault/agent/CardAgent.java#L349) | Web (chỉ `-Dev`) |
| `POST /dev/session/open`, `/apdu`, `/close` | [`openDevSession()`](../agent/src/vault/agent/CardAgent.java#L366), [`transmitDevApdu()`](../agent/src/vault/agent/CardAgent.java#L375), [`closeDevSession()`](../agent/src/vault/agent/CardAgent.java#L385) | App Android (chỉ `-Dev`) |
