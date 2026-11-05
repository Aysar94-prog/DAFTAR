param(
    [Parameter(Mandatory=$true)][ValidatePattern('^[a-zA-Z0-9-]+$')][string]$RunName,
    [string]$Apk='D:\Projects AI\DAFTAR\source\app\build\outputs\apk\release\app-release-unsigned.apk',
    [string]$Python='C:\Python314\python.exe'
)
$ErrorActionPreference='Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$env:JAVA_HOME="$env:USERPROFILE\scoop\apps\temurin21-jdk\current"
$env:GRADLE_USER_HOME='D:\BuildCache\gradle-user-home'
$env:ANDROID_HOME='D:\BuildCache\android-sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$apkPath=(Resolve-Path -LiteralPath $Apk).Path
$evidence=Join-Path 'D:\BuildCache\logs\daftar' "m06-security-artifact-$RunName"
if(Test-Path -LiteralPath $evidence){throw 'Evidence already exists; choose a new RunName'}
New-Item -ItemType Directory -Path $evidence | Out-Null
$analyzer=Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin\apkanalyzer.bat'
$aapt=Join-Path $env:ANDROID_HOME 'build-tools\36.0.0\aapt2.exe'
$zipalign=Join-Path $env:ANDROID_HOME 'build-tools\36.0.0\zipalign.exe'

function Invoke-EvidenceTool([string]$Executable,[string[]]$ToolArguments,[string]$OutputPath,[switch]$AllowFindings) {
    # PS5.1 maps native stderr to error records; retain the native exit code before throwing.
    $ErrorActionPreference='Continue'
    & $Executable @ToolArguments > $OutputPath 2> "$OutputPath.stderr"
    $toolExit=$LASTEXITCODE
    Set-Content -LiteralPath "$OutputPath.exitcode" -Value $toolExit
    if($toolExit-ne0-and-not$AllowFindings){throw "Tool exit $toolExit; inspect $OutputPath and stderr"}
}

# Keep the exact unsigned artifact; no signing, installation, or device changes here.
$snapshot=Join-Path $evidence 'release-unsigned.apk'
Copy-Item -LiteralPath $apkPath -Destination $snapshot
$manifest=Join-Path $evidence 'manifest.xml'
$resources=Join-Path $evidence 'resources.txt'
Invoke-EvidenceTool $analyzer @('manifest','print',$snapshot) $manifest
Invoke-EvidenceTool $aapt @('dump','resources',$snapshot) $resources
$resourceText=Get-Content -LiteralPath $resources -Raw
foreach($name in @('file_paths','data_extraction_rules')) {
    # Resource shrinking renames APK entries, so resolve by the compiled resource table.
    $pattern='resource 0x[0-9a-fA-F]+ xml/'+$name+'\s+\(\) \(file\) (res/\S+) type=XML'
    $matchesFound=[regex]::Matches($resourceText,$pattern)
    if($matchesFound.Count-ne1){throw "Expected one default compiled xml/$name resource"}
    $entry=$matchesFound[0].Groups[1].Value
    Invoke-EvidenceTool $analyzer @('resources','xml','--file',$entry,$snapshot) (Join-Path $evidence "$name.xml")
}
Invoke-EvidenceTool $zipalign @('-c','-P','16','-v','4',$snapshot) (Join-Path $evidence 'zipalign.log') -AllowFindings
$report=Join-Path $evidence 'artifact.json'
Invoke-EvidenceTool $Python @((Join-Path $PSScriptRoot 'audit-security-artifact.py'),
    '--apk',$snapshot,'--manifest',$manifest,
    '--file-paths',(Join-Path $evidence 'file_paths.xml'),
    '--backup-rules',(Join-Path $evidence 'data_extraction_rules.xml'),
    '--out',$report) (Join-Path $evidence 'audit.log') -AllowFindings
$audit=Get-Content -LiteralPath $report -Raw | ConvertFrom-Json
$zipExit=[int](Get-Content -LiteralPath (Join-Path $evidence 'zipalign.log.exitcode'))
Get-Content -LiteralPath (Join-Path $evidence 'audit.log')
if(-not$audit.passed-or$zipExit-ne0){throw "Artifact audit has findings; preserve $evidence (no .verified)"}
[ordered]@{apkSHA256=$audit.sha256;staticArtifactOnly=$true;zipalignExit=0;pythonAuditExit=0} |
    ConvertTo-Json | Set-Content -LiteralPath (Join-Path $evidence '.verified') -Encoding UTF8
