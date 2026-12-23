param([switch]$Update)
$ErrorActionPreference='Stop'
$variant=if($Update){'release'}else{'debug'}
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
function Invoke-BuildStep($program, $arguments) {
    & $program @arguments
    if ($LASTEXITCODE -ne 0) { throw "$program exited $LASTEXITCODE" }
}
Invoke-BuildStep 'pnpm.cmd' @('test')
Invoke-BuildStep 'pnpm.cmd' @('run','build')
Invoke-BuildStep 'pnpm.cmd' @('exec','cap','sync','android')
Push-Location android
try {
    if ($Update) { Invoke-BuildStep '.\gradlew.bat' @('assembleRelease','-PzopsUpdate','--console=plain') }
    else { Invoke-BuildStep '.\gradlew.bat' @('assembleDebug','--console=plain') }
}
finally { Pop-Location }
$output="android\app\build\outputs\apk\$variant"
$app = "$output\app-$variant.apk"
$signer = "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat"
$verification = Invoke-BuildStep $signer @('verify','--verbose','--print-certs',$app)
$verification
if ($Update) {
    $expected = $env:ZOPS_ANDROID_CERT_SHA256
    if (!$expected -and (Test-Path -LiteralPath '.env.local')) {
        $line = Select-String -LiteralPath '.env.local' -Pattern '^ZOPS_ANDROID_CERT_SHA256=([0-9a-fA-F]{64})$'
        if ($line.Count -eq 1) { $expected = $line.Matches[0].Groups[1].Value }
    }
    if ($expected -notmatch '^[a-fA-F0-9]{64}$') { throw 'Set ZOPS_ANDROID_CERT_SHA256 to the trusted update certificate digest' }
    $certs = @($verification | Where-Object { $_ -match '^Signer #\d+ certificate SHA-256 digest:' })
    if ($certs.Count -ne 1 -or $certs[0].Trim() -ne "Signer #1 certificate SHA-256 digest: $expected") {
        throw 'APK signing certificate differs from the installed update channel'
    }
}
New-Item outputs -ItemType Directory -Force | Out-Null
$metadata=Get-Content -LiteralPath "$output\output-metadata.json" -Raw -Encoding UTF8 | ConvertFrom-Json
$entry=$metadata.elements[0]
$version=$entry.versionName
$package=Get-Content -LiteralPath package.json -Raw -Encoding UTF8 | ConvertFrom-Json
if($version -notmatch '^\d+\.\d+\.\d+$' -or $version -ne $package.version -or $metadata.applicationId -ne 'com.zops.mobile'){throw 'Android and package.json versions must match'}
Copy-Item -LiteralPath $app -Destination "outputs\zOps-$version-$variant.apk"
if (!$Update) { return }
$channel='outputs\assets\zops-updates\android'
New-Item $channel -ItemType Directory -Force | Out-Null
Copy-Item -LiteralPath $app -Destination "$channel\zOps-$version.apk"
$sha=[System.Security.Cryptography.SHA256]::Create()
try {
    $bytes=[System.IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $app).Path)
    $hash=([System.BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-','')
    Write-Output ("SHA256 " + $hash)
    $manifest=[ordered]@{
      packageName=$metadata.applicationId
      versionCode=$entry.versionCode
      versionName=$version
      bytes=$bytes.Length
      sha256=$hash
      notes=$package.releaseNotes
    } | ConvertTo-Json
    [System.IO.File]::WriteAllText((Join-Path (Get-Location).Path "$channel\latest.json"),$manifest,[System.Text.UTF8Encoding]::new($false))
} finally { $sha.Dispose() }
