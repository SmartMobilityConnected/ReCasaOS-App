#requires -Version 7.2
[CmdletBinding()]
param(
    [ValidateSet('debug','staging','release')][string]$Variant = 'staging',
    [switch]$OfflineGradle,
    [switch]$AndroidTests
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = Split-Path $PSScriptRoot -Parent
$meta = Get-Content -Raw -LiteralPath (Join-Path $root 'APP_PROJECT.json') | ConvertFrom-Json
$version = $meta.android.gradle
$tools = Join-Path $env:ANDROID_HOME ('build-tools\' + $meta.android.build_tools)
$cache = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $HOME '.gradle' }
$dist = Join-Path $cache "wrapper\dists\gradle-$version-bin"
if (Test-Path -LiteralPath $dist) {
    $gradle = Get-ChildItem -LiteralPath $dist -Filter gradle.bat -Recurse |
        Select-Object -First 1 -ExpandProperty FullName
} else {
    $gradle = (Get-Command gradle.bat -CommandType Application | Select-Object -First 1).Source
}
if (!$gradle) { throw "Gradle $version wird benötigt." }
if ($AndroidTests -and $Variant -ne 'debug') { throw 'Android-Tests nur im isolierten Vorschaupaket starten.' }

Push-Location -LiteralPath $root
try {
    $extra = @()
    if ($Variant -eq 'debug') { $extra += '--preview' }
    python -B android/dashboard/prepare.py @extra
    if ($LASTEXITCODE) { throw 'Dashboard-Build fehlgeschlagen.' }
    $classes = (New-Item -ItemType Directory -Force -Path '_work/checks').FullName
    $source = 'android/app/src/main/java/local/recasaos/mobile'
    javac -encoding UTF-8 -d $classes "$source/Endpoint.java" "$source/Password.java" "$source/Transfer.java" "$source/DeviceDisk.java" android/test/LocalChecks.java android/test/StorageChecks.java
    if ($LASTEXITCODE) { throw 'Prüfprogramm konnte nicht gebaut werden.' }
    java -cp $classes local.recasaos.mobile.LocalChecks
    if ($LASTEXITCODE) { throw 'Prüfung der Android-Hilfsfunktionen fehlgeschlagen.' }
    java -cp $classes local.recasaos.mobile.StorageChecks
    if ($LASTEXITCODE) { throw 'Prüfung der Dateiübertragung fehlgeschlagen.' }
    Get-ChildItem 'android/app/src/main/assets/phone/*.js' | ForEach-Object {
        node --check $_.FullName
        if ($LASTEXITCODE) { throw "Syntaxfehler in $($_.Name)." }
    }
    $suffix = $Variant.Substring(0,1).ToUpperInvariant() + $Variant.Substring(1)
    $arguments = @('-p','android',":app:assemble$suffix",'--console','plain')
    if ($OfflineGradle) { $arguments += '--offline' }
    if ($AndroidTests) { $arguments += ':app:assembleDebugAndroidTest' }
    & $gradle @arguments
    if ($LASTEXITCODE) { throw 'Android-Build fehlgeschlagen.' }
    if ($Variant -ne 'release') {
        python -B android/test/verify.py $Variant "android/app/build/outputs/apk/$Variant/app-$Variant.apk" $tools
        if ($LASTEXITCODE) { throw 'APK-Prüfung fehlgeschlagen.' }
    } else {
        Write-Output 'Unsignierte Release-APK erstellt. Separate Signierung und Produktprüfung erforderlich.'
    }
} finally { Pop-Location }
