# Windows PowerShell 5.1+. Sign an assembled release or export a portable,
# password-protected copy of its key. Never create a replacement signing key.
[CmdletBinding()]
param(
    [string] $KeyStore = "$env:LOCALAPPDATA\WTMonitorTerminal-Signing\wtmonitor-release.p12",
    [string] $BackupTo,
    [string] $BuildTools = '37.0.0'
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = Split-Path $PSScriptRoot -Parent
$aliasName = 'wtmonitor-release'
$expected = 'f7eae721bed94164ff86d15a0a372c061f98451d18cfb95aafe609879fea4eb0'
$keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
$sdk = Join-Path $env:ANDROID_HOME "build-tools\$BuildTools"
$signer = Join-Path $sdk 'apksigner.bat'
$align = Join-Path $sdk 'zipalign.exe'
$store = (Resolve-Path -LiteralPath $KeyStore).Path
if ($env:WT_APK_SIGNING_PASSWORD) { throw 'Reserved signing variable already in use.' }

if ($BackupTo) {
    $dest = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($BackupTo)
    if ($dest.StartsWith("$root\", 'OrdinalIgnoreCase') -or (Test-Path -LiteralPath $dest) -or
        [IO.Path]::GetExtension($dest) -ne '.p12') {
        throw 'Choose a NEW .p12 file on a private drive outside the project.'
    }
} else {
    $inputApk = Join-Path $root 'app\build\outputs\apk\release\app-release-unsigned.apk'
    $unsigned = (Resolve-Path -LiteralPath $inputApk).Path
    & $align -c -P 16 4 $unsigned
    if ($LASTEXITCODE) { throw 'Unsigned APK is not aligned.' }
    $badging = & "$sdk\aapt2.exe" dump badging $unsigned
    if ($LASTEXITCODE -or ($badging -match '^application-debuggable') -or
        $badging[0] -notmatch "^package: name='com\.fishfy\.wtmonitorterminal' versionCode='\d+' versionName='(\d+\.\d+\.\d+)'" ) {
        throw 'Not a WTMonitorTerminal production APK.'
    }
    $version = $Matches[1]
    $folder = Join-Path $root 'build\signed'
    $null = New-Item -ItemType Directory -Force -Path $folder
    $out = Join-Path $folder "WTMonitorTerminal-$version.apk"
}

if ($PSBoundParameters.ContainsKey('KeyStore')) {
    $password = Read-Host 'Password of restored PKCS12 key' -AsSecureString
} else {
    $locked = Join-Path (Split-Path $store -Parent) 'storepass.dpapi'
    $password = ConvertTo-SecureString ([IO.File]::ReadAllText($locked).Trim())
}
try {
    $env:WT_APK_SIGNING_PASSWORD = [Net.NetworkCredential]::new('', $password).Password
    $info = & $keytool '-J-Duser.language=en' -list -v -alias $aliasName -keystore $store -storepass:env WT_APK_SIGNING_PASSWORD
    if ($LASTEXITCODE -or (($info -join "`n").Replace(':','') -notmatch $expected)) {
        throw 'Release key does not match the original certificate.'
    }
    if ($BackupTo) {
        # keytool prompts for a NEW destination password on the console.
        & $keytool -importkeystore -srckeystore $store -srcstoretype PKCS12 -srcalias $aliasName `
            -srcstorepass:env WT_APK_SIGNING_PASSWORD -destkeystore $dest -deststoretype PKCS12
        if ($LASTEXITCODE -or !(Test-Path -LiteralPath $dest)) { throw 'Key backup failed.' }
        return
    }
    & $signer sign --ks $store --ks-type PKCS12 --ks-key-alias $aliasName `
        --ks-pass env:WT_APK_SIGNING_PASSWORD --v2-signing-enabled true --v3-signing-enabled true `
        --v4-signing-enabled false --out $out $unsigned
    if ($LASTEXITCODE) { throw 'Signing failed.' }
} finally {
    $env:WT_APK_SIGNING_PASSWORD = $null
    $password.Dispose()
}
$summary = & $signer verify --verbose --print-certs $out
if ($LASTEXITCODE -or !($summary -match "certificate SHA-256 digest: $expected$") -or
    !($summary -match '^Verified using v3 scheme .*: true$')) { throw 'APK verification failed.' }
$summary
& $align -c -P 16 4 $out
if ($LASTEXITCODE) { throw 'Signed APK alignment failed.' }
Get-FileHash -Algorithm SHA256 -LiteralPath $out
