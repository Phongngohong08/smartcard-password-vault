# Kiểm thử end-to-end: Vault server + Card Agent (chế độ --dev) + thẻ trên simulator.
# Cần: MySQL, server (:8080), agent chạy với -Dev. Mỗi lần chạy sẽ nạp lại thẻ trắng.
#   .\scripts\e2e-test.ps1
#
# "End-to-end" = đi qua mọi tầng thật: script đóng vai web quản trị và app người dùng, gọi HTTP tới server và agent,
# agent gửi APDU xuống applet thật trên simulator, server ghi CSDL thật. Không giả lập (mock) tầng nào.
# Mỗi Check / Expect là một test; cuối script in tổng số đạt / lỗi, mã thoát = số test lỗi (0 = tất cả đạt).
# Chú ý: script nạp lại thẻ trắng trên simulator mà agent đang dùng, nên thẻ đang có trên đó sẽ mất.

# Tài khoản admin mặc định; đổi mật khẩu admin rồi thì truyền -AdminPassword '<mật khẩu mới>'.
param(
    [string]$Server = 'http://127.0.0.1:8080',
    [string]$Agent = 'http://127.0.0.1:8765',
    [string]$AdminUser = 'admin',
    [string]$AdminPassword = 'admin123'
)
$ErrorActionPreference = 'Stop'
# Dùng System.Net.Http.HttpClient của .NET thay vì Invoke-RestMethod: trên PowerShell 5.1, Invoke-RestMethod
# ném lỗi khi gặp mã 4xx / 5xx, trong khi nhiều test ở đây CỐ Ý chờ 401, 403, 409... để kiểm tra.
# Thời hạn 60 giây vì ISSUE (sinh khoá RSA trên thẻ) có thể lâu.
Add-Type -AssemblyName System.Net.Http
$http = New-Object System.Net.Http.HttpClient
$http.Timeout = [TimeSpan]::FromSeconds(60)
# $script:... : biến ở phạm vi script, để các hàm bên dưới cộng dồn được (biến thường trong hàm chỉ là bản sao cục bộ).
$script:pass = 0; $script:fail = 0

# ===================== Hàm tiện ích =====================

# Gửi một request HTTP, trả về đối tượng { Status, Json, Text }.
#   $token : thêm header Authorization: Bearer <token> (token admin hoặc token thẻ)
#   $origin: thêm header Origin, để giả làm một trang web (kiểm tra agent chặn origin lạ)
#   $body  : hashtable PowerShell, đổi thành JSON (ConvertTo-Json -Depth 6 để không cắt object lồng nhau)
# .Result: chờ tác vụ bất đồng bộ (SendAsync) xong. Response không phải JSON thì Json = $null, vẫn giữ Text để in lỗi.
function Call($method, $url, $body = $null, $token = $null, $origin = $null) {
    $req = New-Object System.Net.Http.HttpRequestMessage([System.Net.Http.HttpMethod]::new($method), $url)
    if ($token) { $req.Headers.Authorization = New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $token) }
    if ($origin) { $req.Headers.Add('Origin', $origin) }
    if ($null -ne $body) {
        $req.Content = New-Object System.Net.Http.StringContent(($body | ConvertTo-Json -Depth 6 -Compress), [Text.Encoding]::UTF8, 'application/json')
    }
    $resp = $http.SendAsync($req).Result
    $text = $resp.Content.ReadAsStringAsync().Result
    $json = $null
    if ($text) { try { $json = $text | ConvertFrom-Json } catch { } }
    [pscustomobject]@{ Status = [int]$resp.StatusCode; Json = $json; Text = $text }
}

# Check: một test với điều kiện $ok tuỳ ý. Expect: test "mã HTTP phải đúng bằng $status".
# Section: in tiêu đề nhóm test.
function Check($name, $ok, $detail = '') {
    if ($ok) { $script:pass++; Write-Host "  [ĐẠT] $name" }
    else { $script:fail++; Write-Host "  [LỖI] $name  <-- $detail" -ForegroundColor Red }
}
function Expect($name, $r, $status) { Check $name ($r.Status -eq $status) "HTTP $($r.Status) $($r.Text)" }
function Section($s) { Write-Host "`n--- $s" -ForegroundColor Cyan }

