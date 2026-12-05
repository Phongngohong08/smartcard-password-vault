# Quản lý MySQL portable cho môi trường phát triển.
#   .\scripts\mysql.ps1 init     tạo thư mục dữ liệu, CSDL "vault" và user "vault" (chạy 1 lần)
#   .\scripts\mysql.ps1 start    chạy MySQL ngầm (chỉ nghe 127.0.0.1:3306)
#   .\scripts\mysql.ps1 stop     tắt MySQL
#   .\scripts\mysql.ps1 status
#   .\scripts\mysql.ps1 shell    mở mysql client vào CSDL vault
# Lưu ý: tài khoản root KHÔNG có mật khẩu và chỉ đăng nhập được từ máy này - chỉ dùng để phát triển.
#
# "Portable": MySQL chỉ là thư mục giải nén trong %USERPROFILE%\tools\mysql, không cài thành dịch vụ Windows,
# không cần quyền admin. Dữ liệu nằm riêng ở tools\mysql-data, cấu hình ở tools\mysql-vault.ini.
# Server Go nối vào bằng user vault / vault_dev_pw (xem VAULT_DB_DSN trong server).

# ValidateSet: chỉ nhận một trong 5 giá trị; gõ sai PowerShell báo lỗi ngay. Không truyền gì = status.
param([ValidateSet('init', 'start', 'stop', 'status', 'shell')][string]$Action = 'status')
$ErrorActionPreference = 'Stop'
# Chương trình ngoài (mysqld, mysql) ghi log ra stderr; không coi đó là lỗi, chỉ dựa vào mã thoát.
# (Biến này có tác dụng từ PowerShell 7.3; với Windows PowerShell 5.1 xem cách xử lý trong Invoke-Sql bên dưới.)
$PSNativeCommandUseErrorActionPreference = $false

# ===================== Cấu hình =====================
$tools   = Join-Path $env:USERPROFILE 'tools'
$mysql   = Join-Path $tools 'mysql'
$data    = Join-Path $tools 'mysql-data'
$ini     = Join-Path $tools 'mysql-vault.ini'
$port    = 3306
$dbUser  = 'vault'
$dbPass  = 'vault_dev_pw'

# MySQL đang chạy = có chương trình đang nghe (Listen) cổng 3306. [bool] đổi kết quả thành true / false.
function Test-Up { [bool](Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) }

# Chạy một (hoặc nhiều) câu SQL bằng tài khoản root.
#   -e $sql: thực thi câu lệnh rồi thoát. --default-character-set=utf8mb4: giữ đúng tiếng Việt.
#   $args ở đây là biến cục bộ đặt trùng tên biến tự động $args của PowerShell; trong hàm này nó chỉ là một mảng tham số.
# Vì sao tạm đổi ErrorActionPreference sang 'Continue':
#   2>&1 gộp stderr vào stdout. Trên PowerShell 5.1, mỗi dòng stderr thành một "ErrorRecord";
#   với 'Stop' thì dòng log / cảnh báo đầu tiên mà mysql, mysqld in ra stderr đã làm script dừng, dù lệnh vẫn thành công.
#   "$_" đổi từng dòng (kể cả ErrorRecord) thành chuỗi để in ra. Sau đó chỉ tin $LASTEXITCODE.
function Invoke-Sql($sql, $db = '') {
    $args = @('-u', 'root', '-h', '127.0.0.1', "-P$port", '--default-character-set=utf8mb4', '-e', $sql)
    if ($db) { $args += $db }
    $ErrorActionPreference = 'Continue'
    & "$mysql\bin\mysql.exe" @args 2>&1 | ForEach-Object { "$_" }
    $ErrorActionPreference = 'Stop'
    if ($LASTEXITCODE -ne 0) { throw "Lệnh SQL lỗi: $sql" }
}

