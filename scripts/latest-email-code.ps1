# ============================================================================
# AAALife 本地开发辅助：从后端日志读取最新的邮箱验证码
#
# 背景：本地开发默认 SMTP_ENABLED=false —— 后端不会真正发邮件，而是把验证码
# 打印到 backend/logs/aaalife-backend.log（标记 [AAALIFE_EMAIL_CODE]）。
# 生产环境应配置 SMTP_ENABLED=true，此时日志不会包含验证码，本脚本也不适用。
#
# 用法（仓库根目录）：
#   powershell -ExecutionPolicy Bypass -File scripts\latest-email-code.ps1 `
#       -Email 你的邮箱 -Purpose REGISTER
#   -Purpose 可选 REGISTER（注册） / RESET_PASSWORD（重置密码）；不传则显示最新一条。
# ============================================================================
param(
    [string]$Email = '',
    [string]$Purpose = ''
)

$ErrorActionPreference = 'Stop'

if ($Purpose -and $Purpose -notin @('REGISTER', 'RESET_PASSWORD')) {
    Write-Host 'Purpose 只能是 REGISTER 或 RESET_PASSWORD（不区分大小写请用大写）。'
    exit 2
}

$logPath = Join-Path (Split-Path -Parent $PSScriptRoot) 'backend\logs\aaalife-backend.log'
if (-not (Test-Path $logPath)) {
    Write-Host "找不到后端日志：$logPath"
    Write-Host '请确认后端已启动（backend\scripts\start.ps1）。'
    exit 1
}

# 匹配：2026-12-21T14:33:22.840+08:00 INFO ... [AAALIFE_EMAIL_CODE] purpose=REGISTER email=x@y code=123456 expiresInSeconds=600 ...
$pattern = '^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}).*\[AAALIFE_EMAIL_CODE\] purpose=(\w+) email=(\S+) code=(\d{6}) expiresInSeconds=(\d+)'
$hits = @()
foreach ($line in Get-Content -Path $logPath -Encoding UTF8 -Tail 20000) {
    $m = [regex]::Match($line, $pattern)
    if (-not $m.Success) { continue }
    $p = $m.Groups[2].Value
    $e = $m.Groups[3].Value
    if ($Purpose -and ($p -ne $Purpose)) { continue }
    if ($Email -and ($e -ne $Email)) { continue }
    $hits += [pscustomobject]@{
        time    = $m.Groups[1].Value
        purpose = $p
        email   = $e
        code    = $m.Groups[4].Value
        ttl     = $m.Groups[5].Value
    }
}

if ($hits.Count -eq 0) {
    Write-Host '没有在日志中找到匹配的验证码。'
    Write-Host '请先在网页点一次「获取验证码」（页面提示发送成功即可），再运行本脚本；'
    Write-Host '并确认邮箱/用途填写正确。'
    exit 1
}

$last = $hits[-1]
Write-Host "最新验证码：$($last.code)"
Write-Host "邮箱：$($last.email)  用途：$($last.purpose)  请求时间：$($last.time)"
Write-Host '注意：验证码 10 分钟内有效、只能用一次；再次点击「获取验证码」会让旧码立即作废。'
