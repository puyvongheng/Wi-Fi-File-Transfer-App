$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$AndroidRoot = (Resolve-Path "$ScriptDir\..").Path
$RepoRoot = (Resolve-Path "$AndroidRoot\..").Path
$DistDir = Join-Path $RepoRoot "dist"
New-Item -ItemType Directory -Force -Path $DistDir | Out-Null

# Always use JDK 21 (AGP 8.7.3 + Kotlin 2.0.21)
if (-not $env:JAVA_HOME -or ($env:JAVA_HOME -match "jdk-23")) {
    if (Test-Path "C:\Program Files\Java\jdk-21") {
        $env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
    } elseif (Test-Path "C:\Program Files\Java\jdk-17") {
        $env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
    }
}
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

if (-not $env:ANDROID_HOME) {
    $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
}

Write-Host "JAVA_HOME=$env:JAVA_HOME"
Write-Host "ANDROID_HOME=$env:ANDROID_HOME"

Push-Location $AndroidRoot
try {
    Write-Host "=== 1. Running unit tests and building debug APK ==="
    .\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle debug build/test failed!" }

    $DebugApkSrc = Join-Path $AndroidRoot "app\build\outputs\apk\debug\app-debug.apk"
    $DebugApkDst = Join-Path $DistDir "KOY-SHARE-debug.apk"
    Copy-Item $DebugApkSrc $DebugApkDst -Force

    Write-Host "=== 2. Preparing persistent release signing keystore (never committed) ==="
    if (-not $env:KOY_KEYSTORE_PATH) {
        $KeystoreProps = Join-Path $AndroidRoot "keystore.properties"
        $LocalKeystore = Join-Path $AndroidRoot "local-release.keystore"
        if ((Test-Path $KeystoreProps) -and (Test-Path $LocalKeystore)) {
            $rawBytes = [System.IO.File]::ReadAllBytes($KeystoreProps)
            if ($rawBytes.Length -ge 3 -and $rawBytes[0] -eq 0xEF -and $rawBytes[1] -eq 0xBB -and $rawBytes[2] -eq 0xBF) {
                [System.IO.File]::WriteAllBytes($KeystoreProps, $rawBytes[3..($rawBytes.Length - 1)])
            }
            Write-Host "Reusing persistent local release keystore (in-place APK updates enabled)"
        } else {
            $env:KOY_KEYSTORE_PATH = $LocalKeystore
            $env:KOY_KEY_ALIAS = "koyshare"
            $ephemeralPass = [Guid]::NewGuid().ToString("N")
            $env:KOY_KEYSTORE_PASS = $ephemeralPass
            $env:KOY_KEY_PASS = $ephemeralPass
            if (Test-Path $LocalKeystore) {
                Remove-Item $LocalKeystore -Force
            }
            & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -v `
                -keystore $LocalKeystore `
                -alias $env:KOY_KEY_ALIAS `
                -keyalg RSA -keysize 2048 -validity 10000 `
                -storepass $env:KOY_KEYSTORE_PASS `
                -keypass $env:KOY_KEY_PASS `
                -dname "CN=KOY SHARE, O=KOY SHARE, C=US"
            if ($LASTEXITCODE -ne 0) { throw "keytool failed!" }
            $storeFileEscaped = $LocalKeystore.Replace("\", "/")
            $propsLines = @(
                "storeFile=$storeFileEscaped"
                "storePassword=$ephemeralPass"
                "keyAlias=koyshare"
                "keyPassword=$ephemeralPass"
            )
            [System.IO.File]::WriteAllLines($KeystoreProps, $propsLines, [System.Text.UTF8Encoding]::new($false))
            Write-Host "Saved persistent keystore credentials to android/keystore.properties (gitignored)"
        }
    }

    Write-Host "=== 3. Building signed release APK ==="
    .\gradlew.bat assembleRelease --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle release build failed!" }

    $RelApkSrc = Join-Path $AndroidRoot "app\build\outputs\apk\release\app-release.apk"
    $RelApkDst = Join-Path $DistDir "KOY-SHARE-release.apk"
    Copy-Item $RelApkSrc $RelApkDst -Force

    Write-Host "=== 4. Verifying APKs with apksigner ==="
    $ApkSigner = Get-ChildItem "$env:ANDROID_HOME\build-tools" -Recurse -Filter "apksigner.bat" | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    if ($ApkSigner) {
        & $ApkSigner verify --verbose $DebugApkDst
        if ($LASTEXITCODE -ne 0) { throw "Debug APK signature verification failed!" }
        & $ApkSigner verify --verbose $RelApkDst
        if ($LASTEXITCODE -ne 0) { throw "Release APK signature verification failed!" }
    } else {
        Write-Warning "apksigner.bat not found under ANDROID_HOME/build-tools"
    }

    Write-Host "=== Android artifacts ready ==="
    Get-Item $DebugApkDst, $RelApkDst | Select-Object Name, Length
} finally {
    Pop-Location
}
