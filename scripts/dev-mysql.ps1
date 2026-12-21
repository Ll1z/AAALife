# ============================================================================
# AAALife 本地开发用 MySQL 实例启停脚本（隔离实例，端口 3307）
#
# 为什么需要它：
#   本机 Windows 的 mysql 服务当前为 Stopped，且当前用户无权启动该服务；
#   为避免改动系统 MySQL 的数据，我们在 F 盘初始化了独立数据目录：
#     F:\AAALife-dev\mysql-data   （端口 3307，仅监听 127.0.0.1）
#   `.env` 的 DB_URL 即指向 127.0.0.1:3307/media_share。
#
# 用法（仓库根目录）：
#   powershell -ExecutionPolicy Bypass -File scripts\dev-mysql.ps1 -Action status
#   powershell -ExecutionPolicy Bypass -File scripts\dev-mysql.ps1 -Action start
#   powershell -ExecutionPolicy Bypass -File scripts\dev-mysql.ps1 -Action stop
#
# 注意：这是本地开发实例（root 空密码，仅本机监听），不要用于生产。
# 若你已有正常运行的 MySQL 服务（3306），直接改 .env 的 DB_URL 即可，不需要本脚本。
# ============================================================================
param(
    [ValidateSet('start', 'stop', 'status')]
    [string]$Action = 'status'
)

$ErrorActionPreference = 'Stop'

$basedir = 'D:\MySQL\mysql-8.0.30-winx64\mysql-8.0.30-winx64'
$mysqlExe = Join-Path $basedir 'bin\mysqld.exe'
$mysqlClient = Join-Path $basedir 'bin\mysql.exe'
$workRoot = 'F:\AAALife-dev'
$datadir = Join-Path $workRoot 'mysql-data'
$errorLog = Join-Path $workRoot 'mysql-error.log'
$outLog = Join-Path $workRoot 'mysql-stdout.log'
$errLog = Join-Path $workRoot 'mysql-stderr.log'
$port = 3307

function Get-MySqlListener {
    Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue |
        Select-Object -First 1
}

function Wait-Listening([int]$seconds) {
    for ($i = 0; $i -lt $seconds * 2; $i++) {
        Start-Sleep -Milliseconds 500
        if (Get-MySqlListener) { return $true }
    }
    return $false
}

switch ($Action) {
    'status' {
        $l = Get-MySqlListener
        if ($l) {
            Write-Host "MySQL dev 实例运行中：127.0.0.1:$port（PID=$($l.OwningProcess)）"
            & $mysqlClient -h 127.0.0.1 -P $port -u root --protocol=TCP -N -B -e "SELECT VERSION();" 2>$null
        } else {
            Write-Host "MySQL dev 实例未运行（端口 $port 无监听）。启动：scripts\dev-mysql.ps1 -Action start"
            exit 1
        }
    }
    'start' {
        if (Get-MySqlListener) {
            Write-Host "MySQL dev 实例已在运行：127.0.0.1:$port"
            exit 0
        }
        if (-not (Test-Path $mysqlExe)) { throw "未找到 mysqld.exe：$mysqlExe（请按本机实际路径修改脚本）" }
        if (-not (Test-Path $datadir)) {
            throw "未找到数据目录 $datadir。首次初始化（仅一次）：`n  & '$mysqlExe' --initialize-insecure --basedir='$basedir' --datadir='$datadir' --console`n初始化后默认 root 无密码，再建库/账号（见 docs/06-启动部署文档.md）。"
        }
        New-Item -ItemType Directory -Force -Path $workRoot | Out-Null
        $args = @(
            '--no-defaults',
            "--basedir=$basedir",
            "--datadir=$datadir",
            '--port=3307',
            '--bind-address=127.0.0.1',
            '--mysqlx=0',
            '--character-set-server=utf8mb4',
            '--collation-server=utf8mb4_0900_ai_ci',
            '--skip-log-bin',
            "--log-error=$errorLog",
            '--console'
        )
        $p = Start-Process -FilePath $mysqlExe -ArgumentList $args -PassThru -WindowStyle Hidden `
            -RedirectStandardOutput $outLog -RedirectStandardError $errLog
        Write-Host "MySQL dev 启动中：PID=$($p.Id)，端口 $port …"
        if (-not (Wait-Listening 30)) {
            if (Test-Path $errorLog) { Get-Content $errorLog -Tail 20 -ErrorAction SilentlyContinue }
            throw "MySQL dev 实例 30 秒内未就绪，请查看 $errorLog"
        }
        Write-Host "MySQL dev 已就绪：127.0.0.1:$port（PID=$($p.Id)）"
    }
    'stop' {
        $l = Get-MySqlListener
        if (-not $l) { Write-Host "MySQL dev 实例未运行。"; exit 0 }
        if ((Test-Path $mysqlClient)) {
            & $mysqlClient -h 127.0.0.1 -P $port -u root --protocol=TCP -e "SHUTDOWN;" 2>$null
        }
        for ($i = 0; $i -lt 20; $i++) {
            Start-Sleep -Milliseconds 500
            if (-not (Get-MySqlListener)) { Write-Host "MySQL dev 已停止。"; exit 0 }
        }
        $l = Get-MySqlListener
        if ($l) {
            Stop-Process -Id $l.OwningProcess -Force -ErrorAction SilentlyContinue
            Write-Host "MySQL dev 已强制停止（PID=$($l.OwningProcess)）。"
        }
    }
}