# Gửi 1 APDU (hex) qua phiên dev của agent (/dev/session/apdu, giống App Android trên emulator).
# Trả về chuỗi hex: dữ liệu + 2 byte SW cuối. Phải mở phiên (/dev/session/open) trước, đóng sau khi xong.
function Apdu($hex) { (Call POST "$Agent/dev/session/apdu" @{ apdu = $hex }).Json.response }
# SW (4 ký tự hex cuối, viết hoa) của một APDU.
function Sw($hex) { (Apdu $hex).ToUpper() | ForEach-Object { $_.Substring($_.Length - 4) } }

# Đóng vai app đồng bộ thao tác chờ trên thẻ (VaultRepository.syncPendingAction):
# ADMIN_CHALLENGE (80 70) -> server /pending/response -> ADMIN_AUTH (80 71, P1 = phạm vi server trả về).
# $p1: P1 gửi kèm ADMIN_AUTH; mặc định đúng phạm vi server trả, truyền số khác để thử lạm dụng.
# Trả { Pending = response của server; Sw = SW của ADMIN_AUTH }.
function PendingAuth($cardId, $token, $p1 = $null) {
    $ch = Apdu '8070000010'
    $pr = Call POST "$Server/api/cards/$cardId/pending/response" @{ challenge = $ch.Substring(0, 32) } $token
    if ($null -eq $p1) { $p1 = [int]$pr.Json.scope }
    $sw = Sw ('8071{0:X2}0010{1}' -f $p1, $pr.Json.response)
    [pscustomobject]@{ Pending = $pr; Sw = $sw }
}

# Xác thực thẻ bằng RSA: xin challenge từ server, nhờ agent cho thẻ ký. Trả cả challenge lẫn chữ ký
# để test gửi tiếp lên /api/auth/verify hoặc /activate (và cố ý sửa chữ ký để giả thẻ giả).
function Sign($cardId, $tokenForLog) {
    $ch = Call POST "$Server/api/auth/challenge" @{ cardId = $cardId }
    $sg = Call POST "$Agent/card/sign" @{ challenge = $ch.Json.challenge }
    [pscustomobject]@{ Challenge = $ch.Json.challenge; Signature = $sg.Json.signature; ChallengeResp = $ch; SignResp = $sg }
}

# Phát hành một thẻ trắng từ đầu đến cuối, giống trang "Phát hành thẻ" trên web
# Đúng 5 bước như web: nạp thẻ trắng -> xin mã thẻ tiếp theo -> agent ISSUE -> server lưu khoá công khai
# -> thẻ ký challenge -> server kích hoạt. $replaces: mã thẻ cũ nếu đây là thẻ thay thế.
function IssueCard($token, $ownerName, $replaces = '') {
    $blank = Call POST "$Agent/dev/blank-card"
    $id = (Call GET "$Server/api/cards/next-id" -token $token).Json.cardId
    $iss = Call POST "$Agent/card/issue" @{ cardId = $id; pin = '123456'; puk = '12345678'
        profile = @{ name = $ownerName; dob = '2004-05-17'; email = 'an@example.com'; phone = '0901234567' } } $token
    $reg = Call POST "$Server/api/cards" @{ cardId = $id; ownerName = $ownerName; ownerEmail = 'an@example.com'
        ownerPhone = '0901234567'; modulusHex = $iss.Json.modulusHex; exponentHex = $iss.Json.exponentHex; replacesCardId = $replaces } $token
    $s = Sign $id
    $act = Call POST "$Server/api/cards/$id/activate" @{ challenge = $s.Challenge; signature = $s.Signature } $token
    [pscustomobject]@{ Id = $id; Blank = $blank; Issue = $iss; Register = $reg; Activate = $act }
}

# ======================================================================
# Hai thành phần đang chạy đúng chế độ; agent chặn trang web lạ; thiếu token thì bị từ chối ở cả server lẫn agent.
Section 'Agent và server'
$h = Call GET "$Agent/health"
Check 'Agent chạy ở chế độ dev' ($h.Status -eq 200 -and $h.Json.dev) $h.Text
Expect 'Server /api/health' (Call GET "$Server/api/health") 200
Expect 'Agent từ chối origin lạ (http://evil.example)' (Call GET "$Agent/card" -origin 'http://evil.example') 403
Expect 'Agent nhận origin web quản trị' (Call GET "$Agent/card" -origin 'http://localhost:5173') 200
$login = Call POST "$Server/api/admin/login" @{ username = $AdminUser; password = $AdminPassword }
Expect 'Admin đăng nhập' $login 200
# $T: token admin, dùng cho mọi thao tác quản trị bên dưới.
$T = $login.Json.token
Expect 'API admin không có token -> 401' (Call GET "$Server/api/cards") 401
Expect 'Agent phát hành không có token -> 401' (Call POST "$Agent/card/issue" @{ cardId = 'SC999999'; pin = '123456'; puk = '12345678' }) 401

