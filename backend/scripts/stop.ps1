# 停止由 start.ps1 启动的后端（默认按 logs/backend.pid；可传 -Port 按监听端口定位 java 进程）。
# 用法： powershell -ExecutionPolicy Bypass -File scripts\stop.ps1 [-Port 8080]
param(
    [int]$Port = 0
)
$ErrorActionPreference = 'Stop'
$backend = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $backend 'logs'
$pidFile = Join-Path $logDir 'backend.pid'
$targets = @()

if (Test-Path $pidFile) {
    $pidText = (Get-Content $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($pidText -and ($pidText -match '^\d+$')) {
        $proc = Get-Process -Id ([int]$pidText) -ErrorAction SilentlyContinue
        if ($proc -and $proc.ProcessName -match '^java') {
            $targets += [int]$pidText
        }
    }
}
if ($Port -gt 0) {
    $conn = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($conn) {
        $proc = Get-Process -Id $conn.OwningProcess -ErrorAction SilentlyContinue
        if ($proc -and $proc.ProcessName -match '^java') {
            $targets += [int]$conn.OwningProcess
        }
    }
}
$targets = $targets | Select-Object -Unique
if (-not $targets -or $targets.Count -eq 0) {
    Write-Host '未找到由脚本记录的后端 Java 进程'
    Remove-Item $pidFile -ErrorAction SilentlyContinue
    exit 0
}
foreach ($targetPid in $targets) {
    Stop-Process -Id $targetPid -Force -ErrorAction SilentlyContinue
    Write-Host "已停止后端进程 PID=$targetPid"
}
Start-Sleep -Milliseconds 500
Remove-Item $pidFile -ErrorAction SilentlyContinue