# Chạy mysqld ngầm (-WindowStyle Hidden, không có cửa sổ) với file cấu hình riêng,
# rồi chờ tối đa 60 x 0,5 giây = 30 giây cho tới khi nó nghe cổng 3306.
# Không lên: lý do nằm trong file *.err trong thư mục dữ liệu.
function Start-MySql {
    if (Test-Up) { Write-Host "MySQL đã chạy ở cổng $port"; return }
    Start-Process -FilePath "$mysql\bin\mysqld.exe" -ArgumentList "--defaults-file=`"$ini`"" -WindowStyle Hidden
    for ($i = 0; $i -lt 60 -and -not (Test-Up); $i++) { Start-Sleep -Milliseconds 500 }
    if (-not (Test-Up)) { throw "MySQL không khởi động được - xem $data\*.err" }
    Write-Host "MySQL đang chạy ở 127.0.0.1:$port" -ForegroundColor Green
}

# ===================== Các lệnh =====================
# init (chạy một lần trên máy mới):
#   1. Ghi file cấu hình mysql-vault.ini. Khối @" ... "@ là here-string: chuỗi nhiều dòng, $(...) bên trong được thay giá trị.
#      MySQL cần dấu "/" trong đường dẫn nên đổi "\" thành "/". bind-address=127.0.0.1: máy khác không nối vào được.
#      utf8mb4: lưu được mọi ký tự Unicode (tiếng Việt, emoji). Múi giờ +07:00 cho thời gian trong nhật ký.
#   2. mysqld --initialize-insecure: tạo thư mục dữ liệu và tài khoản root KHÔNG mật khẩu (chỉ hợp cho máy phát triển).
#   3. Bật MySQL, tạo CSDL vault và user vault cho cả 'localhost' lẫn '127.0.0.1'
#      (MySQL coi hai cách nối này là hai host khác nhau), cấp toàn quyền trên CSDL vault.
#   Bảng thì không tạo ở đây: mỗi lần khởi động, server Go chạy server\schema.sql (CREATE TABLE IF NOT EXISTS).
# stop : mysqladmin shutdown - tắt êm, MySQL ghi hết dữ liệu xuống đĩa.
# shell: mở client mysql bằng user vault, gõ SQL trực tiếp (thoát bằng exit).
switch ($Action) {
    'init' {
        if (Test-Path $data) { throw "Đã có $data - nếu muốn làm lại từ đầu, chạy stop rồi xoá thư mục này" }
        @"
[mysqld]
basedir=$($mysql -replace '\\','/')
datadir=$($data -replace '\\','/')
port=$port
bind-address=127.0.0.1
character-set-server=utf8mb4
collation-server=utf8mb4_unicode_ci
default-time-zone=+07:00
"@ | Set-Content -Encoding ASCII $ini
        $ErrorActionPreference = 'Continue'
        & "$mysql\bin\mysqld.exe" "--defaults-file=$ini" --initialize-insecure --console 2>&1 | ForEach-Object { "$_" }
        $ErrorActionPreference = 'Stop'
        if ($LASTEXITCODE -ne 0) { throw 'mysqld --initialize lỗi' }
        Start-MySql
        Invoke-Sql "CREATE DATABASE IF NOT EXISTS vault CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
                    CREATE USER IF NOT EXISTS '$dbUser'@'localhost' IDENTIFIED BY '$dbPass';
                    CREATE USER IF NOT EXISTS '$dbUser'@'127.0.0.1' IDENTIFIED BY '$dbPass';
                    GRANT ALL PRIVILEGES ON vault.* TO '$dbUser'@'localhost';
                    GRANT ALL PRIVILEGES ON vault.* TO '$dbUser'@'127.0.0.1';
                    FLUSH PRIVILEGES;"
        Write-Host "Đã tạo CSDL vault, user $dbUser / $dbPass" -ForegroundColor Green
    }
    'start' { Start-MySql }
    'stop' {
        if (-not (Test-Up)) { Write-Host 'MySQL không chạy'; return }
        & "$mysql\bin\mysqladmin.exe" -u root -h 127.0.0.1 "-P$port" shutdown
        Write-Host 'Đã tắt MySQL'
    }
    'status' { if (Test-Up) { Write-Host "MySQL đang chạy ở cổng $port" } else { Write-Host 'MySQL không chạy' } }
    'shell' { & "$mysql\bin\mysql.exe" -u $dbUser "-p$dbPass" -h 127.0.0.1 "-P$port" --default-character-set=utf8mb4 vault }
}
