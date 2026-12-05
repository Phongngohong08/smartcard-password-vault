# Build và chạy Card Agent (cầu nối web quản trị <-> thẻ).
#   .\scripts\agent.ps1                         thẻ trên simulator localhost:9025
#   .\scripts\agent.ps1 -Reader socket:localhost:9026
#   .\scripts\agent.ps1 -Reader pcsc            đầu đọc thẻ thật
#   .\scripts\agent.ps1 -Dev                    bật nút "Nạp thẻ trắng" (nạp lại applet trên simulator)
# Agent dùng lại VaultCard.java của bộ test applet (PasswordVault\tester).
#
# Script làm hai việc: (1) biên dịch mã nguồn agent bằng javac, (2) chạy agent bằng java.
# Không dùng Maven / Gradle: chỉ cần JDK và hai file jar có sẵn trong Java Card SDK.
# Thường không gọi trực tiếp script này: start-dev.ps1 gọi nó trong cửa sổ "Card Agent :8765".

# ===================== Tham số =====================
# param(...) khai báo tham số dòng lệnh, kèm giá trị mặc định.
#   [switch]: cờ bật / tắt, không cần giá trị (-Dev, -BuildOnly).
#   -BuildOnly: chỉ biên dịch rồi thoát, không chạy agent (để kiểm tra code có lỗi biên dịch không).
param(
    [string]$Reader = 'socket:localhost:9025',
    [string]$Server = 'http://127.0.0.1:8080',
    [int]$Port = 8765,
    [switch]$Dev,
    [switch]$BuildOnly
)
# Lỗi nào cũng dừng script ngay, không chạy tiếp các bước sau với trạng thái hỏng.
$ErrorActionPreference = 'Stop'

# ===================== Đường dẫn =====================
# $PSScriptRoot  : thư mục chứa script này (vault-system\scripts).
# Split-Path -Parent: lấy thư mục cha. $root = vault-system, $applet = PasswordVault (nằm cạnh vault-system).
# $jcSim: thư mục simulator của Java Card SDK; đặt biến môi trường JC_HOME_SIMULATOR nếu cài chỗ khác.
# $libs : hai jar của SDK mà agent cần, nối bằng dấu ";" (dấu phân cách đường dẫn trên Windows):
#   amservice.jar     : AMService - nạp / cài applet lên simulator (dùng cho /dev/blank-card)
#   socketprovider.jar: provider javax.smartcardio nói chuyện với simulator qua socket (reader "socket:...")
# $out  : nơi chứa file .class sau khi biên dịch (agent\build, không đưa lên git).
$root     = Split-Path -Parent $PSScriptRoot
$applet   = Join-Path (Split-Path -Parent $root) 'PasswordVault'
$jcSim    = if ($env:JC_HOME_SIMULATOR) { $env:JC_HOME_SIMULATOR } else { 'C:\javacard\simulator' }
$libs     = "$jcSim\client\AMService\amservice.jar;$jcSim\client\COMService\socketprovider.jar"
$out      = Join-Path $root 'agent\build'

# ===================== Mã nguồn =====================
# Mọi file .java trong agent\src, cộng 4 file lấy từ bộ test applet:
#   VaultCard : soạn APDU của applet | Hex: in hex | Simulator: nạp lại applet | BackupFile: định dạng sao lưu VBK1
# @( ... ) ép kết quả thành mảng (kể cả khi chỉ có 1 file); += nối thêm phần tử vào mảng.
$sources  = @(Get-ChildItem -Recurse (Join-Path $root 'agent\src') -Filter *.java | ForEach-Object { $_.FullName })
$sources += @('VaultCard', 'Hex', 'Simulator', 'BackupFile') | ForEach-Object { Join-Path $applet "tester\src\vault\tester\$_.java" }

# ===================== Biên dịch =====================
# Xoá bản build cũ để không còn sót file .class của lớp đã bị xoá / đổi tên.
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $out | Out-Null
Write-Host '== javac agent' -ForegroundColor Cyan
# -encoding UTF-8           : mã nguồn có chú thích tiếng Việt
# -p $libs                  : đặt hai jar SDK lên module path (chúng được đóng gói dạng module Java)
# --add-modules ALL-MODULE-PATH: nạp mọi module trên module path để code agent dùng được
# -d $out                   : thư mục ra
# & : toán tử gọi chương trình ngoài; $LASTEXITCODE: mã thoát của chương trình đó (0 = thành công).
& javac -encoding UTF-8 -p $libs --add-modules ALL-MODULE-PATH -d $out $sources
if ($LASTEXITCODE -ne 0) { throw 'javac agent failed' }
if ($BuildOnly) { return }

# ===================== Chạy =====================
# $cap  : file CAP của applet do PasswordVault\scripts\build-applet.ps1 tạo ra.
# $props: file cấu hình kết nối simulator đi kèm SDK, AMService cần nó khi nạp applet.
# Chỉ chế độ -Dev mới cần hai file này (cho /dev/blank-card), nên chỉ kiểm khi có -Dev.
$cap   = Join-Path $applet 'build\cap\vault\javacard\vault.cap'
$props = "$jcSim\samples\client.config.properties"
$agentArgs = @("--port=$Port", "--server=$Server", "--reader=$Reader")
if ($Dev) {
    if (-not (Test-Path $cap)) { throw "Chưa có $cap - chạy PasswordVault\scripts\build-applet.ps1 trước" }
    $agentArgs += @('--dev', "--cap=$cap", "--props=$props")
}
# -Dsun.stdout.encoding=UTF-8: in tiếng Việt ra cửa sổ không bị lỗi font.
# -cp $out: thư mục chứa các lớp vừa biên dịch. vault.agent.CardAgent: lớp có hàm main.
# @agentArgs (splatting): trải mảng thành từng tham số riêng --port=... --server=... cho java.
# Lệnh này chạy mãi (agent là máy chủ HTTP) cho tới khi đóng cửa sổ hoặc chạy stop-dev.ps1.
& java "-Dsun.stdout.encoding=UTF-8" -p $libs --add-modules ALL-MODULE-PATH -cp $out vault.agent.CardAgent @agentArgs
