@echo off
rem One-time setup for Arc-Sim on Windows:
rem   1. checks for Java 17+ and offers to install Java 21 with winget,
rem   2. adds Arc-Sim shortcuts to the Desktop and the Start menu.
rem Nothing is copied anywhere: the app keeps running from this folder.
rem Run "Install-Windows.bat uninstall" to remove the shortcuts.

setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0"
set "ARC_DIR=%~dp0"

if /i "%~1"=="uninstall" goto :uninstall

echo == Arc-Sim setup ==
echo Folder: %ARC_DIR%
echo.

echo %ARC_DIR% | findstr /i /c:"\Program Files" >nul
if not errorlevel 1 (
    echo WARNING: this folder is under Program Files, where Arc-Sim cannot save its settings or results.
    echo Move the whole folder to Documents or Desktop and run this again.
    pause
    exit /b 1
)

call "%~dp0ArcSim.bat" check
if errorlevel 2 (
    echo.
    where winget >nul 2>nul
    if errorlevel 1 (
        echo winget is not available. Install Java 21 from https://adoptium.net, then run this again.
        pause
        exit /b 1
    )
    choice /c YN /m "Install Java 21 (Eclipse Temurin JRE) now with winget"
    if errorlevel 2 (
        echo Skipped. Arc-Sim will not start until Java 17 or newer is installed.
        pause
        exit /b 1
    )
    winget install -e --id EclipseAdoptium.Temurin.21.JRE --accept-package-agreements --accept-source-agreements
    call "%~dp0ArcSim.bat" check
    if errorlevel 1 (
        echo Java still not found. Close this window, open a new one and run Install-Windows.bat again.
        pause
        exit /b 1
    )
)

echo.
echo Creating shortcuts...
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$d = $env:ARC_DIR.TrimEnd('\');" ^
  "$sh = New-Object -ComObject WScript.Shell;" ^
  "$targets = @([Environment]::GetFolderPath('Desktop'), (Join-Path ([Environment]::GetFolderPath('Programs')) 'Arc-Sim'));" ^
  "foreach ($t in $targets) { New-Item -ItemType Directory -Force -Path $t | Out-Null;" ^
  "  $s = $sh.CreateShortcut((Join-Path $t 'Arc-Sim.lnk'));" ^
  "  $s.TargetPath = (Join-Path $d 'ArcSim.bat'); $s.WorkingDirectory = $d;" ^
  "  $s.IconLocation = (Join-Path $d 'ArcSim.ico'); $s.WindowStyle = 7;" ^
  "  $s.Description = 'Arc-Sim rocket simulation'; $s.Save(); Write-Host ('  ' + $s.FullName) }"
if errorlevel 1 (
    echo Could not create shortcuts. You can still start Arc-Sim by double-clicking ArcSim.bat.
    pause
    exit /b 1
)
echo.
echo Done. Start Arc-Sim from the Desktop shortcut, the Start menu, or ArcSim.bat.
pause
exit /b 0

:uninstall
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "Remove-Item -Force -ErrorAction SilentlyContinue (Join-Path ([Environment]::GetFolderPath('Desktop')) 'Arc-Sim.lnk');" ^
  "Remove-Item -Recurse -Force -ErrorAction SilentlyContinue (Join-Path ([Environment]::GetFolderPath('Programs')) 'Arc-Sim')"
echo Shortcuts removed. Delete this folder to remove Arc-Sim completely (Java stays installed).
pause
exit /b 0
