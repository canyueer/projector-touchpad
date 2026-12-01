param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Key = (Join-Path $env:LOCALAPPDATA 'ProjectorTouchpad\local-signing.p12')
)

$ErrorActionPreference = 'Stop'
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$Sdk = (Resolve-Path -LiteralPath $Sdk).Path
$platform = Join-Path $Sdk 'platforms\android-34\android.jar'
$tools = Join-Path $Sdk 'build-tools\34.0.0'
if (!(Test-Path -LiteralPath $platform) -or !(Test-Path -LiteralPath $tools)) {
    throw 'Install Android SDK platform 34 and Build Tools 34.0.0, or pass their SDK root with -Sdk.'
}

function Resolve-JavaTool($Name) {
    if ($JavaHome) { return (Join-Path $JavaHome "bin\$Name.exe") }
    return (Get-Command "$Name.exe").Source
}

function Invoke-Checked($Command, [string[]]$Arguments) {
    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Command failed ($LASTEXITCODE)" }
}

$java = Resolve-JavaTool java
$javac = Resolve-JavaTool javac
$keytool = Resolve-JavaTool keytool
$jar = Resolve-JavaTool jar
$aapt = Join-Path $tools 'aapt2.exe'
$align = Join-Path $tools 'zipalign.exe'
$signer = Join-Path $tools 'lib\apksigner.jar'
$d8 = Join-Path $tools 'lib\d8.jar'
$work = Join-Path ([System.IO.Path]::GetTempPath()) ('projector-touchpad-' + [Guid]::NewGuid().ToString('N'))
$dist = Join-Path $PSScriptRoot 'dist'
$manifest = [xml](Get-Content -LiteralPath (Join-Path $PSScriptRoot 'AndroidManifest.xml') -Raw)
$version = $manifest.manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
$apk = Join-Path $dist "Projector-Touchpad-$version.apk"
$signPassword = if ($env:PROJECTOR_TOUCHPAD_SIGN_PASSWORD) { $env:PROJECTOR_TOUCHPAD_SIGN_PASSWORD } else { 'local-touchpad' }
$signKey = [System.IO.Path]::GetFullPath($Key)

New-Item -ItemType Directory $work | Out-Null
$previousPassword = $env:PROJECTOR_TOUCHPAD_BUILD_KEY_PASS
$env:PROJECTOR_TOUCHPAD_BUILD_KEY_PASS = $signPassword
try {
    foreach ($item in @('src', 'assets', 'res', 'AndroidManifest.xml')) {
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot $item) -Destination $work -Recurse
    }
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'LICENSE') -Destination (Join-Path $work 'assets/project-license.txt')
    if (!(Test-Path -LiteralPath $signKey)) {
        New-Item -ItemType Directory -Force (Split-Path -Parent $signKey) | Out-Null
        Invoke-Checked $keytool @('-genkeypair', '-keystore', $signKey, '-storetype', 'PKCS12',
            '-storepass:env', 'PROJECTOR_TOUCHPAD_BUILD_KEY_PASS', '-alias', 'projector-touchpad',
            '-keyalg', 'RSA', '-keysize', '2048', '-validity', '3650', '-dname', 'CN=Projector Touchpad Local')
    }
    Push-Location $work
    try {
        New-Item -ItemType Directory 'classes','dex' | Out-Null
        Invoke-Checked $aapt @('compile', '--dir', 'res', '-o', 'compiled.zip')
        Invoke-Checked $aapt @('link', '-I', $platform, '--manifest', 'AndroidManifest.xml',
            '-A', 'assets', '-o', 'unsigned.apk', 'compiled.zip')
        $sources = @(Get-ChildItem -LiteralPath 'src' -Recurse -Filter '*.java' | ForEach-Object FullName)
        Invoke-Checked $javac (@('-encoding', 'UTF-8', '--release', '8', '-cp', $platform, '-d', 'classes') + $sources)
        Invoke-Checked $jar @('cf', 'app-classes.jar', '-C', 'classes', '.')
        Invoke-Checked $java @('-cp', $d8, 'com.android.tools.r8.D8', '--min-api', '28',
            '--lib', $platform, '--output', 'dex', 'app-classes.jar')
        Invoke-Checked $jar @('uf', 'unsigned.apk', '-C', 'dex', 'classes.dex')
        Invoke-Checked $align @('-p', '-f', '4', 'unsigned.apk', 'aligned.apk')
        Invoke-Checked $java @('-jar', $signer, 'sign', '--ks', $signKey, '--ks-key-alias', 'projector-touchpad',
            '--ks-pass', 'env:PROJECTOR_TOUCHPAD_BUILD_KEY_PASS', '--v4-signing-enabled', 'false', '--out', 'signed.apk', 'aligned.apk')
        Invoke-Checked $java @('-jar', $signer, 'verify', '--verbose', 'signed.apk')
        New-Item -ItemType Directory -Force $dist | Out-Null
        Copy-Item -LiteralPath 'signed.apk' -Destination $apk -Force
    } finally {
        Pop-Location
    }
} finally {
    $resolvedWork = (Resolve-Path -LiteralPath $work).Path
    $temp = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath()).TrimEnd('\') + '\'
    if ($resolvedWork.StartsWith($temp, [StringComparison]::OrdinalIgnoreCase) -and
            (Split-Path -Leaf $resolvedWork) -match '^projector-touchpad-[a-f0-9]{32}$') {
        Remove-Item -LiteralPath $resolvedWork -Recurse -Force
    }
    $env:PROJECTOR_TOUCHPAD_BUILD_KEY_PASS = $previousPassword
}
Get-FileHash -Algorithm SHA256 -LiteralPath $apk
