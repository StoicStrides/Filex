# Makes what Filex needs to be on the right-click menu of Windows, for the kind of PC that this runs on.
$ErrorActionPreference = 'Stop'
$arm = $env:PROCESSOR_ARCHITECTURE -eq 'ARM64' -or $env:PROCESSOR_ARCHITEW6432 -eq 'ARM64'
$arch = if ($arm) { 'arm64' } else { 'x64' }
$out = "desktop/resources/windows/menu"
New-Item -ItemType Directory -Force $out, build/menu/package | Out-Null

$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
$vs = & $vswhere -latest -products * -property installationPath
$vars = if ($arm) { 'vcvarsarm64.bat' } else { 'vcvars64.bat' }
$source = "$PWD\desktop\menu"
$flags = '/nologo /LD /O2 /MT /EHsc /W4 /std:c++17 /utf-8 /guard:cf /DUNICODE /D_UNICODE'
cmd /c "`"$vs\VC\Auxiliary\Build\$vars`" >nul && cd build\menu && cl $flags `"$source\menu.cpp`" /Fe:FilexMenu.dll /link /DEF:`"$source\menu.def`" /guard:cf /DYNAMICBASE /NXCOMPAT"
if ($LASTEXITCODE -ne 0) { throw "Can't build the menu" }

(Get-Content desktop/menu/AppxManifest.xml -Raw).Replace('@ARCH@', $arch) | Set-Content build/menu/package/AppxManifest.xml -Encoding utf8
Copy-Item desktop/menu/logo.png build/menu/package/logo.png
$kits = "${env:ProgramFiles(x86)}\Windows Kits\10\bin"
$makeappx = Get-ChildItem "$kits\10.*\$arch\makeappx.exe" | Sort-Object FullName | Select-Object -Last 1
& $makeappx.FullName pack /o /d build/menu/package /nv /p "$out/Filex.msix"
if ($LASTEXITCODE -ne 0) { throw "Can't pack the menu" }
Copy-Item build/menu/FilexMenu.dll, desktop/icons/filex.ico $out
Get-ChildItem $out | Format-Table Name, Length
