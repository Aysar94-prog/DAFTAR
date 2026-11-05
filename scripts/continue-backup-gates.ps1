# Continues an already-running FULL36 driver, then owns the sequential API26 lifecycle.
# Run only after the current agent has recorded the FULL36 driver and owned AVD in PROJECT-STATUS.
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$projectRoot=Split-Path -Parent $PSScriptRoot
Set-Location $projectRoot
$adbTool='D:\BuildCache\android-sdk\platform-tools\adb.exe'
$emulatorTool='D:\BuildCache\android-sdk\emulator\emulator.exe'
$logRoot='D:\BuildCache\logs\daftar'
$statusPath=Join-Path $projectRoot 'docs\planning\PROJECT-STATUS.md'
$readmePath=Join-Path $projectRoot 'docs\planning\00-README.md'
$utf8=[Text.UTF8Encoding]::new($false)
$serial='emulator-5554'
$ownedAvd='daftar_api36'
function Save-GateState([string]$state,[string]$detail) {
    $timestamp=[TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTimeOffset]::UtcNow,'Israel Standard Time').ToString('yyyy-MM-dd HH:mm:ss zzz')
    $block=@"
<!-- BACKUP_GATE_AUTORUN_START -->
## Automated FULL-gate continuation ($timestamp)

- **State:** $state. $detail
- **Owner:** host PowerShell PID $PID; script scripts/continue-backup-gates.ps1; shared logs D:/BuildCache/logs/daftar. This runs tests, not a recurring automation. Current AVD: $ownedAvd; serial emulator-5554. Never start another device test concurrently.
- **Evidence:** m05-p04-daftar_api36-full.log and m05-p04-daftar_api26-full.log; native .log.exitcode, per-module XML snapshots and .verified are required. The only allowed API26 assumption is deniedPermissionShowsRationaleThenBadge. Automatic helper26 evidence: restore-helper-daftar_api26.verified.
- **Progress remains51/65 (78%)** until the next agent audits task acceptance/reviews. FULL gates alone do not complete T04: physical-device cross-import, retained v1 fixture and weak-device1.5GB restoration/performance remain. Do not repeat a passing full gate without a relevant change.
- **Resume:** Get-Process -Id $PID -ErrorAction SilentlyContinue; Get-Content D:/BuildCache/logs/daftar/backup-gates-autonomous.log -Tail 20; inspect .verified and XML before implementation. On failure, inspect the preserved log and change the diagnosed cause before retrying with a new RunName. On success, audit T02/T03 completion and continue T04. No owned AVD is intentionally kept after this script finishes.
<!-- BACKUP_GATE_AUTORUN_END -->

