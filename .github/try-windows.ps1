# Installs Filex the way a person would, then makes sure that it runs and that every part is made for this kind of PC.
param([string]$Msi, [string]$Machine, [string]$Title)
$ErrorActionPreference = 'Stop'
trap { Write-Output "::error title=${Title}::$("$_" -replace "`r?`n", '%0A')"; exit 1 }
$home1 = "$env:LOCALAPPDATA\Filex"
$places = 'HKCU:\Software', 'HKLM:\Software', 'HKLM:\Software\WOW6432Node' | ForEach-Object { "$_\Microsoft\Windows\CurrentVersion\Uninstall\*" }

$p = Start-Process msiexec -ArgumentList '/i', $Msi, '/qn', '/l*v', 'install.log' -Wait -PassThru
if ($p.ExitCode -ne 0) {
  $why = (Select-String install.log -Pattern 'Return value 3|error|1603|1638|not supported' | Select-Object -First 12 | ForEach-Object Line) -join "`n"
  throw "Install failed: $($p.ExitCode)`n$why"
}
$exe = "$home1\Filex.exe"
if (-not (Test-Path $exe)) { throw "Not installed at $exe" }

$entries = @(Get-ItemProperty $places -ErrorAction SilentlyContinue | Where-Object DisplayName -eq 'Filex')
# Something made for another kind of PC would be translated, and slow.
# Tor is the exception: the Tor Project only makes one Windows version, which Windows on ARM translates.
$tor = Get-ChildItem $home1 -Recurse -Filter tor.exe
if (-not $tor) { throw "Tor isn't there" }
$wrong = @(Get-ChildItem $home1 -Recurse -Include *.exe, *.dll | Where-Object { $_.FullName -ne $tor.FullName } | Where-Object {
  $b = [IO.File]::ReadAllBytes($_.FullName)
  $at = [BitConverter]::ToInt32($b, 0x3c)
  ('{0:X4}' -f [BitConverter]::ToUInt16($b, $at + 4)) -ne $Machine
})
if ($entries.Count -ne 1 -or $wrong) {
  $found = (Select-String install.log -Pattern 'JP_|FindRelatedProducts|RemoveExistingProducts|UPGRADINGPRODUCTCODE' | Select-Object -First 14 | ForEach-Object Line) -join "`n"
  $parts = ($wrong | Select-Object -First 5 | ForEach-Object { "$($_.FullName.Substring($home1.Length)) $($_.VersionInfo.FileVersion) $($_.LastWriteTime)" }) -join "`n"
  throw "Installed $($entries.Count) times ($($entries.DisplayVersion -join ', ')), $($wrong.Count) parts for another kind of PC:`n$parts`n$found"
}

$p = Start-Process $exe -ArgumentList '--check' -Wait -PassThru
if ($p.ExitCode -ne 0) {
  throw "Self-check failed: $($p.ExitCode)`n$((Get-Content "$env:TEMP\filex-check.txt" -ErrorAction SilentlyContinue | Select-Object -First 15) -join "`n")"
}
# On the right-click menu, and off it again. Nobody has to be asked here.
$p = Start-Process $exe -ArgumentList '--check-menu' -Wait -PassThru
if ($p.ExitCode -ne 0) { throw "Not on the right-click menu: $($p.ExitCode)" }
$clsid = '7b0d6c1e-3a52-4c8f-9e41-5d0c7f0e2d5b'
try { [void][Activator]::CreateInstance([type]::GetTypeFromCLSID($clsid)) } catch { throw "The right-click menu doesn't open: $_" }
$p = Start-Process $exe -ArgumentList '--leave' -Wait -PassThru
if ($p.ExitCode -ne 0 -or (Get-AppxPackage Filex.Menu)) { throw "Still on the right-click menu" }
$p = Start-Process $exe -ArgumentList '--check-far' -Wait -PassThru
$far = (Get-Content "$env:TEMP\filex-far.txt" -ErrorAction SilentlyContinue | Select-Object -First 15) -join "`n"
if ($p.ExitCode -eq 1) { throw "Tor doesn't run`n$far" }
# The network out there isn't ours to blame Filex for.
$level = if ($p.ExitCode -eq 0) { 'notice' } else { 'warning' }
Write-Output "::$level title=${Title} long distance::$($far -replace "`r?`n", '%0A')"
Start-Sleep 2
if (Get-Process tor -ErrorAction SilentlyContinue) { throw "Tor was left running" }
$p = Start-Process $exe -PassThru
Start-Sleep 15
$running = Get-Process Filex -ErrorAction SilentlyContinue
$window = ($running | Where-Object MainWindowTitle | Select-Object -First 1).MainWindowTitle
$kept = Test-Path "$env:LOCALAPPDATA\Filex Data\settings.properties"
if (-not $running -or $window -ne 'Filex' -or -not $kept) { throw "Didn't stay open: running=$($running.Count) title='$window' settings=$kept" }
$running | Stop-Process
Start-Sleep 2
Write-Output "::notice title=${Title}::Installed as $($entries[0].DisplayVersion), made for this kind of PC, passed its self-check and opened its window"
