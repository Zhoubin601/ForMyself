[CmdletBinding()]
param([Parameter(Mandatory = $true)][string]$ArtifactZip)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or
        $env:RUNNER_OS -ne 'Windows' -or !$env:RUNNER_TEMP) {
    throw 'The fake-adb rehearsal is only for disposable GitHub-hosted Windows CI.'
}
$scratch = Join-Path $env:RUNNER_TEMP ('p7-arm-rehearsal-' + [Guid]::NewGuid().ToString('N'))
$fakeDir = (New-Item -ItemType Directory -Path $scratch).FullName
$fakeAdb = Join-Path $fakeDir 'adb.exe'
$target = Join-Path $PSScriptRoot 'run-arm-probes-windows.ps1'
$fakeSerial = 'P7_ci_fake_device'

# Windows PowerShell 5.1 compiles this standalone fixture into the only adb.exe
# the probe can find. It never starts adb, opens sockets or connects to a phone.
Add-Type -OutputAssembly $fakeAdb -OutputType ConsoleApplication -TypeDefinition @'
using System;
using System.IO;
using System.Linq;
using System.Threading;

public static class FakeP7Adb {
    static readonly string Owner = "com.yubin.formyself.m2qa";
    static readonly string Test = Owner + ".test";
    static readonly string Runner = Test + "/androidx.test.runner.AndroidJUnitRunner";
    static readonly string Classes = "com.yubin.formyself.KanataM6N01CryptoProbeTest,com.yubin.formyself.KanataM6N03BoundedMemoryTest";

    public static int Main(string[] all) {
        string state = Environment.GetEnvironmentVariable("P7_FAKE_ADB_STATE");
        string mode = Environment.GetEnvironmentVariable("P7_FAKE_ADB_MODE");
        if (state == null || !Directory.Exists(state)) return 66;
        string app = Path.Combine(state, "first");
        string test = Path.Combine(state, "second");
        string trace = Path.Combine(state, "calls.txt");
        if (all.Length < 3 || all[0] != "-s" || all[1] != "P7_ci_fake_device")
            return Reject(trace);
        string[] a = all.Skip(2).ToArray();
        string text = String.Join(" ", a);
        switch (text) {
            case "get-state": return Reply(trace, "get-state", "device");
            case "shell getprop ro.product.cpu.abi": return Reply(trace, "abi", "arm64-v8a");
            case "shell getprop ro.kernel.qemu": return Reply(trace, "qemu", "0");
            case "shell getprop ro.build.version.sdk": return Reply(trace, "sdk", "34");
            default: break;
        }
        if (text == "shell pm list packages " + Owner) {
            File.AppendAllText(trace, "packages\n");
            if (File.Exists(app)) Console.WriteLine("package:" + Owner);
            if (File.Exists(test)) Console.WriteLine("package:" + Test);
            return 0;
        }
        if (a.Length == 2 && a[0] == "install" && File.Exists(a[1])
                && Path.GetFileName(a[1]) == "app-debug.apk" && !File.Exists(app)) {
            File.WriteAllText(app, "");
            return Reply(trace, "install-app", "Success");
        }
        if (a.Length == 3 && a[0] == "install" && a[1] == "-t" && File.Exists(a[2])
                && Path.GetFileName(a[2]) == "app-debug-androidTest.apk" && File.Exists(app)
                && !File.Exists(test)) {
            if (mode == "partial") {
                File.AppendAllText(trace, "install-test-failed\n");
                Console.Error.WriteLine("Fake second APK failure");
                return 17;
            }
            File.WriteAllText(test, "");
            return Reply(trace, "install-test", "Success");
        }
        if (text == "logcat -v raw -T 1 -s KanataM6N01:I KanataM6N03:I *:S"
                && File.Exists(app) && File.Exists(test)) {
            File.AppendAllText(trace, "logcat\n");
            Console.WriteLine("ENV_AND_PROVIDERS={\"fixture\":true}");
            Console.WriteLine("PERF_AND_CANCEL={\"fixture\":true}");
            Console.WriteLine("F08_STD_VECTORS_AND_WIPE={\"fixture\":true}");
            Console.WriteLine("N03_LONG_FIELDS_AND_BOUNDED_MEMORY={\"fixture\":true}");
            if (mode != "missing") Console.WriteLine("N03_BRIDGE_AND_WEBVIEW={\"fixture\":true}");
            Console.Out.Flush();
            Thread.Sleep(20000);
            return 0;
        }
        if (text == "shell am instrument -w -r -e class " + Classes + " " + Runner
                && File.Exists(app) && File.Exists(test))
            return Reply(trace, "instrument", "INSTRUMENTATION_STATUS_CODE: 0\n\nOK (4 tests)");
        return Reject(trace);
    }

    static int Reply(string trace, string verb, string value) {
        File.AppendAllText(trace, verb + "\n");
        Console.WriteLine(value);
        return 0;
    }

    static int Reject(string trace) {
        File.AppendAllText(trace, "unexpected\n");
        return 67;
    }
}
'@

