[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$ArtifactZip,
    [Parameter(Mandatory = $true)][string]$EvidenceDirectory,
    [string]$Serial,
    [switch]$CheckDevice,
    [switch]$Run
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$expectedSource = 'd723b4bcf5db14cea0c6e9f3b9c73499e3cf4024'
$expectedZip = '50c3eb87ad78bf994784dfe6bf5f2f61bda77c06191431821c070a6870bdb55d'
$appId = 'com.yubin.formyself.m2qa'
$testId = "$appId.test"
$runner = "$testId/androidx.test.runner.AndroidJUnitRunner"
$classes = 'com.yubin.formyself.KanataM6N01CryptoProbeTest,com.yubin.formyself.KanataM6N03BoundedMemoryTest'
$required = @('ENV_AND_PROVIDERS', 'PERF_AND_CANCEL', 'F08_STD_VECTORS_AND_WIPE',
              'N03_LONG_FIELDS_AND_BOUNDED_MEMORY', 'N03_BRIDGE_AND_WEBVIEW')

if (!(Test-Path -LiteralPath $ArtifactZip -PathType Leaf) -or
    (Get-FileHash -LiteralPath $ArtifactZip -Algorithm SHA256).Hash -ne $expectedZip) {
    throw 'Unexpected probe ZIP SHA-256. Do not extract or install.'
}
if (Test-Path -LiteralPath $EvidenceDirectory) {
    throw 'Evidence directory already exists. Use a new directory; nothing was overwritten.'
}
$out = (New-Item -ItemType Directory -Path $EvidenceDirectory).FullName
$unpacked = Join-Path $out 'verified-apks'
Expand-Archive -LiteralPath $ArtifactZip -DestinationPath $unpacked
$sourceFile = Join-Path $unpacked 'source-sha.txt'
if ((Get-Content -Raw -LiteralPath $sourceFile).Trim() -ne $expectedSource) {
    throw 'Unexpected build source. Do not install.'
}
$hashFile = Join-Path $unpacked 'apk-sha256.txt'
$hashes = @{}
foreach ($line in (Get-Content -LiteralPath $hashFile)) {
    if ($line -notmatch '^([a-f0-9]{64})  (app-debug(?:-androidTest)?\.apk)$' -or $hashes.ContainsKey($Matches[2])) {
        throw 'Unexpected APK manifest.'
    }
    $hashes[$Matches[2]] = $Matches[1]
}
foreach ($name in @('app-debug.apk', 'app-debug-androidTest.apk')) {
    $file = Join-Path $unpacked $name
    if (!$hashes.ContainsKey($name) -or (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $hashes[$name]) {
        throw "Artifact APK SHA-256 mismatch: $name"
    }
}
if (!$Run -and !$CheckDevice) {
    Write-Output 'P7_ARM_ARTIFACT_VERIFIED_OFFLINE: no adb or phone operations performed.'
    return
}
if ($Serial -cnotmatch '^[a-zA-Z0-9][a-zA-Z0-9._:-]{0,79}$' -or $Serial -match '^emulator-') {
    throw 'Specify the approved physical test device explicitly; no default device.'
}

$adbCommand = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
if (!$adbCommand) { throw 'adb.exe not found on PATH. Use Android SDK Platform-Tools and verify adb version before connecting.' }
$adb = $adbCommand.Source
function Invoke-Adb([string[]]$Arguments) {
    # The device identifier is private; do not print ADB failures or the command.
    $result = @(& $adb -s $Serial @Arguments 2>$null)
    if ($LASTEXITCODE -ne 0) { throw 'ADB request failed on the selected device.' }
    return $result
}
if ((Invoke-Adb @('get-state')) -ne 'device') { throw 'USB debugging is not authorized for the selected device.' }
if ((Invoke-Adb @('shell','getprop','ro.product.cpu.abi')) -ne 'arm64-v8a' -or
    (Invoke-Adb @('shell','getprop','ro.kernel.qemu')) -eq '1') {
    throw 'Not an eligible ARM64 physical-device candidate. Nothing installed.'
}
$sdk = (Invoke-Adb @('shell','getprop','ro.build.version.sdk'))
if ($sdk -notmatch '^[0-9]{2,3}$' -or [int]$sdk -lt 24) { throw 'Unsupported Android SDK. Nothing installed.' }
if (Invoke-Adb @('shell','pm','list','packages',$appId)) {
    throw 'An isolated QA package is already present. Nothing overwritten or removed. Before retrying, an authorized operator must inspect and, if approved, remove only the exact leftover .m2qa QA packages; see the runbook.'
}
if (!$Run) {
    Write-Output "P7_ARM_DEVICE_PREFLIGHT_OK: ARM64, SDK $sdk, no conflicting QA package. Nothing installed."
    return
}
$log = $null
$instrument = $null
try {
    foreach ($apk in @('app-debug.apk','app-debug-androidTest.apk')) {
        $installArgs = @('install')
        if ($apk -eq 'app-debug-androidTest.apk') { $installArgs += '-t' }
        $installArgs += (Join-Path $unpacked $apk)
        try {
            if ((Invoke-Adb $installArgs) -notcontains 'Success') { throw 'Install did not report success.' }
        } catch {
            throw "Could not confirm isolated APK install ($apk). One or both QA packages may remain; no automatic cleanup. Use the runbook before retrying."
        }
    }
    $logPath = Join-Path $out 'probe-log.txt'
    $instrumentPath = Join-Path $out 'instrumentation.txt'
    $log = Start-Process -FilePath $adb -ArgumentList @('-s',$Serial,'logcat','-v','raw','-T','1','-s','KanataM6N01:I','KanataM6N03:I','*:S') `
        -RedirectStandardOutput $logPath -RedirectStandardError (Join-Path $out 'probe-stderr.local.txt') -PassThru -NoNewWindow
    Start-Sleep -Milliseconds 500
    if ($log.HasExited) { throw 'Probe log capture failed before the tests started.' }
    $instrument = Start-Process -FilePath $adb -ArgumentList @('-s',$Serial,'shell','am','instrument','-w','-r','-e','class',$classes,$runner) `
        -RedirectStandardOutput $instrumentPath -RedirectStandardError (Join-Path $out 'instrumentation-stderr.local.txt') -PassThru -NoNewWindow
    # Keep the process handle open until ExitCode is read on Windows PowerShell 5.1.
    # Without acquiring it, a fast exit can leave the PowerShell wrapper with no exit code.
    $null = $instrument.Handle
    if (!$instrument.WaitForExit(720000)) {
        $instrument.Kill()
        Invoke-Adb @('shell','am','force-stop',$appId) | Out-Null
        throw 'Probe timeout. Keep the logs local and report the incomplete run; do not repeat automatically.'
    }
    $exitCode = $instrument.ExitCode
    if ($null -eq $exitCode) { throw 'Instrumentation execution could not be confirmed (missing exit code).' }
    if ($exitCode -ne 0) { throw "Instrumentation execution failed (exit $exitCode)." }
    $text = Get-Content -Raw -LiteralPath $instrumentPath
    if ($text -notmatch '(?m)^OK \(4 tests\)\s*$' -or $text -match 'INSTRUMENTATION_FAILED|FAILURES!!!') {
        throw 'Instrumentation did not pass all four tests.'
    }
    $deadline = (Get-Date).AddSeconds(5)
    do {
        $body = [string](Get-Content -Raw -LiteralPath $logPath)
        $missing = @($required | Where-Object { $body -notmatch ('(?m)^' + [regex]::Escape($_) + '=') })
        if (!$missing.Count) { break }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    if ($missing.Count) { throw ('Missing probe records: ' + ($missing -join ', ')) }
    Write-Output 'P7_ARM_FIRST_PROBES_RECORDED: four tests and five fields, manual evidence review required; not release approval.'
} finally {
    if ($null -ne $log -and !$log.HasExited) { $log.Kill(); $log.WaitForExit() }
    # Do not clear logcat, uninstall, reset permissions, or modify the ordinary app.
    # Leave any debug deauthorization or isolated package removal to the device operator.
}
