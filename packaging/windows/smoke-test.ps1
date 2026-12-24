# Runs the packaged Windows app the way issues #5, #7 and #8 describe, on the build machine.
# Usage: pwsh packaging/windows/smoke-test.ps1 <app folder>, the folder that holds RelayPony.exe.
# It points this user's Downloads folder at a temporary place, so run it on CI or in a VM only.
param([Parameter(Mandatory)][string]$App)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$App = (Resolve-Path $App).Path
$cli = Join-Path $App 'relaypony-cli.exe'
$gui = Join-Path $App 'RelayPony.exe'
$work = Join-Path ([IO.Path]::GetTempPath()) "relaypony-smoke-$PID"
New-Item -ItemType Directory $work | Out-Null
$env:APPDATA = Join-Path $work 'appdata'
New-Item -ItemType Directory $env:APPDATA | Out-Null
$script:failed = 0

function Check($name, $ok, $detail = '') {
  if ($ok) { Write-Host "ok    $name" } else { Write-Host "FAIL  $name  $detail"; $script:failed++ }
}
function Run([string[]]$arguments) {
  $out = & $cli @arguments 2>&1 | Out-String
  [pscustomobject]@{ Code = $LASTEXITCODE; Text = $out }
}
function Subsystem($exe) {
  $b = [IO.File]::ReadAllBytes($exe)
  [BitConverter]::ToUInt16($b, [BitConverter]::ToInt32($b, 0x3C) + 0x5C)
}

# #8: a console program beside the windowed one, with output and exit codes.
Check 'relaypony-cli.exe is there' (Test-Path $cli)
Check 'relaypony-cli.exe is a console program' ((Subsystem $cli) -eq 3)
Check 'RelayPony.exe opens no terminal window' ((Subsystem $gui) -eq 2)
$r = Run @('version');  Check 'version prints and exits 0' ($r.Code -eq 0 -and $r.Text -match 'RelayPony Desktop \d') $r.Text
$r = Run @('selftest'); Check 'selftest exits 0' ($r.Code -eq 0 -and $r.Text -match 'OK:') $r.Text
$r = Run @('nonsense'); Check 'unknown command exits 2' ($r.Code -eq 2) $r.Code
$r = Run @('send', 'C:\no\such\file.txt', '--to', 'x'); Check 'missing file exits 2' ($r.Code -eq 2) $r.Code
$file = Join-Path $work 'hello.txt'; Set-Content $file 'hello'
$r = Run @('send', $file, '--to', 'Nobody'); Check 'unknown device exits 3' ($r.Code -eq 3) "$($r.Code) $($r.Text)"

# #5: Downloads moved. The registry value is what Explorer's Location tab writes.
$key = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\User Shell Folders'
$id = '{374DE290-123F-4565-9164-39C4925E467B}'
$before = (Get-Item $key).GetValue($id, $null, 'DoNotExpandEnvironmentNames')
$moved = Join-Path $work 'Moved Downloads'
$receiver = $null
try {
  New-Item -ItemType Directory $moved | Out-Null
  Set-ItemProperty $key $id $moved -Type ExpandString
  $log = Join-Path $work 'receive.log'
  $receiver = Start-Process $cli -ArgumentList 'receive', '--port', '45999' -RedirectStandardOutput $log -RedirectStandardError "$log.err" -PassThru -WindowStyle Hidden
  for ($i = 0; $i -lt 60 -and -not ((Test-Path $log) -and (Select-String -Quiet 'Listening on port' $log)); $i++) { Start-Sleep 1 }
  $text = Get-Content $log -Raw
  $portable = Test-Path (Join-Path $App 'portable.txt')
  if ($portable) { Check 'portable copy ignores the moved folder' (-not $text.Contains((Join-Path $moved 'RelayPony'))) $text }
  else { Check 'files go to the moved Downloads' ($text.Contains((Join-Path $moved 'RelayPony'))) $text }

  # A refusal has to reach the sender: the receiver above doesn't take unpaired devices.
  $handle = [regex]::Match($text, 'age1[a-z0-9]+').Value
  $env:APPDATA = Join-Path $work 'appdata-sender'; New-Item -ItemType Directory $env:APPDATA | Out-Null
  if (-not $portable) {
    $r = Run @('send', $file, '--to', $handle, '--host', '127.0.0.1', '--port', '45999')
    Check 'refused send exits 4' ($r.Code -eq 4) "$($r.Code) $($r.Text)"
  }
} finally {
  if ($receiver) { Stop-Process -Id $receiver.Id -Force -ErrorAction SilentlyContinue }
  if ($null -ne $before) { Set-ItemProperty $key $id $before -Type ExpandString } else { Remove-ItemProperty $key $id -ErrorAction SilentlyContinue }
}