# Phát hành thẻ đầy đủ, rồi kiểm hai điều không được xảy ra: phát hành đè lên thẻ đã có dữ liệu,
# và xin adminKey lần nữa cho mã thẻ đã phát hành (adminKey chỉ được trao một lần).
# modulusHex dài 512 ký tự hex = 256 byte = khoá RSA-2048.
Section 'Phát hành thẻ'
$c1 = IssueCard $T 'Nguyễn Văn An'
$id = $c1.Id
Check "Nạp thẻ trắng -> UNISSUED" ($c1.Blank.Json.stateName -eq 'UNISSUED') $c1.Blank.Text
Check "Agent ISSUE $id, trả khoá công khai 256 byte" ($c1.Issue.Status -eq 200 -and $c1.Issue.Json.modulusHex.Length -eq 512) $c1.Issue.Text
Check 'Đăng ký khoá công khai -> PENDING' ($c1.Register.Status -eq 201 -and $c1.Register.Json.status -eq 'PENDING') $c1.Register.Text
Check 'Kiểm tra RSA -> ACTIVE' ($c1.Activate.Status -eq 200 -and $c1.Activate.Json.status -eq 'ACTIVE') $c1.Activate.Text
$card = Call GET "$Agent/card"
Check "Thẻ đang cắm: $id, Hoạt động" ($card.Json.cardId -eq $id -and $card.Json.stateName -eq 'ACTIVE') $card.Text
Expect 'Phát hành lại thẻ đã có dữ liệu -> 409' (Call POST "$Agent/card/issue" @{ cardId = 'SC999999'; pin = '123456'; puk = '12345678' } $T) 409
Expect 'Xin adminKey cho mã thẻ đã phát hành -> 409' (Call POST "$Server/api/cards/$id/issue-key" @{} $T) 409

# Đóng vai app: ký challenge, đổi lấy token thẻ ($CT). Kiểm thêm:
#   challenge chỉ dùng được một lần (chống phát lại chữ ký cũ);
#   chữ ký bị sửa 1 byte cuối (giả thẻ giả) bị server phát hiện;
#   mã thẻ không có trong CSDL thì không xin được challenge.
Section 'Xác thực thẻ bằng RSA (luồng của app người dùng)'
$s = Sign $id
$v = Call POST "$Server/api/auth/verify" @{ cardId = $id; challenge = $s.Challenge; signature = $s.Signature }
Check 'Chữ ký đúng -> token thẻ' ($v.Status -eq 200 -and $v.Json.token) $v.Text
$CT = $v.Json.token
Expect 'Dùng lại challenge cũ -> 400' (Call POST "$Server/api/auth/verify" @{ cardId = $id; challenge = $s.Challenge; signature = $s.Signature }) 400
$s = Sign $id
$bad = $s.Signature.Substring(0, 510) + $(if ($s.Signature.EndsWith('00')) { '01' } else { '00' })
$v = Call POST "$Server/api/auth/verify" @{ cardId = $id; challenge = $s.Challenge; signature = $bad }
Check 'Chữ ký bị sửa (thẻ giả) -> 401 BAD_SIGNATURE' ($v.Status -eq 401 -and $v.Json.code -eq 'BAD_SIGNATURE') $v.Text
Expect 'Mã thẻ lạ -> 404' (Call POST "$Server/api/auth/challenge" @{ cardId = 'ZZ000000' }) 404

