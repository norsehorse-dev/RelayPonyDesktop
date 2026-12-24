# Builds the native Windows app (#7) from the finished Java app image:
#   gradlew.bat createDistributable
#   pwsh packaging/windows/build-native.ps1
# The result is build/native/RelayPony, the folder both the .msi and the portable zip are made from.
# Needs GraalVM CE 25 (its folder in GRAAL) and Visual Studio's C++ tools.
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
Set-Location (Resolve-Path "$PSScriptRoot/../..")
if (-not $env:GRAAL) { throw 'Set GRAAL to the GraalVM folder.' }
$slash = { param($p) ([string]$p).Replace('\', '/') }
$image = & $slash (Resolve-Path 'build/compose/binaries/main/app/RelayPony/app').Path
if (Test-Path build/native) { Remove-Item build/native -Recurse -Force }
$app = & $slash (New-Item -ItemType Directory 'build/native/RelayPony/app').FullName
$work = & $slash (New-Item -ItemType Directory 'build/native/work').FullName
$root = & $slash (Split-Path $app)
$jars = Get-Content "$image/RelayPony.cfg" | Where-Object { $_ -like 'app.classpath=*' } | ForEach-Object { $_.Replace('app.classpath=$APPDIR', $image).Replace('\', '/') }
$cp = $jars -join ';'
$java = "$env:GRAAL/bin/java.exe"
$tool = (Get-ChildItem "$env:GRAAL/bin" -Filter 'native-image.*' | Where-Object Extension -in '.exe', '.cmd' | Select-Object -First 1).FullName

# 1. Record what the app looks up at run time on Windows. A native program only contains what it is told
#    about. packaging/native/reachability-metadata.json has the parts of the UI that need clicking.
$appdata = $env:APPDATA
$env:APPDATA = "$work/profile"
New-Item -ItemType Directory "$work/profile/relaypony", "$work/meta", "$work/probe" | Out-Null
Set-Content "$work/profile/relaypony/settings.properties" 'onboarded=true'
$agent = "-agentlib:native-image-agent=config-merge-dir=$work/meta"
Set-Content "$work/java.args" @('--enable-native-access=ALL-UNNAMED', '-Dcompose.application.configure.swing.globals=true', "`"-Dskiko.library.path=$image`"", '-cp', "`"$cp`"", 'com.relaypony.desktop.MainKt')
foreach ($command in 'selftest', 'relay-check', 'pair --word-code 47-lantern-orbit-maple', 'doctor') {
  & $java $agent "@$work/java.args" $command.Split(' ') 2>&1 | Select-Object -Last 2 | Out-Host
}
$env:RELAYPONY_EXIT_WHEN_DRAWN = '1'
& $java $agent "@$work/java.args" 2>&1 | Select-Object -Last 5 | Out-Host
$env:RELAYPONY_EXIT_WHEN_DRAWN = $null
# The pickers, the clipboard and "Open folder". Windows' dialog code looks things up only once a dialog
# is open, and a native program that misses any of it is closed on the spot.
& "$env:GRAAL/bin/javac.exe" -encoding UTF-8 -d "$work/probe" packaging/native/DialogProbe.java
$underJava = @(& $java $agent -cp "$work/probe" DialogProbe 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -match '^(ok|FAIL)' })
'Dialogs under Java:'; $underJava
$env:APPDATA = $appdata

# 2. Compile. HTTPS and the Windows character sets are left out unless asked for. x86-64-v2 is any
#    processor from about 2009 on; the default would need a newer one.
$common = @('-Ob', '--no-fallback', '-march=x86-64-v2', '-H:+UnlockExperimentalVMOptions', '-H:+AddAllCharsets', '--enable-native-access=ALL-UNNAMED'
  "`"-H:ConfigurationFileDirectories=$work/meta,$(& $slash $PWD)/packaging/native`"")
function Native($name, $arguments) {
  Set-Content "$work/$name.args" (@($common) + $arguments)
  & $tool "@$work/$name.args" | Out-Host
  if ($LASTEXITCODE -ne 0) { throw "native-image exited with $LASTEXITCODE for $name" }
}
Native 'relaypony' @('--shared', '--enable-url-protocols=http,https', '-cp', "`"$cp`"", '-o', "`"$app/relaypony`"", 'com.relaypony.desktop.MainKt')
Native 'dialog-probe' @('-cp', "`"$work/probe`"", '-o', "`"$work/probe/dialog-probe`"", 'DialogProbe')
Get-ChildItem $app -File | Where-Object Extension -in '.h', '.lib', '.exp', '.pdb' | Remove-Item

# 3. What the library needs beside it: the window library, and what Java's desktop code looks for.
Copy-Item "$image/skiko-windows-x64.dll", "$image/icudtl.dat" $app
New-Item -ItemType Directory "$app/bin", "$app/lib" | Out-Null
foreach ($dll in 'jawt.dll', 'freetype.dll', 'mlib_image.dll') {
  if (-not (Test-Path "$env:GRAAL/bin/$dll")) { continue }
  Copy-Item "$env:GRAAL/bin/$dll" $app; Copy-Item "$env:GRAAL/bin/$dll" "$app/bin"
}
foreach ($file in 'fontconfig.bfc', 'psfontj2d.properties') { if (Test-Path "$env:GRAAL/lib/$file") { Copy-Item "$env:GRAAL/lib/$file" "$app/lib" } }
# jpackage's own record of the image. It won't make an installer from a folder without it.
Copy-Item "$image/.jpackage.xml" $app -Force

# 4. The two programs that start it.
$version = ([regex]::Match((Get-Content build.gradle.kts -Raw), 'val appVersion = "([\d.]+)"')).Groups[1].Value
if (-not $version) { throw 'No appVersion in build.gradle.kts' }
$numbers = (($version.Split('.') + '0', '0', '0')[0..3]) -join ','
$vs = & "${env:ProgramFiles(x86)}/Microsoft Visual Studio/Installer/vswhere.exe" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (-not $vs) { throw "Visual Studio's C++ tools were not found" }
$programs = @(
  @{ File = 'RelayPony'; Title = 'RelayPony'; Define = ''; Subsystem = 'WINDOWS' }
  @{ File = 'relaypony-cli'; Title = 'RelayPony command line'; Define = '/DRELAYPONY_CLI'; Subsystem = 'CONSOLE' })
$lines = @('@echo off', "call `"$vs\VC\Auxiliary\Build\vcvars64.bat`" >nul || exit /b 1")
foreach ($p in $programs) {
  Set-Content "$work/$($p.File).rc" @("#define VERSION_NUMBERS $numbers", "#define VERSION_TEXT `"$version`"", "#define PROGRAM_NAME `"$($p.Title)`"", '#include "launcher.rc"')
  $lines += "rc /nologo /i packaging\windows /i packaging /fo `"$work/$($p.File).res`" `"$work/$($p.File).rc`" || exit /b 1"
  $lines += "cl /nologo /O1 /MT /W3 /utf-8 $($p.Define) /Fo`"$work/$($p.File).obj`" /Fe`"$root/$($p.File).exe`" packaging\windows\launcher.c `"$work/$($p.File).res`" user32.lib /link /SUBSYSTEM:$($p.Subsystem) /ENTRY:wmainCRTStartup /STACK:8388608 /MANIFEST:NO || exit /b 1"
}
Set-Content "$work/launchers.cmd" $lines
cmd /c ($work.Replace('/', '\') + '\launchers.cmd') | Out-Host
if ($LASTEXITCODE -ne 0) { throw 'the launchers did not compile' }
Get-ChildItem $root -Recurse -File -Force | ForEach-Object { '{0,12:N0}  {1}' -f $_.Length, $_.FullName.Substring($root.Length + 1) }

# 5. The dialogs, natively. The app's own checks are in smoke-test.ps1.
'Dialogs as a native program:'
$native = @(& "$work/probe/dialog-probe.exe" "-Djava.home=$app" 2>&1 | ForEach-Object { "$_" })
$native | Select-Object -First 60
$dialogs = @($native | Where-Object { $_ -match '^(ok|FAIL)' })
if ($underJava.Count -lt 6 -or ($dialogs -join "`n") -ne ($underJava -join "`n")) { throw "The dialogs don't do what they do under Java." }
exit 0
