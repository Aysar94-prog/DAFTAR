param(
    [Parameter(Mandatory=$true)][string]$Serial,
    [Parameter(Mandatory=$true)][ValidateSet('Capture','Import','Retained','Large')][string]$Mode,
    [Parameter(Mandatory=$true)][ValidatePattern('^[a-zA-Z0-9-]+$')][string]$RunName,
    [string]$InputBackup
)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
Set-Location (Split-Path -Parent $PSScriptRoot)
$env:ANDROID_SERIAL=$Serial
$env:ANDROID_HOME='D:\BuildCache\android-sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$adbTool=Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$stem="D:\BuildCache\logs\daftar\t04-$RunName"
if(Test-Path "$stem.log"){throw 'Choose a new RunName; preserve all attempts'}
$apk=Join-Path $PWD 'core\data\build\outputs\apk\androidTest\debug\data-debug-androidTest.apk'
if(!(Test-Path $apk)){throw 'Assemble :core:data:assembleDebugAndroidTest first'}
if((& $adbTool -s $Serial get-state)-ne'device'){throw 'Requested serial is not connected'}
Write-Warning "Target ${Serial}: installing/running isolated app.daftar.data.test only; synthetic files are deleted by test cleanup. No app.daftar.debug clearing or emulator wipe. Full app UI runner separately clears debug data."
$deviceRoot='/sdcard/Android/data/app.daftar.data.test/files'
& $adbTool -s $Serial install -r $apk > "$stem-install.log" 2>&1
$installExit=$LASTEXITCODE
Set-Content "$stem-install.log.exitcode" $installExit
if($installExit-ne0){throw "Test APK install failed: $stem-install.log"}
$arguments=@()
switch($Mode) {
    'Capture' {$arguments=@('-e','captureV1Fixture','true')}
    'Import' {
        if(!$InputBackup-or!(Test-Path -LiteralPath $InputBackup)){throw 'Import requires an existing InputBackup'}
        & $adbTool -s $Serial shell mkdir -p $deviceRoot
        if($LASTEXITCODE-ne0){throw 'Cannot create isolated test exchange directory'}
        & $adbTool -s $Serial push $InputBackup "$deviceRoot/incoming-v1.daftar" > "$stem-push.log" 2>&1
        if($LASTEXITCODE-ne0){throw 'Cannot push input backup'}
        $arguments=@('-e','importV1Fixture','true')
    }
    'Large' {$arguments=@('-e','measureLargeRestore','true')}
}
$metadata=[ordered]@{serial=$Serial;mode=$Mode;apkSHA256=(Get-FileHash $apk -Algorithm SHA256).Hash;
    model=((& $adbTool -s $Serial shell getprop ro.product.model)-join'');
    sdk=((& $adbTool -s $Serial shell getprop ro.build.version.sdk)-join'');
    scope='Supplementary data-layer probe, not full app/UI gate';started=(Get-Date -Format o)}
if($InputBackup){$metadata.inputSHA256=(Get-FileHash -LiteralPath $InputBackup -Algorithm SHA256).Hash}
$metadata|ConvertTo-Json|Set-Content "$stem-metadata.json" -Encoding UTF8
& $adbTool -s $Serial shell am instrument -w -r -e class 'app.daftar.data.backup.RestoreTableLoaderTest#retainedV1FixtureRestoresWithFreshDeviceKeys' @arguments app.daftar.data.test/androidx.test.runner.AndroidJUnitRunner > "$stem.log" 2>&1
$runnerExit=$LASTEXITCODE
Set-Content "$stem.log.exitcode" $runnerExit
if($Mode-eq'Large') {
    & $adbTool -s $Serial pull "$deviceRoot/large-restore-measurement.json" "$stem-measurement.json" > "$stem-pull.log" 2>&1
    Set-Content "$stem-pull.log.exitcode" $LASTEXITCODE
}
$result=Get-Content "$stem.log" -Raw
if($runnerExit-ne0-or$result-notmatch'OK \(1 test\)'-or$result-match'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed') {
    throw "Probe failed/incomplete; inspect $stem.log (adb exit alone is not proof)"
}
if($Mode-eq'Capture') {
    & $adbTool -s $Serial pull "$deviceRoot/retained-v1.daftar" "$stem.daftar" > "$stem-pull.log" 2>&1
    if($LASTEXITCODE-ne0){throw 'Capture pull failed'}
    (Get-FileHash "$stem.daftar" -Algorithm SHA256).Hash|Set-Content "$stem.sha256"
}
if($Mode-eq'Large') {
    if(!(Test-Path "$stem-measurement.json")){throw 'Measurement report missing'}
    $measurement=Get-Content "$stem-measurement.json" -Raw|ConvertFrom-Json
    if($measurement.status-ne'passed'){throw 'Measurement did not pass'}
}
$metadata.finished=Get-Date -Format o
$metadata.runnerExit=$runnerExit
$metadata.tests=1
$metadata|ConvertTo-Json|Set-Content "$stem.probe-verified.json" -Encoding UTF8
Write-Output "PASS $Mode on $Serial, 1/1; supplementary proof: $stem.probe-verified.json"