# API của app với token thẻ: ghi nhật ký, lưu bản sao lưu. Token thẻ không được dùng cho API admin.
# $vbk: một "bản sao lưu" giả, chỉ cần bắt đầu bằng 4 byte "VBK1" (56 42 4B 31) để qua bước kiểm định dạng của server.
Section 'App: nhật ký, sao lưu'
Expect 'Ghi nhật ký LOGIN' (Call POST "$Server/api/app/logs" @{ action = 'LOGIN'; result = 'OK' } $CT) 201
Expect 'Action lạ -> 400' (Call POST "$Server/api/app/logs" @{ action = 'HACK'; result = 'OK' } $CT) 400
Expect 'Token thẻ không gọi được API admin -> 401' (Call GET "$Server/api/cards" -token $CT) 401
$vbk = [byte[]](@(0x56, 0x42, 0x4B, 0x31) + (1..48 | ForEach-Object { $_ }) + @(0))
$bk = Call POST "$Server/api/app/backups" @{ data = [Convert]::ToBase64String($vbk) } $CT
Expect 'Lưu bản sao lưu VBK1' $bk 201
Expect 'Dữ liệu không phải VBK1 -> 400' (Call POST "$Server/api/app/backups" @{ data = 'aGVsbG8=' } $CT) 400

# Khoá khi thẻ có mặt: agent ghi lệnh lên thẻ trước, rồi web (ở đây là script) báo server với onCard = true.
# Thẻ bị khoá vẫn ký được (thẻ thật) nhưng server từ chối cấp token.
Section 'Khoá / mở khoá trên thẻ'
$a = Call POST "$Agent/card/admin" @{ cardId = $id; action = 'LOCK' } $T
Check 'Agent: ADMIN_CHALLENGE -> server -> ADMIN_AUTH -> khoá' ($a.Status -eq 200 -and $a.Json.stateName -eq 'ADMIN_LOCKED') $a.Text
$r = Call POST "$Server/api/cards/$id/lock" @{ onCard = $true } $T
Check 'CSDL: LOCKED, không có thao tác chờ' ($r.Json.status -eq 'LOCKED' -and $r.Json.pendingAction -eq 'NONE') $r.Text
$s = Sign $id
$v = Call POST "$Server/api/auth/verify" @{ cardId = $id; challenge = $s.Challenge; signature = $s.Signature }
Check 'Thẻ bị khoá: RSA vẫn qua nhưng bị từ chối 403 CARD_LOCKED' ($v.Status -eq 403 -and $v.Json.code -eq 'CARD_LOCKED') $v.Text
Expect 'Khoá lần nữa -> 409' (Call POST "$Server/api/cards/$id/lock" @{ onCard = $true } $T) 409
$a = Call POST "$Agent/card/admin" @{ cardId = $id; action = 'UNLOCK' } $T
Check 'Agent mở khoá trên thẻ' ($a.Json.stateName -eq 'ACTIVE') $a.Text
$r = Call POST "$Server/api/cards/$id/unlock" @{ onCard = $true } $T
Check 'CSDL: ACTIVE' ($r.Json.status -eq 'ACTIVE') $r.Text
Expect 'Agent: mã thẻ không khớp thẻ đang cắm -> 409' (Call POST "$Agent/card/admin" @{ cardId = 'SC999999'; action = 'LOCK' } $T) 409