function Assert-Trace([string]$directory, [string]$expected) {
    $actual = @(Get-Content -LiteralPath (Join-Path $directory 'calls.txt')) -join ','
    if ($actual -cne $expected) { throw "Unexpected simulated ADB calls: $actual" }
}
function Invoke-Probe([string]$label, [switch]$CheckDevice, [switch]$Run) {
    & $target -ArtifactZip $ArtifactZip -EvidenceDirectory (Join-Path $fakeDir $label) `
        -Serial $fakeSerial -CheckDevice:$CheckDevice -Run:$Run
}

$oldPath = $env:PATH
$oldState = $env:P7_FAKE_ADB_STATE
$oldMode = $env:P7_FAKE_ADB_MODE
try {
    $env:PATH = "$fakeDir;$oldPath"
    if ((Get-Command adb.exe -CommandType Application | Select-Object -First 1).Source -ine $fakeAdb) {
        throw 'Refusing to run: fixture is not the selected adb.exe.'
    }
    $readOnly = 'get-state,abi,qemu,sdk,packages'
    $partial = (New-Item -ItemType Directory -Path (Join-Path $fakeDir 'state-partial')).FullName
    $env:P7_FAKE_ADB_STATE = $partial
    $env:P7_FAKE_ADB_MODE = 'partial'
    $preflight = Invoke-Probe 'preflight' -CheckDevice
    if (($preflight -join ' ') -notmatch '^P7_ARM_DEVICE_PREFLIGHT_OK:') { throw 'Read-only preflight failed.' }
    Assert-Trace $partial $readOnly

    $failed = $false
    try { Invoke-Probe 'partial-result' -Run | Out-Null }
    catch { $failed = $_.Exception.Message -like '*app-debug-androidTest.apk*no automatic cleanup*' }
    if (!$failed -or !(Test-Path -LiteralPath (Join-Path $partial 'first')) -or
            (Test-Path -LiteralPath (Join-Path $partial 'second'))) {
        throw 'Second APK failure did not leave the expected isolated, non-cleaned state.'
    }
    Assert-Trace $partial "$readOnly,$readOnly,install-app,install-test-failed"

    $refused = $false
    try { Invoke-Probe 'retry-conflict' -Run | Out-Null }
    catch { $refused = $_.Exception.Message -like '*QA package is already present*runbook*' }
    if (!$refused) { throw 'An automatic retry was not correctly refused after partial install.' }
    Assert-Trace $partial "$readOnly,$readOnly,install-app,install-test-failed,$readOnly"

    $success = (New-Item -ItemType Directory -Path (Join-Path $fakeDir 'state-success')).FullName
    $env:P7_FAKE_ADB_STATE = $success
    $env:P7_FAKE_ADB_MODE = 'success'
    $runResult = Invoke-Probe 'success-result' -Run
    if (($runResult -join ' ') -notmatch '^P7_ARM_FIRST_PROBES_RECORDED:') { throw 'Simulated success was not reported.' }
    $evidence = Join-Path $fakeDir 'success-result'
    $instrumentation = Get-Content -Raw -LiteralPath (Join-Path $evidence 'instrumentation.txt')
    $probes = @(Get-Content -LiteralPath (Join-Path $evidence 'probe-log.txt') | Where-Object { $_ -match '^[A-Z0-9_]+=' })
    if ($instrumentation -notmatch '(?m)^OK \(4 tests\)\s*$' -or $probes.Count -ne 5) {
        throw 'Simulated four-test/five-record artifacts do not match.'
    }
    Assert-Trace $success "$readOnly,install-app,install-test,logcat,instrument"

    $missing = (New-Item -ItemType Directory -Path (Join-Path $fakeDir 'state-missing')).FullName
    $env:P7_FAKE_ADB_STATE = $missing
    $env:P7_FAKE_ADB_MODE = 'missing'
    $rejected = $false
    try { Invoke-Probe 'missing-result' -Run | Out-Null }
    catch { $rejected = $_.Exception.Message -like '*Missing probe records: N03_BRIDGE_AND_WEBVIEW*' }
    if (!$rejected) { throw 'The fifth marker was required for simulated success.' }
    Assert-Trace $missing "$readOnly,install-app,install-test,logcat,instrument"
    Write-Output 'P7_ARM_HOST_FAKE_ADB_REHEARSAL_PASSED: simulation only; no Android device evidence.'
} catch {
    # Print only generated fixture verbs, never process arguments or redirected stderr.
    foreach ($name in @('state-partial', 'state-success', 'state-missing')) {
        $trace = Join-Path (Join-Path $fakeDir $name) 'calls.txt'
        if (Test-Path -LiteralPath $trace -PathType Leaf) {
            $verbs = @(Get-Content -LiteralPath $trace | Where-Object {
                $_ -cmatch '^(get-state|abi|qemu|sdk|packages|install-app|install-test|install-test-failed|logcat|instrument|unexpected)$'
            })
            Write-Output ("HOST_FAKE_ADB_TRACE " + $name + ': ' + ($verbs -join ','))
        }
    }
    throw
} finally {
    $env:PATH = $oldPath
    $env:P7_FAKE_ADB_STATE = $oldState
    $env:P7_FAKE_ADB_MODE = $oldMode
}