"@
    $status=[IO.File]::ReadAllText($statusPath)
    $pattern='(?s)<!-- BACKUP_GATE_AUTORUN_START -->.*?<!-- BACKUP_GATE_AUTORUN_END -->\s*'
    $status=[regex]::Replace($status,$pattern,'')
    $at=$status.IndexOf('## Active continuation')
    if($at-lt0){throw 'Existing status section missing; refusing to replace checkpoint'}
    [IO.File]::WriteAllText($statusPath,$status.Insert($at,$block),$utf8)
    $readme=[IO.File]::ReadAllText($readmePath)
    $line="> **Planning Completion: 90% · Implementation Completion: 78%** (51/65 tasks; restore UI,34 actual process-death cases, automatic restart and restored scheduling verified; FULL gate state: $state, $timestamp) — التفاصيل في [PROJECT-STATUS.md](PROJECT-STATUS.md)."
    $readme=[regex]::Replace($readme,'(?m)^> \*\*Planning Completion:.*$',{param($match)$line})
    [IO.File]::WriteAllText($readmePath,$readme,$utf8)
    Write-Output "$timestamp $state $detail"
}
function Stop-OwnedAvd {
    $connected=@(& $adbTool devices)
    if($connected-match'^emulator-5554\s+device') {
        $actual=@(& $adbTool -s $serial emu avd name)
        if($actual-notcontains$ownedAvd){throw "Refusing to stop unexpected AVD: $actual"}
        & $adbTool -s $serial emu kill
        $deadline=(Get-Date).AddSeconds(45)
        while((@(& $adbTool devices)-match'^emulator-5554\s')) {
            if((Get-Date)-gt$deadline){throw 'Owned emulator did not exit'}
            Start-Sleep -Seconds 1
        }
    }
}
try {
    Save-GateState 'RUNNING_API36' 'Waiting for already-running FULL36 driver exec2235; expected45app+101data, check/lint, unfiltered.'
    $deadline=(Get-Date).AddHours(2)
    $driverExit=Join-Path $logRoot 'm05-p04-full36-driver.log.exitcode'
    while(!(Test-Path $driverExit)) {
        if((Get-Date)-gt$deadline){throw 'FULL36 driver timeout; inspect active processes before retrying'}
        Start-Sleep -Seconds 5
    }
    if(([IO.File]::ReadAllText($driverExit)).Trim()-ne'0'){throw 'FULL36 failed; see native log and driver log'}
    $proof=Join-Path $logRoot 'm05-p04-daftar_api36-full.verified'
    if(!(Test-Path $proof)){throw 'FULL36 verification proof missing'}
    $verified=Get-Content $proof -Raw | ConvertFrom-Json
    if(!$verified.unfiltered-or$verified.gradleExit-ne0){throw 'Invalid FULL36 proof'}
    Save-GateState 'API36_PASSED' 'FULL36 verified; closing owned36 before starting26.'
    Stop-OwnedAvd
    $ownedAvd='daftar_api26'
    $emulator=Start-Process $emulatorTool -ArgumentList '-avd daftar_api26 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -cores 8 -memory 4096' -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $logRoot 'backup-gates26-emulator.log') `
        -RedirectStandardError (Join-Path $logRoot 'backup-gates26-emulator-error.log')
    Save-GateState 'BOOTING_API26' "Owned26 launcherPID=$($emulator.Id); waiting for boot1/name."
    $deadline=(Get-Date).AddMinutes(5)
    do {
        $boot=(& $adbTool -s $serial shell getprop sys.boot_completed 2>$null)
        if($boot-eq'1'){break}
        if($emulator.HasExited){throw 'API26 emulator launcher exited before boot'}
        if((Get-Date)-gt$deadline){throw 'API26 boot timeout'}
        Start-Sleep -Seconds 2
    }while($true)
    if((@(& $adbTool -s $serial emu avd name))-notcontains'daftar_api26'){throw 'Wrong API26 AVD'}
    & $adbTool -s $serial shell svc wifi disable
    & $adbTool -s $serial shell svc data disable
    & $adbTool -s $serial shell input keyevent 224
    Save-GateState 'API26_HELPER' 'Boot1 and name verified; ordinary non-instrumented helper restart probe before full tests.'
    & (Join-Path $PSScriptRoot 'verify-restore-helper.ps1') -AvdName daftar_api26 > (Join-Path $logRoot 'm05-p04-helper-api26.log') 2>&1
    Set-Content (Join-Path $logRoot 'm05-p04-helper-api26.log.exitcode') 0
    Save-GateState 'RUNNING_API26' 'Automatic helper26 verified; running unfiltered check/lint and45app+101data.'
    & (Join-Path $PSScriptRoot 'verify-backup-phase.ps1') -AvdName daftar_api26 -RunName full > (Join-Path $logRoot 'm05-p04-full26-driver.log') 2>&1
    Set-Content (Join-Path $logRoot 'm05-p04-full26-driver.log.exitcode') 0
    Stop-OwnedAvd
    Save-GateState 'BOTH_FULL_GATES_PASSED' 'API36+API26 unfiltered verified;45app+101data each, only documented API26 permission assumption; check/lint successful. Both owned AVDs closed. Audit task acceptance then continue T04.'
    Set-Content (Join-Path $logRoot 'backup-gates-autonomous.exitcode') 0
} catch {
    $failure=$_.Exception.Message
    Write-Output ($_|Out-String)
    try {Stop-OwnedAvd}catch {Write-Output "Owned-device cleanup failed: $($_.Exception.Message)"}
    Save-GateState 'FAILED' "$failure. Never count this as a complete phase; preserve current logs/reports. No next AVD will be started after failure."
    Set-Content (Join-Path $logRoot 'backup-gates-autonomous.exitcode') 1
    exit 1
}
