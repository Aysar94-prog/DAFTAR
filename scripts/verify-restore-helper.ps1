param([ValidateSet('daftar_api36','daftar_api26')][string]$AvdName='daftar_api36')
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$adbTool='D:\BuildCache\android-sdk\platform-tools\adb.exe'
$serial='emulator-5554'
$stem="D:\BuildCache\logs\daftar\restore-helper-$AvdName"
if((& $adbTool -s $serial shell getprop sys.boot_completed)-ne'1'){throw 'AVD not booted'}
if((& $adbTool -s $serial emu avd name)-notcontains$AvdName){throw 'Wrong AVD; never use a phone'}
$apk=Join-Path (Split-Path -Parent $PSScriptRoot) 'app\build\outputs\apk\debug\app-debug.apk'
& $adbTool -s $serial install -r $apk > "$stem-install.log" 2>&1
if($LASTEXITCODE-ne0){throw 'APK install failed'}
& $adbTool -s $serial shell am force-stop app.daftar.debug
& $adbTool -s $serial shell run-as app.daftar.debug rm -f cache/restore-helper-proof
& $adbTool -s $serial shell am start -n app.daftar.debug/app.daftar.debug.RestoreRestartProbeActivity > "$stem-start.log" 2>&1
if($LASTEXITCODE-ne0){throw 'Probe start failed'}
$deadline=(Get-Date).AddSeconds(40)
do {
    $proof=(& $adbTool -s $serial shell run-as app.daftar.debug cat cache/restore-helper-proof 2>$null)
    $newPid=(& $adbTool -s $serial shell pidof app.daftar.debug 2>$null)
    $helperPid=(& $adbTool -s $serial shell pidof app.daftar.debug:restore_restart 2>$null)
    if($proof-and$newPid-and[int]$proof-ne[int]$newPid-and!$helperPid){break}
    if((Get-Date)-gt$deadline){throw "Automatic restart timeout; proof=$proof main=$newPid helper=$helperPid"}
    Start-Sleep -Milliseconds 500
}while($true)
do {
    $activities=(& $adbTool -s $serial shell dumpsys activity activities)-join"`n"
    if($activities-match'(?m)(mResumedActivity|topResumedActivity).*app\.daftar\.debug/app\.daftar\.MainActivity'){break}
    if((Get-Date)-gt$deadline){throw 'Fresh main process exists but MainActivity was not resumed'}
    Start-Sleep -Milliseconds 500
}while($true)
$activities | Set-Content "$stem-activities.log"
& $adbTool -s $serial logcat -d -v threadtime -s ActivityManager ActivityTaskManager AndroidRuntime > "$stem-system.log"
[ordered]@{avd=$AvdName;oldPid=[int]$proof;newPid=[int]$newPid;helperExited=$true;
    automatic=$true;hostColdStart=$false;instrumentationAttached=$false;
    scope='ordinary private restart helper and foreground MainActivity relaunch; no data restore in this probe'} |
    ConvertTo-Json | Set-Content "$stem.verified"
Write-Output "PASS automatic helper restart: $proof -> $newPid; MainActivity resumed; no host cold start"
