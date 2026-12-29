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
# Windows can't remove a program that's running, and would want to restart the PC. So it quits first, also for an update,
# which starts with removing the old one. 98 is a program in the installation folder that's waited for, whatever comes of
# it. It goes before Windows looks for what's in use.
foreach ($sql in "INSERT INTO ``CustomAction`` (``Action``, ``Type``, ``Source``, ``Target``) VALUES ('FilexQuit', 98, 'INSTALLDIR', '""[INSTALLDIR]Filex.exe"" --quit')",
    "INSERT INTO ``InstallExecuteSequence`` (``Action``, ``Condition``, ``Sequence``) VALUES ('FilexQuit', 'REMOVE=""ALL""', 1399)",
    # Its right-click menu goes along with it, but not when a newer version takes its place.
    "INSERT INTO ``CustomAction`` (``Action``, ``Type``, ``Source``, ``Target``) VALUES ('FilexLeave', 98, 'INSTALLDIR', '""[INSTALLDIR]Filex.exe"" --leave')",
    "INSERT INTO ``InstallExecuteSequence`` (``Action``, ``Condition``, ``Sequence``) VALUES ('FilexLeave', 'REMOVE=""ALL"" AND NOT UPGRADINGPRODUCTCODE', 1400)",
    # It opens once everything is in place, unless nobody is meant to see any of this. 226 is the same kind, but not waited for.
    "INSERT INTO ``CustomAction`` (``Action``, ``Type``, ``Source``, ``Target``) VALUES ('FilexOpen', 226, 'INSTALLDIR', '""[INSTALLDIR]Filex.exe""')",
    "INSERT INTO ``InstallExecuteSequence`` (``Action``, ``Condition``, ``Sequence``) VALUES ('FilexOpen', 'NOT REMOVE AND UILevel > 2', 6700)") {
  $view = $db.OpenView($sql)
  $view.Execute()
  $view.Close()
}
$db.Commit()
[void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($view)
[void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($db)
[void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($installer)
[GC]::Collect()
[GC]::WaitForPendingFinalizers()
