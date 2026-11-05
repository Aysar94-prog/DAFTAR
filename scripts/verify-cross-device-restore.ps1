param(
    [Parameter(Mandatory=$true)][string]$Serial,
    [Parameter(Mandatory=$true)][ValidateSet('Capture','Activate','Reexport')][string]$Stage,
    [Parameter(Mandatory=$true)][ValidatePattern('^[a-zA-Z0-9-]+$')][string]$RunName,
    [string]$InputBackup,
    [string]$InputProof
)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
Set-Location (Split-Path -Parent $PSScriptRoot)
$env:ANDROID_HOME='D:\BuildCache\android-sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:ANDROID_SERIAL=$Serial
$adbTool=Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$stem="D:\BuildCache\logs\daftar\t04-cross-$RunName"
$runner='app.daftar.debug.test/androidx.test.runner.AndroidJUnitRunner'
$test='app.daftar.work.RestoreFlowTest'
$deviceRoot='/sdcard/Android/data/app.daftar.debug/files'
function Assert-TargetAwake([string]$label) {
    & $adbTool -s $Serial shell input keyevent 224
    & $adbTool -s $Serial shell wm dismiss-keyguard
    & $adbTool -s $Serial shell dumpsys activity activities > "$stem-$label-activity.txt"
    & $adbTool -s $Serial shell dumpsys window policy > "$stem-$label-policy.txt"
    $activity=Get-Content "$stem-$label-activity.txt" -Raw
    $policy=Get-Content "$stem-$label-policy.txt" -Raw
    if($activity-match'(?m)^\s*(mKeyguardShowing|isKeyguardShowing)=true'-or$policy-match'(?m)^\s*showing=true') {
        throw 'System keyguard is showing; unlock physical target or diagnose owned emulator before retry. No UI test was started.'
    }
}
if(Test-Path "$stem-metadata.json"){throw 'Choose a new unique RunName; preserve prior attempts'}
if((& $adbTool -s $Serial get-state)-ne'device'){throw 'Requested serial is not connected'}
if($Serial-like'emulator-*') {
    if((& $adbTool -s $Serial emu avd name)-notcontains'daftar_api36'){throw 'Only owned daftar_api36 may run this host probe'}
    if((& $adbTool -s $Serial shell getprop sys.boot_completed)-ne'1'){throw 'AVD not booted'}
}
if($Stage-eq'Activate') {
    foreach($inputPath in @($InputBackup,$InputProof)) {
        if(!$inputPath-or!(Test-Path -LiteralPath $inputPath)){throw 'Activate requires InputBackup and InputProof from a successful capture'}
    }
}
$apk='app\build\outputs\apk\debug\app-debug.apk'
$testApk='app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk'
foreach($path in @($apk,$testApk)){if(!(Test-Path $path)){throw 'Assemble app debug + androidTest APKs first'}}
$metadata=[ordered]@{serial=$Serial;stage=$Stage;started=(Get-Date -Format o);
    appSHA256=(Get-FileHash $apk -Algorithm SHA256).Hash;testSHA256=(Get-FileHash $testApk -Algorithm SHA256).Hash;
    model=((& $adbTool -s $Serial shell getprop ro.product.model)-join'');
    sdk=((& $adbTool -s $Serial shell getprop ro.build.version.sdk)-join'')}
