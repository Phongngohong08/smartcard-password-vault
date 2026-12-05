# Nối App Android (emulator hoặc điện thoại cắm USB) với Vault server và Card Agent trên PC.
# Trong emulator, 127.0.0.1 là chính emulator; adb reverse chuyển cổng 8080 và 8765 về PC.
# Chạy SAU khi emulator đã bật, và chạy lại mỗi lần emulator khởi động lại.
#   .\scripts\android.ps1
#   .\scripts\android.ps1 -Adb D:\Android\Sdk\platform-tools\adb.exe
#
# adb reverse tcp:8080 tcp:8080 nghĩa là: app trong máy Android gọi 127.0.0.1:8080 thì adb chuyển kết nối
# đó qua dây USB / kênh của emulator, tới 127.0.0.1:8080 trên PC. Nhờ vậy app giữ nguyên địa chỉ mặc định
# http://127.0.0.1:8080 và http://127.0.0.1:8765, không phải sửa trong màn hình Kết nối.
param([string]$Adb = '')
$ErrorActionPreference = 'Stop'

# ===================== Tìm adb =====================
# adb nằm trong Android SDK, thư mục platform-tools. Android Studio mặc định cài SDK ở %LOCALAPPDATA%\Android\Sdk;
# nếu đã đặt biến ANDROID_HOME thì ưu tiên chỗ đó.
if (-not $Adb) {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $Adb = Join-Path $sdk 'platform-tools\adb.exe'
}
if (-not (Test-Path $Adb)) {
    throw "Không thấy adb ở $Adb - cài 'Android SDK Platform-Tools' trong Android Studio, hoặc truyền -Adb <đường dẫn>"
}

# ===================== Danh sách thiết bị =====================
# "adb devices" in ra dòng tiêu đề, rồi mỗi thiết bị một dòng "<serial><TAB><trạng thái>".
# Bỏ dòng đầu (Select-Object -Skip 1), chỉ lấy thiết bị ở trạng thái "device" (sẵn sàng),
# bỏ qua "offline" / "unauthorized" (điện thoại chưa bấm cho phép USB debugging), rồi tách lấy serial.
$serials = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' } | ForEach-Object { ($_ -split '\t')[0] })
if ($serials.Count -eq 0) {
    throw 'Chưa thấy emulator / điện thoại nào. Bật emulator (hoặc cắm điện thoại, bật USB debugging) rồi chạy lại.'
}

# ===================== Nối cổng =====================
# Có nhiều thiết bị thì adb bắt chỉ rõ thiết bị nào (-s <serial>), nên lặp qua từng cái.
#   8080: Vault server (cả hai chế độ đều cần)    8765: Card Agent (chỉ chế độ Simulator cần)
# Out-Null: bỏ dòng adb in ra (số cổng), chỉ in một dòng tóm tắt cho mỗi thiết bị.
foreach ($s in $serials) {
    & $Adb -s $s reverse tcp:8080 tcp:8080 | Out-Null
    & $Adb -s $s reverse tcp:8765 tcp:8765 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "adb reverse lỗi trên $s" }
    Write-Host "  $s : 8080 (server) và 8765 (agent) đã nối về PC" -ForegroundColor Green
}

# Kiểm tra phía PC
# Nối cổng xong mà server / agent trên PC chưa chạy thì app vẫn báo "Không kết nối được",
# nên kiểm luôn hai thứ này. Chỉ in cảnh báo màu vàng, không dừng script.
# Agent phải chạy chế độ dev (/health trả "dev": true) thì app mới mở được /dev/session.
try {
    Invoke-WebRequest 'http://127.0.0.1:8080/' -UseBasicParsing -TimeoutSec 3 | Out-Null
    Write-Host '  Vault server :8080      đang chạy' -ForegroundColor Green
} catch {
    Write-Host '  Vault server :8080      KHÔNG chạy - hãy chạy .\scripts\start-dev.ps1 -Dev' -ForegroundColor Yellow
}
try {
    $h = Invoke-RestMethod 'http://127.0.0.1:8765/health' -TimeoutSec 3
    if ($h.dev) {
        Write-Host "  Card Agent :8765        đang chạy, chế độ dev, thẻ: $($h.reader)" -ForegroundColor Green
    } else {
        Write-Host '  Card Agent :8765        đang chạy nhưng KHÔNG ở chế độ dev - app chế độ Simulator sẽ không dùng được.' -ForegroundColor Yellow
        Write-Host '                          Tắt rồi bật lại: .\scripts\stop-dev.ps1 -KeepMySql; .\scripts\start-dev.ps1 -Dev' -ForegroundColor Yellow
    }
} catch {
    Write-Host '  Card Agent :8765        KHÔNG chạy - hãy chạy .\scripts\start-dev.ps1 -Dev' -ForegroundColor Yellow
}

Write-Host ''
Write-Host 'Xong. Trên app chọn "Simulator (PC)" rồi bấm "Kết nối thẻ & Xác thực RSA".' -ForegroundColor Cyan
