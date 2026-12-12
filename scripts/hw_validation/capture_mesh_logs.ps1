param(
    [string]$Label = "hw-run",
    [int]$DurationSec = 120,
    [string[]]$Serials = @(),
    [string]$Package = "com.nexussupport.app",
    [string]$OutDir = "docs/evidence/hw_runs",
    [switch]$DryRun,
    [switch]$Help
)

if ($Help) {
    Write-Output "Usage:"
    Write-Output "  .\scripts\hw_validation\capture_mesh_logs.ps1 [-Label two-device] [-DurationSec 120] [-Serials A,B] [-DryRun]"
    exit 0
}

$ts = (Get-Date).ToUniversalTime().ToString("yyyyMMddTHHmmssZ")
$runDir = Join-Path $OutDir "${ts}_${Label}"

if ($DryRun) {
    Write-Output "[dry-run] Would capture ADB logs into: $runDir"
    Write-Output "[dry-run] Duration=${DurationSec}s Package=${Package}"
    exit 0
}

if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
    Write-Error "'adb' not found on PATH. Install Android platform-tools and enable USB Debugging on devices."
    exit 2
}

if ($Serials.Count -eq 0) {
    $Serials = @(adb devices | Select-Object -Skip 1 | ForEach-Object {
        $parts = ($_ -split "\s+")
        if ($parts.Length -ge 2 -and $parts[1] -eq "device") { $parts[0] }
    })
}

if ($Serials.Count -eq 0) {
    Write-Error "0 authorized ADB devices detected. Connect 2+ phones (or pass -Serials) and retry."
    exit 2
}

New-Item -ItemType Directory -Force -Path $runDir | Out-Null
Write-Host "Capturing hardware validation logs for $($Serials.Count) device(s) -> $runDir (${DurationSec}s)"

$procs = @()
foreach ($s in $Serials) {
    $safe = $s -replace '[^A-Za-z0-9._-]', '_'
    $devDir = Join-Path $runDir $safe
    New-Item -ItemType Directory -Force -Path $devDir | Out-Null
    adb -s $s shell getprop ro.product.model | Out-File -Encoding utf8 (Join-Path $devDir "device_info.txt")
    adb -s $s shell getprop ro.build.version.release | Out-File -Append -Encoding utf8 (Join-Path $devDir "device_info.txt")
    adb -s $s logcat -c
    $logPath = Join-Path $devDir "logcat_mesh.log"
    $proc = Start-Process -FilePath "adb" -ArgumentList @("-s", $s, "logcat", "-v", "threadtime", "-s", "NexusMesh:*", "AndroidRuntime:E", "WM-WorkerWrapper:I", "System.err:W") -RedirectStandardOutput $logPath -NoNewWindow -PassThru
    $procs += $proc
}

Start-Sleep -Seconds $DurationSec

foreach ($p in $procs) {
    if (-not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue }
}

foreach ($s in $Serials) {
    $safe = $s -replace '[^A-Za-z0-9._-]', '_'
    $devDir = Join-Path $runDir $safe
    adb -s $s shell dumpsys meminfo $Package | Out-File -Encoding utf8 (Join-Path $devDir "meminfo.txt")
    adb -s $s shell dumpsys battery | Out-File -Encoding utf8 (Join-Path $devDir "battery.txt")
}

@"
# Hardware Validation Run Summary ($ts - $Label)

- **Verdict:** ``PENDING OWNER REVIEW (DO NOT AUTO-PASS)``
- **Connected Serials:** $($Serials -join ", ")
- **Package:** ``$Package``
- **Capture Duration:** ``${DurationSec}s``
"@ | Out-File -Encoding utf8 (Join-Path $runDir "RUN_SUMMARY.md")

Write-Host "Capture complete: $(Join-Path $runDir 'RUN_SUMMARY.md')"
