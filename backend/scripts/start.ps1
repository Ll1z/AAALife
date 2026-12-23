# 后台启动已打包的后端（java -jar），等待就绪后返回。
# 用法： powershell -ExecutionPolicy Bypass -File scripts\start.ps1 [-Port 8080]
# 说明：
#   - 不传 -Port 时使用 .env 的 SERVER_PORT（默认 8080）
#   - java.io.tmpdir 指向 F 盘；multipart 临时目录由 application.yml 指向 F:/AAALife-dev/multipart-tmp
#   - 日志：backend/logs/aaalife-backend.log（控制台输出在 backend/logs/console.log）
param(
    [int]$Port = 0
)
$ErrorActionPreference = 'Stop'
$backend = Split-Path -Parent $PSScriptRoot
$jdk = 'C:\Users\L1z\.jdks\openjdk-23'
if (Test-Path (Join-Path $jdk 'bin\java.exe')) {
    $env:JAVA_HOME = $jdk
    $env:Path = "$jdk\bin;$env:Path"
}
$logDir = Join-Path $backend 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
New-Item -ItemType Directory -Force -Path 'F:\AAALife-dev\tmp' | Out-Null
$jar = Join-Path $backend 'target\aaalife-backend.jar'
if (-not (Test-Path $jar)) {
    & (Join-Path $PSScriptRoot 'build.ps1')
}

$pidFile = Join-Path $logDir 'backend.pid'
if (Test-Path $pidFile) {
    $oldPid = (Get-Content $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($oldPid -and ($oldPid -match '^\d+$')) {
        $oldProc = Get-Process -Id ([int]$oldPid) -ErrorAction SilentlyContinue
        if ($oldProc -and $oldProc.ProcessName -match '^java') {
            Write-Host "已有后端进程在运行：PID=$oldPid（如需重启请先执行 scripts\stop.ps1）"
            exit 0
        }
    }
}

$java = if (Test-Path (Join-Path $jdk 'bin\java.exe')) { Join-Path $jdk 'bin\java.exe' } else { 'java' }
$javaArgs = @('-Djava.io.tmpdir=F:/AAALife-dev/tmp', '-Dfile.encoding=UTF-8', '-jar', $jar)
$envFile = Join-Path (Split-Path -Parent $backend) '.env'
$envPort = 8080
if (Test-Path $envFile) {
    $portLine = Get-Content $envFile -Encoding UTF8 -ErrorAction SilentlyContinue | Where-Object { $_ -match '^\s*SERVER_PORT\s*=' } | Select-Object -Last 1
    if ($portLine) {
        $portValue = ($portLine -split '=', 2)[1].Trim()
        if ($portValue -match '^\d+$') { $envPort = [int]$portValue }
    }
}
if ($Port -gt 0) {
    $javaArgs += "--server.port=$Port"
    $healthPort = $Port
} else {
    $healthPort = $envPort
}
$stdout = Join-Path $logDir 'console.log'
$stderr = Join-Path $logDir 'console.err.log'
$process = Start-Process -FilePath $java -ArgumentList $javaArgs -WorkingDirectory $backend `
    -RedirectStandardOutput $stdout -RedirectStandardError $stderr -PassThru -WindowStyle Hidden
Set-Content -Path $pidFile -Value $process.Id -Encoding ASCII
Write-Host "后端启动中：PID=$($process.Id)，日志 $logDir\aaalife-backend.log"

$appLog = Join-Path $logDir 'aaalife-backend.log'
for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Milliseconds 500
    if ($process.HasExited) {
        throw "后端进程提前退出（exit $($process.ExitCode)）。请查看 $stdout / $stderr / $appLog"
    }
    $healthy = $false
    try {
        $resp = Invoke-WebRequest -Uri "http://127.0.0.1:$healthPort/api/meta/upload-rules" -UseBasicParsing -TimeoutSec 2
        $healthy = ($resp.StatusCode -eq 200)
    } catch {
        $healthy = $false
    }
    if ($healthy) {
        # AdminInitializer 与 StartupReporter 在 Tomcat 就绪后以 ApplicationRunner 执行；
        # 等本次启动追加的日志出现“启动完成”再返回，确保管理员初始化已结束。
        $appended = ''
        if (Test-Path $appLog) {
            $fs = [System.IO.File]::Open($appLog, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
            try {
                # 只读日志尾部：日志可能在新的一天首次启动时轮转，旧的“文件长度偏移”会失效（读不到新增内容）
                $tailStart = [Math]::Max(0, $fs.Length - 131072)
                [void]$fs.Seek($tailStart, [System.IO.SeekOrigin]::Begin)
                $reader = New-Object System.IO.StreamReader($fs, [System.Text.Encoding]::UTF8)
                $appended = $reader.ReadToEnd()
                $reader.Dispose()
            } finally {
                $fs.Dispose()
            }
        }
        # 用本次启动的 PID 匹配“启动完成”，避免误命中旧启动日志；文案已随品牌统一为“半亩 后端启动完成”
        if ($appended -match ("(^|\s)" + [regex]::Escape([string]$process.Id) + " --- .*后端启动完成") -or -not (Test-Path $appLog)) {
            Start-Sleep -Milliseconds 200
            Write-Host "后端已就绪: http://127.0.0.1:$healthPort  PID=$($process.Id)"
            exit 0
        }
    }
}
throw "后端在 30 秒内未就绪，请查看 $appLog"
