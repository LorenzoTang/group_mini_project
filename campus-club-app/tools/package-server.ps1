param(
    [string]$Version = (Get-Date -Format "yyyyMMdd-HHmm")
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    if (-not $env:JAVA_HOME) {
        throw "请先设置 JAVA_HOME 指向 JDK 21，例如 `$env:JAVA_HOME='C:\Program Files\Java\jdk-21.0.12.1'"
    }

    Write-Host "[1/3] gradle installDist"
    & ".\gradlew.bat" installDist --no-daemon --console=plain | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "installDist 失败" }

    $stageRoot = Join-Path $root "build\deploy"
    $stage = Join-Path $stageRoot "campus-club-app"
    Remove-Item -Recurse -Force $stageRoot -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force $stage | Out-Null

    Write-Host "[2/3] 复制 bin / lib / deploy"
    Copy-Item "build\install\campus-club-app\bin" $stage -Recurse
    Copy-Item "build\install\campus-club-app\lib" $stage -Recurse
    Copy-Item "deploy" $stage -Recurse
    Copy-Item "tools\smoke-test.ps1" (Join-Path $stage "deploy") -Force

    Write-Host "[3/3] 打包"
    $dist = Join-Path $root "dist"
    New-Item -ItemType Directory -Force $dist | Out-Null
    $tar = Join-Path $dist "campus-club-app-server-$Version.tar.gz"
    tar -czf $tar -C $stageRoot "campus-club-app"
    if ($LASTEXITCODE -ne 0) { throw "tar 打包失败" }

    $hash = (Get-FileHash $tar -Algorithm SHA256).Hash
    Set-Content -Path "$tar.sha256" -Value "$hash  campus-club-app-server-$Version.tar.gz" -Encoding ASCII

    $size = [math]::Round((Get-Item $tar).Length / 1MB, 1)
    Write-Host ""
    Write-Host "完成: $tar  ($size MB)"
    Write-Host "SHA256: $hash"
} finally {
    Pop-Location
}
