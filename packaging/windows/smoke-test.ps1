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

# #7: the native program. The parts that depend on something being compiled in: HTTPS to the relay, the
# word-code library (nobody is on the other end, so the right answer is to give up after two minutes),
# arguments in any language, and a real transfer.
$env:APPDATA = Join-Path $work 'appdata-native'; New-Item -ItemType Directory $env:APPDATA | Out-Null
$r = Run @('relay-check'); Check 'every relay call works' ($r.Code -eq 0) $r.Text
$r = Run @('pair', '--word-code', '47-lantern-orbit-maple')
Check 'word codes reach the relay' ($r.Text -match 'Nobody entered the code in time' -and $r.Text -notmatch 'Exception') $r.Text
$name = Join-Path $work "Caf$([char]0xE9) $([char]0x65E5)$([char]0x672C).txt"; Set-Content -LiteralPath $name 'hello'
$r = Run @('send', $name, '--to', 'Nobody'); Check 'a file name in any language is found' ($r.Code -eq 3) "$($r.Code) $($r.Text)"
# A portable copy has one identity for both ends, so the transfer is checked on an installed one.
if (-not (Test-Path (Join-Path $App 'portable.txt'))) {
$in = Join-Path $work 'in'; $log = Join-Path $work 'transfer.log'
$receiver = Start-Process $cli -ArgumentList 'receive', '--accept-unpaired', '--port', '45998', '--dir', "`"$in`"" -RedirectStandardOutput $log -RedirectStandardError "$log.err" -PassThru -WindowStyle Hidden
try {
  for ($i = 0; $i -lt 60 -and -not (Select-String -Quiet 'Listening on port' $log -ErrorAction SilentlyContinue); $i++) { Start-Sleep 1 }
  $handle = [regex]::Match((Get-Content $log -Raw), 'age1[a-z0-9]+').Value
  $bytes = New-Object byte[] 50000000; [Random]::new(7).NextBytes($bytes)
  $big = Join-Path $work 'big.bin'; [IO.File]::WriteAllBytes($big, $bytes)
  $tiny = Join-Path $work 'clip-20261223-210000.txt'; [IO.File]::WriteAllText($tiny, 'hi')
  $env:APPDATA = Join-Path $work 'appdata-sender'
  foreach ($f in $big, $tiny) {
    $r = Run @('send', $f, '--to', $handle, '--host', '127.0.0.1', '--port', '45998')
    $got = Join-Path $in (Split-Path $f -Leaf); $same = $false
    for ($i = 0; $i -lt 20 -and -not $same; $i++) {
      Start-Sleep -Milliseconds 500
      try { $same = (Get-FileHash -LiteralPath $got).Hash -eq (Get-FileHash -LiteralPath $f).Hash } catch { }
    }
    Check "$(Split-Path $f -Leaf) arrives intact" $same "$($r.Code) $($r.Text)"
  }
} finally { Stop-Process -Id $receiver.Id -Force -ErrorAction SilentlyContinue }
}

# The window opens from RelayPony.exe the way a shortcut starts it. The time is printed, with no limit on
# it, so a slow runner can't fail the build.
New-Item -ItemType Directory (Join-Path $env:APPDATA 'relaypony') -Force | Out-Null
$settings = if (Test-Path (Join-Path $App 'portable.txt')) { Join-Path $App 'data' } else { Join-Path $env:APPDATA 'relaypony' }
New-Item -ItemType Directory $settings -Force | Out-Null
Set-Content (Join-Path $settings 'settings.properties') 'onboarded=true'
$env:RELAYPONY_DEBUG = '1'; $env:RELAYPONY_EXIT_WHEN_DRAWN = '1'
foreach ($n in 1..4) {
  $trace = Join-Path $work "window-$n.log"
  $clock = [Diagnostics.Stopwatch]::StartNew()
  $p = Start-Process $gui -RedirectStandardError $trace -RedirectStandardOutput "$trace.out" -PassThru
  $ended = $p.WaitForExit(60000); $ms = $clock.ElapsedMilliseconds
  if (-not $ended) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue }
  $drawn = [bool](Select-String -Quiet 'app drawn' $trace -ErrorAction SilentlyContinue)
  Check "the window opens, run $n ($ms ms)" ($ended -and $drawn) (Get-Content $trace -Raw -ErrorAction SilentlyContinue)
}
$env:RELAYPONY_DEBUG = $null; $env:RELAYPONY_EXIT_WHEN_DRAWN = $null

if ($script:failed) { throw "$($script:failed) check(s) failed" }
Write-Host 'All checks passed.'
# The last command run was one that is meant to fail, and its exit code would become this script's.
exit 0