# #7: the archive of classes has to be there and still be accepted after being installed or
# unzipped. Java says nothing when it turns one down, the app is only slow again. It applies when
# the app starts in its own folder; every check above ran from another one.
# _JAVA_OPTIONS because Java applies it last, after the options in the app's own cfg file.
$classes = Join-Path $work 'classes.log'
$env:_JAVA_OPTIONS = "-Xlog:class+load:file='$classes'"
Push-Location $App
$r = Run @('version')
$used = (Test-Path $classes) -and (Select-String -Quiet 'com\.relaypony\.desktop\.MainKt source: shared objects file' $classes)
Check 'startup archive is used' $used
if (-not $used) {
  # Why not: whether it is there, what the program was told, and what Java says about it.
  Get-ChildItem (Join-Path $App 'app'), (Join-Path $App 'runtime') -Recurse -Filter *.jsa | ForEach-Object { Write-Host "  $($_.Length) $($_.FullName)" }
  Get-Content (Join-Path $App 'app/relaypony-cli.cfg') | Select-String 'java-options' | ForEach-Object { Write-Host "  $($_.Line)" }
  if (Test-Path $classes) { Select-String 'desktop\.MainKt source' $classes | ForEach-Object { Write-Host "  $($_.Line)" } } else { Write-Host '  no class log was written' }
  $env:_JAVA_OPTIONS = '-Xlog:cds*=info,class+path=info:stdout'
  (Run @('version')).Text -split "`r?`n" | Where-Object { $_ -notmatch '\] ok$|checking shared classpath entry' } | Select-Object -First 60 | ForEach-Object { Write-Host "  $_" }
}
Pop-Location
$env:_JAVA_OPTIONS = $null

# Startup, measured and printed, with the archive and without. No limit, so a slow runner can't
# fail the build. In turns, and with a first run thrown away, so a cold disk doesn't count against one.
$env:RELAYPONY_DEBUG = '1'
foreach ($n in 0..3) {
  foreach ($mode in 'with the archive', 'without it') {
    $env:_JAVA_OPTIONS = if ($mode -eq 'without it') { '-Xshare:off' } else { $null }
    $trace = Join-Path $work "startup-$($mode.Replace(' ', '-'))-$n.log"
    $p = Start-Process $cli -ArgumentList 'gui' -WorkingDirectory $App -RedirectStandardError $trace -RedirectStandardOutput "$trace.out" -PassThru -NoNewWindow
    for ($i = 0; $i -lt 40 -and -not ((Test-Path $trace) -and (Select-String -Quiet 'app drawn' $trace)); $i++) { Start-Sleep 1 }
    Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
    Start-Sleep 1
    if ($n -eq 0) { continue }
    Write-Host "startup $mode, run $n"
    Select-String 'relaypony startup' $trace | ForEach-Object { Write-Host "  $($_.Line)" }
  }
}
$env:_JAVA_OPTIONS = $null

if ($script:failed) { throw "$($script:failed) check(s) failed" }
Write-Host 'All checks passed.'
# The last command run was one that is meant to fail, and its exit code would become this script's.
exit 0