if($InputBackup){$metadata.inputSHA256=(Get-FileHash -LiteralPath $InputBackup -Algorithm SHA256).Hash}
$metadata|ConvertTo-Json|Set-Content "$stem-metadata.json" -Encoding UTF8
if($Stage-ne'Reexport'){Write-Warning "Clearing Daftar DEBUG app data on exact target $Serial before synthetic $Stage probe."}
foreach($path in @($apk,$testApk)) {
    $name=[IO.Path]::GetFileName($path)
    & $adbTool -s $Serial install -r $path > "$stem-install-$name.log" 2>&1
    $installExit=$LASTEXITCODE
    Set-Content "$stem-install-$name.log.exitcode" $installExit
    if($installExit-ne0){throw "Install failed: $name"}
}
if($Stage-ne'Reexport') {
    & $adbTool -s $Serial shell pm clear app.daftar.debug > "$stem-clear.log" 2>&1
    $clearExit=$LASTEXITCODE
    Set-Content "$stem-clear.log.exitcode" $clearExit
    if($clearExit-ne0-or(Get-Content "$stem-clear.log" -Raw)-notmatch'Success'){throw 'Debug data reset failed'}
}
if($Stage-eq'Activate') {
    & $adbTool -s $Serial shell mkdir -p $deviceRoot
    if($LASTEXITCODE-ne0){throw 'Cannot create app test exchange directory'}
    & $adbTool -s $Serial push $InputBackup "$deviceRoot/incoming.daftar" > "$stem-input-push.log" 2>&1
    if($LASTEXITCODE-ne0){throw 'Input backup push failed'}
    & $adbTool -s $Serial push $InputProof "$deviceRoot/incoming-proof.json" > "$stem-proof-push.log" 2>&1
    if($LASTEXITCODE-ne0){throw 'Input proof push failed'}
}
$stageName=$Stage.ToLowerInvariant()
Assert-TargetAwake $stageName
& $adbTool -s $Serial shell am instrument -w -r -e clearPackageData false -e class $test -e cross_restore_stage $stageName $runner > "$stem-$stageName.log" 2>&1
$stageExit=$LASTEXITCODE
Set-Content "$stem-$stageName.log.exitcode" $stageExit
$stageOutput=Get-Content "$stem-$stageName.log" -Raw
if($Stage-eq'Activate') {
    # The commit deliberately kills its instrumentation. This stage is never counted as a pass.
    if($stageOutput-notmatch'(?i)process crashed|instrumentation_failed|process crash'){throw 'Commit did not reach intentional process termination; inspect stage log'}
    & $adbTool -s $Serial shell run-as app.daftar.debug cat cache/cross-target-proof.json > "$stem-old-process-proof.json"
    if($LASTEXITCODE-ne0){throw 'Commit proof missing'}
    $oldProof=Get-Content "$stem-old-process-proof.json" -Raw|ConvertFrom-Json
    $metadata.oldPid=$oldProof.oldPid
    $metadata.hostColdStart=$false
    if(!(& $adbTool -s $Serial shell pidof app.daftar.debug 2>$null)) {
        & $adbTool -s $Serial shell am start -n app.daftar.debug/app.daftar.MainActivity > "$stem-cold-start.log" 2>&1
        if($LASTEXITCODE-ne0){throw 'Host cold start failed'}
        $metadata.hostColdStart=$true
    }
    $deadline=(Get-Date).AddSeconds(60)
    do {
        $newPidText=(& $adbTool -s $Serial shell pidof app.daftar.debug 2>$null)
        & $adbTool -s $Serial shell run-as app.daftar.debug test -e no_backup/restore/RESTORE_COMMITTING
        $pending=$LASTEXITCODE-eq0
        if($newPidText-and[int]$newPidText-ne[int]$oldProof.oldPid-and!$pending){break}
        if((Get-Date)-gt$deadline){throw 'Fresh process did not finish pending recovery'}
        Start-Sleep -Seconds 1
    }while($true)
    Assert-TargetAwake 'verify'
    & $adbTool -s $Serial shell am instrument -w -r -e clearPackageData false -e class $test -e cross_restore_stage verify $runner > "$stem-verify.log" 2>&1
    $verifyExit=$LASTEXITCODE
    Set-Content "$stem-verify.log.exitcode" $verifyExit
    $verification=Get-Content "$stem-verify.log" -Raw
    if($verifyExit-ne0-or$verification-notmatch'OK \(1 test\)'-or$verification-match'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed') {
        throw 'Independent fresh-process verification failed; inspect verify log'
    }
    & $adbTool -s $Serial pull "$deviceRoot/verification.json" "$stem-verification.json" > "$stem-pull.log" 2>&1
    if($LASTEXITCODE-ne0){throw 'Fresh-process report pull failed'}
    $report=Get-Content "$stem-verification.json" -Raw|ConvertFrom-Json
    if($report.status-ne'passed'-or$report.documentsVerified-ne200-or!$report.allTableDigests-or!$report.pdfUiOpened){throw 'Verification report incomplete'}
    $metadata.newPid=$report.newPid
    $metadata.assertions='all27 table row digests,200 attachment hashes,financial totals/balances,new DB key and target PIN,PDF renderer+document UI,restored cheque OCR,marker/candidate cleanup'
    $metadata.limitation='Instrumentation kills helper; host cold start may be required. Normal automatic helper launch is measured separately.'
}else {
    if($stageExit-ne0-or$stageOutput-notmatch'OK \(1 test\)'-or$stageOutput-match'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed'){throw 'Capture/reexport assertions failed'}
    foreach($pair in @(@('outbound.daftar',"$stem.daftar"),@('outbound-proof.json',"$stem-proof.json"))) {
        & $adbTool -s $Serial pull "$deviceRoot/$($pair[0])" $pair[1] > "$stem-pull-$($pair[0]).log" 2>&1
        if($LASTEXITCODE-ne0){throw "Capture pull failed: $($pair[0])"}
    }
    $metadata.outputSHA256=(Get-FileHash "$stem.daftar" -Algorithm SHA256).Hash
}
$metadata.finished=Get-Date -Format o
$metadata.verificationTests=1
$metadata.scope='Supplementary cross-device app UI/activation proof, not full unfiltered emulator gate'
$metadata|ConvertTo-Json -Depth 5|Set-Content "$stem.verified" -Encoding UTF8
Write-Output "PASS $Stage on $Serial; proof $stem.verified"
