param([ValidateSet('daftar_api36','daftar_api26')][string]$AvdName='daftar_api36')
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$adbTool='D:\BuildCache\android-sdk\platform-tools\adb.exe'
$serial='emulator-5554'
$probePackage='app.daftar.data.test'
$component="$probePackage/app.daftar.data.backup.RestoreDeathProbeActivity"
$stem="D:\BuildCache\logs\daftar\restore-death-$AvdName"
if((& $adbTool -s $serial shell getprop sys.boot_completed)-ne'1'){throw 'AVD not booted'}
if((& $adbTool -s $serial emu avd name)-notcontains$AvdName){throw 'Wrong target; never use a phone'}
$apk=Join-Path (Split-Path -Parent $PSScriptRoot) 'core\data\build\outputs\apk\androidTest\debug\data-debug-androidTest.apk'
& $adbTool -s $serial install -r $apk > "$stem-install.log" 2>&1
if($LASTEXITCODE-ne0){throw 'Test APK install failed'}
function Invoke-ProbeStage([string]$stage,[string]$point,[bool]$old,[string]$expected,[int]$index) {
    & $adbTool -s $serial shell am force-stop $probePackage
    if($LASTEXITCODE-ne0){throw 'Probe force-stop failed'}
    & $adbTool -s $serial shell run-as $probePackage rm -f files/restore-death-result
    & $adbTool -s $serial shell am start -n $component --es stage $stage --es point $point --ez old "$old" > "$stem-$index-$stage-start.log" 2>&1
    if($LASTEXITCODE-ne0){throw "Probe start failed: $stage"}
    $deadline=(Get-Date).AddSeconds(45)
    do {
        $result=(& $adbTool -s $serial shell run-as $probePackage cat files/restore-death-result 2>$null)-join"`n"
        if($result.StartsWith('FAIL')){throw $result}
        if($result.StartsWith($expected)) {
            if($result-notmatch'pid=(\d+)$'){throw 'Probe PID missing'}
            $stagePid=[int]$Matches[1]
            if($expected.StartsWith('KILLED')) {
                do {
                    $running=(& $adbTool -s $serial shell pidof "${probePackage}:restore_probe" 2>$null)
                    if(!$running){break}
                    if((Get-Date)-gt$deadline){throw 'Reported SIGKILL did not terminate process'}
                    Start-Sleep -Milliseconds 100
                } while($true)
            }
            $result | Set-Content "$stem-$index-$stage.result"
            return $stagePid
        }
        if((Get-Date)-gt$deadline){throw "Timeout: $stage $point old=$old; last=$result"}
        Start-Sleep -Milliseconds 250
    } while($true)
}
$points=@('restore.commit.before_marker','restore.commit.marked','restore.commit.sidecar-wal','restore.commit.sidecar-shm','restore.commit.sidecar-journal')
foreach($slot in @('database','databaseKey','attachments','attachmentKey')) {
    $points+="restore.commit.$slot.old_moved"; $points+="restore.commit.$slot.new_moved"
}
$points+=@('restore.commit.files_applied','restore.commit.settings_applied','restore.commit.completion_written','restore.commit.marker_removed')
$verified=@()
try {
    foreach($old in @($true,$false)) {foreach($point in $points) {
        $index=$verified.Count+1
        $seedDies=$point-in@('restore.commit.before_marker','restore.commit.marked')
        $seedPid=Invoke-ProbeStage 'seed' $point $old $(if($seedDies){"KILLED $point"}else{'SEEDED'}) $index
        $crashPid=if($seedDies){$seedPid}else{Invoke-ProbeStage 'crash' $point $old "KILLED $point" $index}
        $verifyPid=Invoke-ProbeStage 'verify' $point $old "PASS $point old=$($old.ToString().ToLowerInvariant())" $index
        if($verifyPid-eq$crashPid-or(!$seedDies-and$seedPid-eq$crashPid)){throw 'Process was reused'}
        $verified+=[ordered]@{point=$point;previousTargets=$old;seedPid=$seedPid;killedPid=$crashPid;verifiedPid=$verifyPid}
        $verified | ConvertTo-Json -Depth 4 | Set-Content "$stem-progress.json"
        Write-Output "PASS $index/34 $point old=$old killed=$crashPid verified=$verifyPid"
    }}
    if($verified.Count-ne34){throw "Unexpected case count: $($verified.Count)"}
    [ordered]@{avd=$AvdName;cases=34;actualSigKills=34;points=17;oldTargets='present and absent';
        assertions='fresh PID; SQLCipher/wrapped key reopen; exact movement amount; attachment decryption/digest with restored wrapped key; settings; no old sidecars; marker/UUID cleanup; idempotence';
        scope='test APK private targets; not app UI/worker integration; not power loss or full phase gate';results=$verified} |
        ConvertTo-Json -Depth 5 | Set-Content "$stem.verified"
} finally {
    & $adbTool -s $serial shell am force-stop $probePackage
}
