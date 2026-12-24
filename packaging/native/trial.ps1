# Builds RelayPony as a native program from the finished app image, then runs it. See native-trial.yml.
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$image = (Resolve-Path 'build/compose/binaries/main/app/RelayPony/app').Path
$out = New-Item -ItemType Directory 'native-trial'
$app = New-Item -ItemType Directory "$out/RelayPony"
$work = New-Item -ItemType Directory "$env:RUNNER_TEMP/native"
$jars = Get-Content "$image/RelayPony.cfg" | Where-Object { $_ -like 'app.classpath=*' } | ForEach-Object { $_.Replace('app.classpath=$APPDIR', $image).Replace('\', '/') }
$cp = $jars -join ';'
$slash = { param($p) ([string]$p).Replace('\', '/') }
$java = "$env:GRAAL/bin/java.exe"
$script:failed = 0

function Say($ok, $name, $detail = '') { if ($ok) { "ok    $name" } else { "FAIL  $name  $detail"; $script:failed++ } }
function Profile($name) {
  $env:APPDATA = "$work/$name"; New-Item -ItemType Directory "$work/$name/relaypony" -Force | Out-Null
  Set-Content "$work/$name/relaypony/settings.properties" 'onboarded=true'
}
function Shot($file) {
  Add-Type -AssemblyName System.Windows.Forms, System.Drawing
  $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
  $bmp = New-Object System.Drawing.Bitmap $b.Width, $b.Height
  [System.Drawing.Graphics]::FromImage($bmp).CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size)
  $bmp.Save("$out/$file")
}

# 1. Record what the app looks up at run time on Windows. The Linux list beside this script has the
#    parts of the UI that need clicking.
Profile 'record'
$agent = "-agentlib:native-image-agent=config-merge-dir=$(& $slash $work)/meta"
New-Item -ItemType Directory "$work/meta" | Out-Null
$common = @('--enable-native-access=ALL-UNNAMED', '-Dcompose.application.configure.swing.globals=true', "-Dskiko.library.path=$(& $slash $image)")
Set-Content "$work/java.args" (@($common) + '-cp' + "`"$cp`"" + 'com.relaypony.desktop.MainKt')
foreach ($command in 'selftest', 'relay-check', 'pair --word-code 47-lantern-orbit-maple', 'doctor') {
  & $java $agent "@$work/java.args" $command.Split(' ') 2>&1 | Select-Object -Last 2 | Out-Host
}
$env:RELAYPONY_EXIT_WHEN_DRAWN = '1'
& $java $agent "@$work/java.args" 2>&1 | Select-Object -Last 5 | Out-Host
$env:RELAYPONY_EXIT_WHEN_DRAWN = $null
# The file and folder pickers, the clipboard and "Open folder". What Windows' dialog code looks up is
# only known once a dialog has been open, and a native program that misses any of it is closed on the spot.
New-Item -ItemType Directory "$work/probe" | Out-Null
& "$env:GRAAL/bin/javac.exe" -encoding UTF-8 -d "$work/probe" packaging/native/DialogProbe.java
"Dialogs under Java:"
$underJava = & $java $agent -cp "$work/probe" DialogProbe 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -match '^(ok|FAIL)' }
$underJava

# 2. Compile. HTTPS and the Windows character sets are left out unless asked for: without the first
#    nothing reaches the relay, without the second JNA complains on every run.
Set-Content "$work/native.args" @(
  '-Ob', '--no-fallback', '-march=x86-64-v2', '--enable-native-access=ALL-UNNAMED', '--enable-url-protocols=http,https', '-H:+UnlockExperimentalVMOptions', '-H:+AddAllCharsets'
  "-H:ConfigurationFileDirectories=$(& $slash $work)/meta,$(& $slash $PWD)/packaging/native"
  '-cp', "`"$cp`"", '-o', "$(& $slash $app)/relaypony-native", 'com.relaypony.desktop.MainKt')
$tool = Get-ChildItem "$env:GRAAL/bin" -Filter 'native-image.*' | Where-Object Extension -in '.exe', '.cmd' | Select-Object -First 1
& $tool.FullName "@$work/native.args"
if ($LASTEXITCODE -ne 0) { throw "native-image exited with $LASTEXITCODE" }
Set-Content "$work/probe.args" @(
  '-Ob', '--no-fallback', '-march=x86-64-v2', '-H:+UnlockExperimentalVMOptions', '-H:+AddAllCharsets'
  "-H:ConfigurationFileDirectories=$(& $slash $work)/meta,$(& $slash $PWD)/packaging/native"
  '-cp', "`"$(& $slash $work)/probe`"", '-o', "$(& $slash $work)/probe/dialog-probe", 'DialogProbe')
& $tool.FullName "@$work/probe.args" | Select-Object -Last 2
if ($LASTEXITCODE -ne 0) { throw "native-image exited with $LASTEXITCODE for the dialog probe" }

# 3. What the program needs beside it: the window library, and what Java's desktop code looks for.
Copy-Item "$image/skiko-windows-x64.dll", "$image/icudtl.dat" $app -ErrorAction SilentlyContinue
New-Item -ItemType Directory "$app/bin", "$app/lib" -Force | Out-Null
foreach ($dll in 'jawt.dll', 'freetype.dll', 'mlib_image.dll') { Copy-Item "$env:GRAAL/bin/$dll" $app -ErrorAction SilentlyContinue; Copy-Item "$env:GRAAL/bin/$dll" "$app/bin" -ErrorAction SilentlyContinue }
Copy-Item "$env:GRAAL/lib/fontconfig.bfc", "$env:GRAAL/lib/psfontj2d.properties" "$app/lib" -ErrorAction SilentlyContinue
$flags = @("-Djava.home=$app", "-Dskiko.library.path=$app", '-Dcompose.application.configure.swing.globals=true')
Set-Content "$app/Start RelayPony.cmd" "@echo off`r`ncd /d `"%~dp0`"`r`nset RELAYPONY_DEBUG=1`r`nrelaypony-native.exe `"-Djava.home=%CD%`" `"-Dskiko.library.path=%CD%`" -Dcompose.application.configure.swing.globals=true`r`npause"
$exe = "$app/relaypony-native.exe"
Get-ChildItem $app -Recurse -File | ForEach-Object { '{0,12:N0}  {1}' -f $_.Length, $_.Name }

# 4. Try it.
Profile 'try'
$t = & $exe @flags selftest 2>&1 | Out-String; Say ($LASTEXITCODE -eq 0 -and $t -match 'OK:') 'selftest' $t
$t = & $exe @flags relay-check 2>&1 | Out-String; Say ($LASTEXITCODE -eq 0) 'every relay call works' $t
# Nobody is on the other end, so the right answer is to wait and give up. It takes two minutes.
$t = & $exe @flags pair --word-code 47-lantern-orbit-maple 2>&1 | Out-String; Say ($t -match 'Nobody entered the code in time' -and $t -notmatch 'Exception') 'word codes reach the relay' $t
$t = & $exe @flags doctor 2>&1 | Out-String; Say ($t -match 'Received files\s+folder:\s+\S') 'doctor' $t
$t
$log = "$work/rx.log"
$rx = Start-Process $exe -ArgumentList (@($flags | ForEach-Object { "`"$_`"" }) + @('receive', '--accept-unpaired', '--port', '45999', '--dir', "`"$work\in`"")) -RedirectStandardOutput $log -RedirectStandardError "$log.err" -PassThru -WindowStyle Hidden
for ($i = 0; $i -lt 30 -and -not (Select-String -Quiet 'Listening on port' $log -ErrorAction SilentlyContinue); $i++) { Start-Sleep 1 }
$handle = [regex]::Match((Get-Content $log -Raw), 'age1[a-z0-9]+').Value
$bytes = New-Object byte[] 50000000; [Random]::new(7).NextBytes($bytes); [IO.File]::WriteAllBytes("$work/big.bin", $bytes)
Profile 'sender'
$t = & $exe @flags send "$work/big.bin" --to $handle --host 127.0.0.1 --port 45999 2>&1 | Out-String
Start-Sleep 2
Say ((Test-Path "$work/in/big.bin") -and (Get-FileHash "$work/in/big.bin").Hash -eq (Get-FileHash "$work/big.bin").Hash) '50 MB transfer arrives intact' $t
Stop-Process -Id $rx.Id -Force -ErrorAction SilentlyContinue

"Dialogs as a native program:"
$native = & "$work/probe/dialog-probe.exe" "-Djava.home=$app" 2>&1 | ForEach-Object { "$_" }
$native | Select-Object -First 60
$dialogs = $native | Where-Object { $_ -match '^(ok|FAIL)' }
Say ($underJava.Count -ge 6 -and ($dialogs -join "`n") -eq ($underJava -join "`n")) 'dialogs do what they do under Java'

Profile 'window'
$env:RELAYPONY_DEBUG = '1'
foreach ($n in 1..4) {
  $trace = "$out/window-$n.log"
  $clock = [Diagnostics.Stopwatch]::StartNew()
  $p = Start-Process $exe -ArgumentList ($flags | ForEach-Object { "`"$_`"" }) -WorkingDirectory $app -RedirectStandardError $trace -RedirectStandardOutput "$trace.out" -PassThru -NoNewWindow
  while ($clock.Elapsed.TotalSeconds -lt 30 -and -not $p.HasExited -and -not (Select-String -Quiet 'app drawn' $trace -ErrorAction SilentlyContinue)) { Start-Sleep -Milliseconds 10 }
  $ms = $clock.ElapsedMilliseconds
  $drawn = [bool](Select-String -Quiet 'app drawn' $trace)
  Say $drawn "window, run $n" "exited: $($p.HasExited)"
  if ($drawn) { "      $ms ms by the clock, $([int]($p.WorkingSet64 / 1MB)) MB" } else { Get-Content $trace | Select-Object -First 40 }
  Start-Sleep 2
  if ($n -eq 4) { Shot 'window.png' }
  Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
}
if ($script:failed) { throw "$($script:failed) check(s) failed" }
exit 0