# Khoá khi thẻ vắng (onCard = false): server chỉ đổi CSDL và ghi thao tác chờ.
# Script đóng vai app ở lần kết nối sau: verify -> nhận token "pending" ($PT) -> đồng bộ thật trên thẻ qua phiên dev
# -> báo xong. Token pending nằm trong tay app (người dùng), nên phản hồi server trả về chỉ được mở đúng thao tác
# đang chờ: server tính bằng khoá phạm vi, thẻ chỉ cho phiên admin đó làm đúng một việc. Kiểm các đường lạm dụng:
#   xin toàn quyền (P1 = 0) bằng phản hồi đó -> 6982; đang chờ KHOÁ mà gửi lệnh MỞ KHOÁ hay THU HỒI -> 6982.
# Cuối nhóm: mở khoá rồi khoá lại khi thẻ vẫn vắng thì hai thao tác chờ triệt tiêu nhau (pendingAction = NONE).
#   APDU ADMIN_LOCK khoá / mở khoá : 80 72 01 00 / 80 72 00 00 ; REVOKE : 80 73 00 00 ; GET_STATUS : 80 11 00 00 0B
Section 'Khoá khi thẻ không cắm (chờ đồng bộ)'
$r = Call POST "$Server/api/cards/$id/lock" @{ onCard = $false } $T
Check 'CSDL: LOCKED, chờ LOCK' ($r.Json.status -eq 'LOCKED' -and $r.Json.pendingAction -eq 'LOCK') $r.Text
$s = Sign $id
$v = Call POST "$Server/api/auth/verify" @{ cardId = $id; challenge = $s.Challenge; signature = $s.Signature }
Check 'Thẻ kết nối: 403 kèm token "pending" để đồng bộ' ($v.Status -eq 403 -and $v.Json.pendingAction -eq 'LOCK' -and $v.Json.token) $v.Text
$PT = $v.Json.token
Expect 'Token pending không ghi được nhật ký app -> 403' (Call POST "$Server/api/app/logs" @{ action = 'LOGIN'; result = 'OK' } $PT) 403
$null = Call POST "$Agent/dev/session/open"
$pa = PendingAuth $id $PT 0
Check 'Server trả phản hồi kèm phạm vi 1 (chỉ khoá)' ($pa.Pending.Status -eq 200 -and $pa.Pending.Json.action -eq 'LOCK' -and $pa.Pending.Json.scope -eq 1) $pa.Pending.Text
Check 'Dùng phản hồi đó xin toàn quyền admin (P1 = 0) -> 6982' ($pa.Sw -eq '6982') $pa.Sw
$pa = PendingAuth $id $PT
Check 'ADMIN_AUTH đúng phạm vi khoá -> 9000' ($pa.Sw -eq '9000') $pa.Sw
$sw = @((Sw '80720000'), (Sw '80730000'))
Check 'Phiên phạm vi khoá: mở khoá và thu hồi đều bị từ chối (6982)' (($sw -join ',') -eq '6982,6982') ($sw -join ',')
Check 'Phiên phạm vi khoá: khoá được (9000)' ((Sw '80720100') -eq '9000')
$st = Apdu '801100000B'
Check 'Thẻ ở trạng thái Admin khoá (03)' ($st.StartsWith('03')) $st
$null = Call POST "$Agent/dev/session/close"
Expect 'Báo đã đồng bộ' (Call POST "$Server/api/cards/$id/pending/done" @{ action = 'LOCK'; cardState = 'ADMIN_LOCKED' } $PT) 200
$r = Call POST "$Server/api/cards/$id/unlock" @{ onCard = $false } $T
Check 'Mở khoá khi thẻ không cắm -> chờ UNLOCK' ($r.Json.pendingAction -eq 'UNLOCK') $r.Text
$r = Call POST "$Server/api/cards/$id/lock" @{ onCard = $false } $T
Check 'Khoá lại trước khi kịp đồng bộ -> hai thao tác triệt tiêu' ($r.Json.pendingAction -eq 'NONE') $r.Text
$r = Call POST "$Server/api/cards/$id/unlock" @{ onCard = $false } $T
$null = Call POST "$Agent/dev/session/open"
$pa = PendingAuth $id $PT
Check 'Đồng bộ UNLOCK: phạm vi 2, ADMIN_AUTH 9000' ($pa.Pending.Json.scope -eq 2 -and $pa.Sw -eq '9000') "$($pa.Pending.Text) $($pa.Sw)"
$sw = @((Sw '80730000'), (Sw '80720000'))
Check 'Phiên phạm vi mở khoá: thu hồi bị từ chối, mở khoá được' (($sw -join ',') -eq '6982,9000') ($sw -join ',')
$null = Call POST "$Agent/dev/session/close"
Expect 'Đồng bộ UNLOCK' (Call POST "$Server/api/cards/$id/pending/done" @{ action = 'UNLOCK'; cardState = 'ACTIVE' } $PT) 200
Expect 'Hết thao tác chờ: server không trả phản hồi nữa -> 409' (Call POST "$Server/api/cards/$id/pending/response" @{ challenge = '00112233445566778899aabbccddeeff' } $PT) 409

