@echo off
rem Arc-Sim launcher for Windows. Double-click to start the app.
rem   ArcSim.bat          start the app (no console window)
rem   ArcSim.bat debug    run in this console window so errors stay visible
rem   ArcSim.bat check    only report which Java was found (used by Install-Windows.bat)

setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0"
set "JAR=ArcSim.jar"
rem MaxRAMPercentage lets the 3D CFD solver use up to 70% of RAM (Java's default is 25%).
set "OPTS=-XX:MaxRAMPercentage=70 -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8"

if not exist "%JAR%" (
    echo ERROR: %JAR% was not found next to this launcher.
    echo Keep ArcSim.bat in the same folder as ArcSim.jar.
    pause
    exit /b 1
)

rem Find java.exe: JAVA_HOME first, then PATH, then the usual install folders
rem (a fresh winget or MSI install is not on PATH until you open a new window).
set "JAVA_EXE="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not defined JAVA_EXE for /f "delims=" %%J in ('where java.exe 2^>nul') do if not defined JAVA_EXE set "JAVA_EXE=%%J"
if not defined JAVA_EXE for /d %%D in ("%ProgramFiles%\Eclipse Adoptium\*" "%ProgramFiles%\Microsoft\jdk-*" "%ProgramFiles%\Java\*" "%ProgramFiles%\Zulu\*" "%LocalAppData%\Programs\Eclipse Adoptium\*") do if exist "%%~D\bin\java.exe" set "JAVA_EXE=%%~D\bin\java.exe"
if not defined JAVA_EXE goto :nojava

rem Read the major version from the first line of "java -version", e.g. openjdk version "21.0.5" 2024-10-15
set "JVER="
"%JAVA_EXE%" -version 2> "%TEMP%\arcsim_jver.txt"
for /f "usebackq tokens=3" %%V in ("%TEMP%\arcsim_jver.txt") do if not defined JVER set "JVER=%%~V"
del "%TEMP%\arcsim_jver.txt" >nul 2>nul
set "JMAJ=0"
for /f "delims=.-+_" %%M in ("%JVER%") do set "JMAJ=%%M"
if "%JMAJ%"=="1" goto :oldjava
if %JMAJ% LSS 17 goto :oldjava

if /i "%~1"=="check" goto :check
if /i "%~1"=="debug" goto :console

set "JAVAW=%JAVA_EXE:java.exe=javaw.exe%"
if not exist "%JAVAW%" set "JAVAW=%JAVA_EXE%"
start "Arc-Sim" "%JAVAW%" %OPTS% -jar "%JAR%"
exit /b 0

:check
echo Java %JVER% found: %JAVA_EXE%
exit /b 0

:console
echo Running Arc-Sim with Java %JVER% (%JAVA_EXE%). Close the app to return here.
"%JAVA_EXE%" %OPTS% -jar "%JAR%"
echo.
echo Arc-Sim exited with code %ERRORLEVEL%.
pause
exit /b 0

:nojava
echo ERROR: No Java runtime was found on this PC.
echo Install Java 21 (or 17 or newer), then run this launcher again:
echo     winget install -e --id EclipseAdoptium.Temurin.21.JRE
echo or download the Windows .msi from https://adoptium.net
if /i not "%~1"=="check" pause
exit /b 2

:oldjava
echo ERROR: Arc-Sim needs Java 17 or newer, but found Java %JVER%:
echo     %JAVA_EXE%
echo Install a newer one:  winget install -e --id EclipseAdoptium.Temurin.21.JRE
echo If several are installed, set JAVA_HOME to the new one or move it first on PATH.
if /i not "%~1"=="check" pause
exit /b 3
