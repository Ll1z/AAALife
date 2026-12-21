# 构建第 1 期后端（跳过测试；测试用 scripts/smoke-test.mjs 做真实 HTTP 端到端验证）
# 用法： powershell -ExecutionPolicy Bypass -File scripts\build.ps1
$ErrorActionPreference = 'Stop'
$backend = Split-Path -Parent $PSScriptRoot
$jdk = 'C:\Users\L1z\.jdks\openjdk-23'
if (Test-Path (Join-Path $jdk 'bin\java.exe')) {
    $env:JAVA_HOME = $jdk
    $env:Path = "$jdk\bin;$env:Path"
}
Set-Location $backend
# 本地仓库固定到 F 盘（C 盘空间很小）；backend/.mvn/maven.config 也写了同样的属性。
# 注意 Windows PowerShell 5.1 会把未加引号的 -Dmaven.repo.local=... 按 '.' 拆成多个参数，
# 所以这里必须给整个 -D 参数加单引号（或改用 cmd /c 执行）。
& mvn '-Dmaven.repo.local=F:/AAALife-dev/m2repo' -q -DskipTests package
if ($LASTEXITCODE -ne 0) {
    throw "Maven 构建失败（exit $LASTEXITCODE）"
}
Write-Host "构建成功: $(Join-Path $backend 'target\aaalife-backend.jar')"
