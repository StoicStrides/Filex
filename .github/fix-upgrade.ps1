# Java's installer tool finds the version that's already there, and then lets go of it again. Both would stay
# installed, in the same folder. Without that step, Windows removes the old one by itself.
param([string]$Msi)
$ErrorActionPreference = 'Stop'
$installer = New-Object -ComObject WindowsInstaller.Installer
$db = $installer.OpenDatabase((Resolve-Path $Msi).Path, 1)
foreach ($table in 'InstallExecuteSequence', 'InstallUISequence') {
  $view = $db.OpenView("DELETE FROM ``$table`` WHERE ``Action``='JpFindRelatedProducts'")
  $view.Execute()
  $view.Close()
}
$db.Commit()
[void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($view)
[void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($db)
[void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($installer)
[GC]::Collect()
[GC]::WaitForPendingFinalizers()
