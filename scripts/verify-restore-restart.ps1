param([ValidateSet('daftar_api36','daftar_api26')][string]$AvdName='daftar_api36')
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$env:ANDROID_HOME='D:\BuildCache\android-sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$adbTool=Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$serial='emulator-5554'
$projectRoot=Split-Path -Parent $PSScriptRoot
$logRoot='D:\BuildCache\logs\daftar'
$stem=Join-Path $logRoot "restore-real-restart-$AvdName"
New-Item -ItemType Directory -Path $logRoot -Force | Out-Null
if((& $adbTool -s $serial shell getprop sys.boot_completed)-ne'1'){throw 'Emulator is not booted'}
if((& $adbTool -s $serial emu avd name)-notcontains$AvdName){throw 'Wrong AVD; never run this probe on a phone'}
foreach($apk in @('app\build\outputs\apk\debug\app-debug.apk','app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk')) {
    & $adbTool -s $serial install -r (Join-Path $projectRoot $apk) > "$stem-install-$([IO.Path]::GetFileName($apk)).log" 2>&1
    if($LASTEXITCODE-ne0){throw "Install failed: $apk"}
}
# Only the owned debug app on the checked AVD is cleared; no phone or shared caches are touched.
& $adbTool -s $serial shell pm clear app.daftar.debug > "$stem-clear.log" 2>&1
if($LASTEXITCODE-ne0){throw 'Debug fixture reset failed'}
$runner='app.daftar.debug.test/androidx.test.runner.AndroidJUnitRunner'
$test='app.daftar.work.RestoreFlowTest'
& $adbTool -s $serial shell am instrument -w -r -e clearPackageData false -e class $test -e exercise_restore_restart true $runner > "$stem-old-process.log" 2>&1
$oldExit=$LASTEXITCODE
Set-Content "$stem-old-process.log.exitcode" $oldExit
# This stage intentionally terminates its instrumentation process. It is NOT reported as a passing
# connected test; only the independent fresh-process verification below can establish success.
$oldOutput=[IO.File]::ReadAllText("$stem-old-process.log")
if($oldOutput-notmatch'(?i)(process crashed|instrumentation_failed|process crash)'){throw 'Expected intentional old-process termination; inspect log'}
$proof=@(& $adbTool -s $serial shell run-as app.daftar.debug cat cache/restore-restart-proof)
if($LASTEXITCODE-ne0-or$proof.Count-lt3){throw 'Restart proof missing: commit was not reached'}
$oldPid=[int]$proof[0]
# Android finishes a crashed instrumentation by force-stopping the whole package, including our
# private helper (ActivityManager evidence). Explicit cold launch tests redo after that forced stop;
# this probe cannot measure the helper's automatic relaunch under a normal, uninstrumented app.
$hostColdStart=$false
if(!(& $adbTool -s $serial shell pidof app.daftar.debug 2>$null)) {
    & $adbTool -s $serial shell am start -n app.daftar.debug/app.daftar.MainActivity > "$stem-cold-start.log" 2>&1
    if($LASTEXITCODE-ne0){throw 'Cold start failed'}
    $hostColdStart=$true
}
$deadline=(Get-Date).AddSeconds(45)
do {
    $newPidText=(& $adbTool -s $serial shell pidof app.daftar.debug 2>$null)
    & $adbTool -s $serial shell run-as app.daftar.debug test -e no_backup/restore/RESTORE_COMMITTING
    $pending=$LASTEXITCODE-eq0
    if($newPidText-and[int]$newPidText-ne$oldPid-and!$pending){break}
    if((Get-Date)-gt$deadline){throw 'Fresh main process did not finish restore recovery'}
    Start-Sleep -Seconds 1
}while($true)
& $adbTool -s $serial shell am instrument -w -r -e clearPackageData false -e class $test -e verify_restore_restart true $runner > "$stem-new-process.log" 2>&1
$verifyExit=$LASTEXITCODE
Set-Content "$stem-new-process.log.exitcode" $verifyExit
$verification=[IO.File]::ReadAllText("$stem-new-process.log")
if($verifyExit-ne0-or$verification-notmatch'OK \(1 test\)'-or$verification-match'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed'){
    throw 'Fresh-process assertions failed; inspect new-process log'
}
[ordered]@{avd=$AvdName;oldPid=$oldPid;newMainPid=[int]$newPidText;freshVerification='1 test passed';
    hostColdStart=$hostColdStart;limitation='Instrumentation force-stops the helper; automatic relaunch is measured separately by verify-restore-helper.ps1';
    assertions='PIN retained, wrapped DB key changed, restored balance exact, exported reminder preferences restored, both coordinators reconcile, periodic workers present, marker/candidate cleaned';
    oldRunner='intentionally terminated by private restart activity; not a passing connected test'} |
    ConvertTo-Json | Set-Content "$stem.verified"
Write-Output "Real restore restart verified on $AvdName; old PID $oldPid; new main PID $newPidText; independent verification1/1"