# Khôi phục khi chủ thẻ quên cả PIN lẫn PUK. Script đóng vai chủ thẻ nhập sai bằng phiên dev của agent:
# sai PIN 3 lần, sai PUK 5 lần -> thẻ Khoá PUK.
# Sau đó đóng vai admin tại quầy: agent xin blob khôi phục từ server, xác thực admin, gửi ADMIN_RECOVER.
#   APDU VERIFY_PIN "000000"                      : 80 20 00 00 06 303030303030
#   APDU UNBLOCK_PUK "00000000", PIN mới "654321" : 80 22 00 00 10 08 3030303030303030 06 363534333231
Section 'Khôi phục khi quên cả PIN lẫn PUK'
Expect 'Agent khôi phục không có token -> 401' (Call POST "$Agent/card/recover" @{ cardId = $id; newPin = '246810'; newPuk = '13572468'; reason = 'x' }) 401
$a = Call POST "$Agent/card/recover" @{ cardId = $id; newPin = '246810'; newPuk = '13572468'; reason = 'Thử' } $T
Check 'Thẻ đang Hoạt động -> 409 NOT_BLOCKED (không xin khoá)' ($a.Status -eq 409 -and $a.Json.code -eq 'NOT_BLOCKED') $a.Text
$null = Call POST "$Agent/dev/session/open"
$sw = @(1..3 | ForEach-Object { Apdu '8020000006303030303030' })
Check 'Sai PIN 3 lần -> 63C2, 63C1, 6983' (($sw -join ',') -eq '63C2,63C1,6983') ($sw -join ',')
$a = Call POST "$Agent/dev/session/close"
$a = Call POST "$Agent/card/recover" @{ cardId = $id; newPin = '246810'; newPuk = '13572468'; reason = '' } $T
Check 'Thiếu lý do -> 400' ($a.Status -eq 400) $a.Text
$null = Call POST "$Agent/dev/session/open"
$sw = @(1..5 | ForEach-Object { Apdu '802200001008303030303030303006363534333231' })
Check 'Sai PUK 5 lần -> lần cuối 6983' ($sw[4] -eq '6983') ($sw -join ',')
$null = Call POST "$Agent/dev/session/close"
$cs = Call GET "$Agent/card"
Check 'Thẻ chuyển sang Khoá PUK (06), không phải Vô hiệu' ($cs.Json.stateName -eq 'PUK_BLOCKED') $cs.Text
$s = Sign $id
$v = Call POST "$Server/api/auth/verify" @{ cardId = $id; challenge = $s.Challenge; signature = $s.Signature }
Check 'Thẻ Khoá PUK vẫn ký RSA được, nhận token thẻ' ($v.Status -eq 200 -and $v.Json.token) $v.Text
Expect 'App báo trạng thái PUK_BLOCKED' (Call POST "$Server/api/app/state" @{ cardState = 'PUK_BLOCKED' } $v.Json.token) 200
Expect 'App ghi nhật ký PUK_BLOCKED' (Call POST "$Server/api/app/logs" @{ action = 'PUK_BLOCKED'; result = 'FAIL' } $v.Json.token) 201
Expect 'Token thẻ không xin được blob khôi phục -> 401' (Call POST "$Server/api/cards/$id/recovery-blob" @{ reason = 'x' } $v.Json.token) 401
$a = Call POST "$Agent/card/recover" @{ cardId = $id; newPin = '246810'; newPuk = '13572468'; reason = 'Quên PIN và PUK, đã đối chiếu CCCD' } $T
Check 'Agent: blob từ server -> ADMIN_AUTH -> ADMIN_RECOVER -> Hoạt động, PIN 3 lượt, PUK 5 lượt' `
    ($a.Status -eq 200 -and $a.Json.stateName -eq 'ACTIVE' -and $a.Json.pinTriesLeft -eq 3 -and $a.Json.pukTriesLeft -eq 5) $a.Text
$r = Call POST "$Server/api/cards/$id/recovered" @{ reason = 'Quên PIN và PUK, đã đối chiếu CCCD' } $T
Check 'CSDL: card_state = ACTIVE' ($r.Status -eq 200 -and $r.Json.cardState -eq 'ACTIVE') $r.Text
$null = Call POST "$Agent/dev/session/open"
$sw = @((Apdu '8020000006313233343536'), (Apdu '8020000006323436383130'))
Check 'PIN cũ bị từ chối (63C2), PIN mới đăng nhập được (9000)' (($sw -join ',') -eq '63C2,9000') ($sw -join ',')
$null = Call POST "$Agent/dev/session/close"
$lg = Call GET "$Server/api/logs?cardId=$id&action=RECOVER_KEY&size=10" -token $T
Check 'Nhật ký có RECOVER_KEY kèm lý do' (@($lg.Json.items | Where-Object { $_.detail -like '*CCCD*' }).Count -ge 1) $lg.Text

# Thu hồi vĩnh viễn: sau REVOKE thẻ từ chối cả việc ký (SW 6985).
# Phát hành thẻ thay thế nối với thẻ cũ; thẻ mới xem và tải được bản sao lưu của thẻ cũ để khôi phục két.
Section 'Thu hồi và thẻ thay thế'
$a = Call POST "$Agent/card/admin" @{ cardId = $id; action = 'REVOKE' } $T
Check 'Agent thu hồi trên thẻ' ($a.Json.stateName -eq 'REVOKED') $a.Text
$r = Call POST "$Server/api/cards/$id/revoke" @{ onCard = $true; reason = 'Mất thẻ' } $T
Check 'CSDL: REVOKED' ($r.Json.status -eq 'REVOKED' -and $r.Json.revokedAt) $r.Text
$sg = Call POST "$Agent/card/sign" @{ challenge = ('00' * 32) }
Check 'Thẻ đã thu hồi không ký được nữa (SW 6985)' ($sg.Status -eq 422 -and $sg.Json.sw -eq '6985') $sg.Text
$c2 = IssueCard $T 'Nguyễn Văn An' $id
Check "Phát hành thẻ thay thế $($c2.Id) cho $id" ($c2.Activate.Json.status -eq 'ACTIVE' -and $c2.Activate.Json.replacesCardId -eq $id) $c2.Activate.Text
$s = Sign $c2.Id
$v = Call POST "$Server/api/auth/verify" @{ cardId = $c2.Id; challenge = $s.Challenge; signature = $s.Signature }
$bl = Call GET "$Server/api/app/backups" -token $v.Json.token
Check 'Thẻ mới thấy bản sao lưu của thẻ cũ' ($bl.Status -eq 200 -and @($bl.Json | Where-Object { $_.cardId -eq $id }).Count -ge 1) $bl.Text
$bget = Call GET "$Server/api/app/backups/$($bk.Json.id)" -token $v.Json.token
Check 'Tải được dữ liệu sao lưu của thẻ cũ' ($bget.Status -eq 200 -and $bget.Json.data -eq [Convert]::ToBase64String($vbk)) $bget.Text

# Mọi việc ở trên đều phải để lại dấu vết: thống kê đếm đúng, nhật ký của thẻ cũ có đủ các loại thao tác
# (kể cả các lần thất bại, như RSA_AUTH/FAIL của chữ ký giả ở trên).
Section 'Thống kê, nhật ký'
$st = Call GET "$Server/api/stats" -token $T
Check 'Thống kê có thẻ ACTIVE và REVOKED' ($st.Json.cards.byStatus.ACTIVE -ge 1 -and $st.Json.cards.byStatus.REVOKED -ge 1) $st.Text
Check 'Thống kê đếm RSA_AUTH thất bại 24h' ($st.Json.last24h.rsaFail -ge 1) ($st.Json.last24h | ConvertTo-Json -Compress)
$lg = Call GET "$Server/api/logs?cardId=$id&size=100" -token $T
$actions = @($lg.Json.items | ForEach-Object { "$($_.action)/$($_.result)" })
foreach ($x in 'ISSUE/OK', 'RSA_AUTH/FAIL', 'LOCK/OK', 'UNLOCK/OK', 'REVOKE/OK', 'BACKUP/OK', 'LOGIN/FAIL') {
    Check "Nhật ký thẻ $id có $x" ($actions -contains $x) ($actions -join ', ')
}
$det = Call GET "$Server/api/cards/$id" -token $T
Check 'Chi tiết thẻ: thay bởi thẻ mới, có bản sao lưu' ($det.Json.replacedBy -eq $c2.Id -and $det.Json.backups.Count -ge 1) $det.Text

# Mã thoát = số test lỗi: chạy trong CI hay script khác thì $LASTEXITCODE = 0 nghĩa là tất cả đạt.
Write-Host "`n==== KẾT QUẢ: $script:pass đạt, $script:fail lỗi ====" -ForegroundColor $(if ($script:fail) { 'Red' } else { 'Green' })
exit $script:fail
