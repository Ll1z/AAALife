# 查看后端运行状态（PID / 端口 / upload-rules 健康响应）。
param(
    [int]$Port = 8080
)
$backend = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $backend 'logs'
$pidFile = Join-Path $logDir 'backend.pid'
if (Test-Path $pidFile) {
    $pidText = (Get-Content $pidFile | Select-Object -First 1)
    $proc = if ($pidText -match '^\d+$') { Get-Process -Id ([int]$pidText) -ErrorAction SilentlyContinue } else { $null }
    if ($proc) { Write-Host "PID=$pidText ($($proc.ProcessName)) 日志=$logDir\aaalife-backend.log" } else { Write-Host 'PID 文件存在但进程未运行' }
} else {
    Write-Host '未找到 backend/logs/backend.pid'
}
try {
    $resp = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/api/meta/upload-rules" -UseBasicParsing -TimeoutSec 3
    Write-Host "健康检查 http://127.0.0.1:$Port/api/meta/upload-rules -> HTTP $($resp.StatusCode)"
    Write-Host $resp.Content
} catch {
    Write-Host "健康检查失败: $($_.Exception.Message)"
}
