# Khởi động toàn bộ hệ thống để phát triển / demo. Mỗi thành phần mở trong một cửa sổ riêng.
#   .\scripts\start-dev.ps1                      thẻ trên simulator :9025 (simulator của Eclipse)
#   .\scripts\start-dev.ps1 -Reader pcsc         đầu đọc thẻ thật
#   .\scripts\start-dev.ps1 -Dev                 bật nút "Nạp thẻ trắng" trên trang Phát hành thẻ
#   .\scripts\start-dev.ps1 -WebDev              chạy thêm Vite (sửa giao diện, tự tải lại) ở :5173
# Mở web: http://127.0.0.1:8080 (bản build) hoặc http://localhost:5173 (khi -WebDev).
#
# Thứ tự khởi động theo phụ thuộc: MySQL -> web (build) -> server (cần MySQL, phục vụ web) -> agent (gọi server).
# Simulator KHÔNG do script này bật: nó chạy trong Eclipse (hoặc bật tay jcsw.exe).
# Tắt tất cả: .\scripts\stop-dev.ps1

# -Dev cũng là điều kiện để App Android dùng được chế độ Simulator (/dev/session/* của agent).
param(
    [string]$Reader = 'socket:localhost:9025',
    [switch]$Dev,
    [switch]$WebDev
)
$ErrorActionPreference = 'Stop'
$root  = Split-Path -Parent $PSScriptRoot
# Go, Node.js, MySQL là bản portable trong %USERPROFILE%\tools (không cài vào hệ thống),
# nên thêm thư mục của chúng vào đầu PATH. Chỉ có tác dụng trong cửa sổ PowerShell này và các cửa sổ nó mở.
$tools = Join-Path $env:USERPROFILE 'tools'
$env:Path = "$tools\go\bin;$tools\node;$tools\mysql\bin;" + $env:Path

# Mở một cửa sổ PowerShell mới chạy $command, đặt tiêu đề cửa sổ là $title.
#   Dấu ` (backtick) trước $ : giữ nguyên chữ "$Host", "$env:Path" để cửa sổ MỚI tự hiểu,
#                              thay vì cửa sổ hiện tại thay giá trị vào ngay.
#   '$env:Path' (không có backtick): chép PATH hiện tại (đã thêm tools) sang cửa sổ mới.
#   -NoExit: cửa sổ không tự đóng khi lệnh dừng, để còn đọc được lỗi.
#   -ExecutionPolicy Bypass: cửa sổ mới chạy được script dù máy đang chặn .ps1.
# stop-dev.ps1 tìm lại các cửa sổ này nhờ chuỗi "WindowTitle = '<tiêu đề>'" có trong dòng lệnh của chúng.
function Open-Window($title, $dir, $command) {
    $cmd = "`$Host.UI.RawUI.WindowTitle = '$title'; `$env:Path = '$env:Path'; Set-Location '$dir'; $command"
    Start-Process powershell -ArgumentList '-NoExit', '-ExecutionPolicy', 'Bypass', '-Command', $cmd
}

# 1. MySQL
# Chạy ngầm, không mở cửa sổ. Đang chạy rồi thì bỏ qua.
& (Join-Path $PSScriptRoot 'mysql.ps1') start

# 2. Web: build nếu chưa có (server phục vụ web/dist)
# Chỉ build lần đầu. Sửa code web xong muốn thấy ở :8080 thì xoá web\dist rồi chạy lại script,
# hoặc dùng -WebDev để xem ở :5173 (Vite tự tải lại khi lưu file).
# Push-Location / Pop-Location: tạm chuyển vào thư mục web rồi quay về.
$web = Join-Path $root 'web'
if (-not (Test-Path "$web\node_modules")) { Push-Location $web; npm install; Pop-Location }
if (-not (Test-Path "$web\dist\index.html")) { Push-Location $web; npm run build; Pop-Location }

# 3. Server Go
# Luôn build lại (Go build nhanh, chỉ biên dịch phần đã đổi), rồi chạy file exe trong cửa sổ riêng.
# Lỗi build thì dừng luôn: không mở cửa sổ server với bản exe cũ.
$server = Join-Path $root 'server'
Push-Location $server
go build -o vault-server.exe .
if ($LASTEXITCODE -ne 0) { Pop-Location; throw 'go build lỗi' }
Pop-Location
Open-Window 'Vault server :8080' $server '.\vault-server.exe'

# 4. Card Agent
# agent.ps1 tự biên dịch rồi chạy agent. Truyền tiếp -Reader và -Dev cho nó.
$agentArgs = "-Reader '$Reader'"
if ($Dev) { $agentArgs += ' -Dev' }
Open-Window 'Card Agent :8765' $root "& '$PSScriptRoot\agent.ps1' $agentArgs"

# 5. Vite (tuỳ chọn)
# Vite phục vụ web ở :5173 và chuyển các request /api sang server :8080 (cấu hình trong web\vite.config.ts).
if ($WebDev) { Open-Window 'Web dev :5173' $web 'npm run dev' }

Write-Host ''
Write-Host 'Đã khởi động. Mở web quản trị:' -ForegroundColor Green
Write-Host ('  ' + $(if ($WebDev) { 'http://localhost:5173' } else { 'http://127.0.0.1:8080' }))
Write-Host '  Tài khoản mặc định: admin / admin123 (đổi ở trang Tài khoản)'
Write-Host 'Lưu ý: simulator chỉ nhận 1 kết nối - nếu console APDU của Eclipse đang Connect, hãy Disconnect.'
