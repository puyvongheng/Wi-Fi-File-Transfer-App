$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = (Resolve-Path "$ScriptDir\..\..").Path
$DistDir = Join-Path $RepoRoot "dist"
$BuildDir = Join-Path $RepoRoot "build"

New-Item -ItemType Directory -Force -Path $DistDir | Out-Null

Write-Host "=== 1. Generating application icons ==="
python "$ScriptDir\generate_assets.py"

Write-Host "=== 2. Building KOY-SHARE-Portable.exe ==="
pyinstaller --noconfirm --clean `
    --distpath "$DistDir" `
    --workpath "$BuildDir\portable" `
    "$ScriptDir\koy_share_portable.spec"
if ($LASTEXITCODE -ne 0) { throw "PyInstaller portable build failed with exit code $LASTEXITCODE" }

$PortableExe = Join-Path $DistDir "KOY-SHARE-Portable.exe"
if (-not (Test-Path $PortableExe)) {
    throw "Missing $PortableExe after PyInstaller build!"
}

Write-Host "=== 3. Smoke-testing KOY-SHARE-Portable.exe ==="
$p1 = Start-Process -FilePath $PortableExe -ArgumentList "--version" -NoNewWindow -Wait -PassThru -RedirectStandardOutput "$BuildDir\portable_ver.txt"
if ($p1.ExitCode -ne 0) { throw "Portable --version failed with code $($p1.ExitCode)" }
Write-Host (Get-Content "$BuildDir\portable_ver.txt" -Raw).Trim()

$p2 = Start-Process -FilePath $PortableExe -ArgumentList "--self-test" -NoNewWindow -Wait -PassThru -RedirectStandardOutput "$BuildDir\portable_selftest.txt"
if ($p2.ExitCode -ne 0) { throw "Portable --self-test failed with code $($p2.ExitCode)" }
Write-Host (Get-Content "$BuildDir\portable_selftest.txt" -Raw).Trim()

Write-Host "=== 4. Building KOY-SHARE-Setup.exe ==="
pyinstaller --noconfirm --clean `
    --onefile --windowed `
    --name "KOY-SHARE-Setup" `
    --icon "$ScriptDir\assets\koy_share.ico" `
    --distpath "$DistDir" `
    --workpath "$BuildDir\setup" `
    --specpath "$BuildDir\setup" `
    --add-data "$PortableExe;payload" `
    --exclude-module torch --exclude-module tensorflow --exclude-module matplotlib --exclude-module numpy --exclude-module pandas --exclude-module scipy `
    "$ScriptDir\setup_installer.py"
if ($LASTEXITCODE -ne 0) { throw "PyInstaller setup build failed with exit code $LASTEXITCODE" }

$SetupExe = Join-Path $DistDir "KOY-SHARE-Setup.exe"
if (-not (Test-Path $SetupExe)) {
    throw "Missing $SetupExe after PyInstaller build!"
}

$p3 = Start-Process -FilePath $SetupExe -ArgumentList "--version" -NoNewWindow -Wait -PassThru -RedirectStandardOutput "$BuildDir\setup_ver.txt"
if ($p3.ExitCode -ne 0) { throw "Setup --version failed with code $($p3.ExitCode)" }
Write-Host (Get-Content "$BuildDir\setup_ver.txt" -Raw).Trim()

Write-Host "=== Windows artifacts ready ==="
Get-Item $PortableExe, $SetupExe | Select-Object Name, Length
