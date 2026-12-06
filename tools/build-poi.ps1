# Rebuilds app/libs/poi-android-6.0.0.jar: Apache POI 6.0.0 (Word / Excel / PowerPoint), "shaded" so it runs
# on Android, using the open-source poi-on-android project (Apache License 2.0).
# You only need this to update POI. The ready jar is already committed in app/libs.
#
# Usage (from the project root, in PowerShell):
#   .\tools\build-poi.ps1
# Needs: git, and a JDK 17+ (Android Studio's is fine; the script uses it if JAVA_HOME isn't set).

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path $root "third_party\poi-on-android"   # third_party/ is git-ignored
# The poi-on-android commit this jar was built from (POI 6.0.0).
$commit = "4ff38a46be9716d5950fb0819e00be812605a695"

if (-not $env:JAVA_HOME) {
    foreach ($p in @("C:\Program Files\Android\Android Studio\jbr", "C:\Program Files\Android\Android Studio1\jbr")) {
        if (Test-Path $p) { $env:JAVA_HOME = $p; break }
    }
}
if (-not $env:JAVA_HOME) { throw "Set JAVA_HOME to a JDK 17 or newer." }

if (-not (Test-Path $work)) {
    git clone https://github.com/centic9/poi-on-android.git $work
}
Push-Location $work
try {
    git fetch origin
    git checkout $commit
    # Builds poishadow/build/libs/poishadow-all.jar (POI + its dependencies, with javax.xml / java.awt
    # classes moved to org.apache.poi.* so they don't clash with Android).
    & .\gradlew.bat :poishadow:shadowJar --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "poi-on-android build failed" }
    $jar = Join-Path $work "poishadow\build\libs\poishadow-all.jar"
    Copy-Item $jar (Join-Path $root "app\libs\poi-android-6.0.0.jar") -Force
    Write-Host "Updated app\libs\poi-android-6.0.0.jar"
    Write-Host "SHA-256:" (Get-FileHash (Join-Path $root "app\libs\poi-android-6.0.0.jar") -Algorithm SHA256).Hash
} finally {
    Pop-Location
}
