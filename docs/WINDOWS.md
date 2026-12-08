# Arc-Sim on Windows

## What you need

- Windows 10 or 11, 64-bit.
- Java 17 or newer. Java 21 (Eclipse Temurin JRE) is the recommended one, and `Install-Windows.bat` can install it for you.
- The Arc-Sim folder, kept together: `ArcSim.jar`, `ArcSim.bat`, `ArcSim-Debug.bat`, `Install-Windows.bat`, `ArcSim.ico`, `sweep_grid.properties`, `QUICKSTART.md`, `README.md` and the `OpenRocket` folder.

## Install (once)

1. Put the Arc-Sim folder somewhere you can write to, such as `Documents\arc-sim` or the Desktop. Do not use `Program Files`, because Arc-Sim saves its settings and results inside its own folder.
2. Double-click `Install-Windows.bat`.
   - If Java 17+ is missing or too old, it offers to install Java 21 with winget (`winget install -e --id EclipseAdoptium.Temurin.21.JRE`). Answer Y.
   - It then adds an *Arc-Sim* shortcut to the Desktop and to the Start menu.
3. If Windows SmartScreen shows "Windows protected your PC" for a `.bat` file, click *More info*, then *Run anyway*. The scripts are unsigned plain text, so you can open them in Notepad first if you want to read them.

No winget? Install the Windows `.msi` from adoptium.net (JRE, version 21, x64), then run `Install-Windows.bat` again.

## Start

Use the Desktop or Start-menu shortcut, or double-click `ArcSim.bat`. A first-run setup window appears once; click *Get Started*.

## If it does not start

- Double-click `ArcSim-Debug.bat`. It runs Arc-Sim in a console window, so Java's error text stays on screen.
- "No Java runtime was found" right after installing Java: close the window and try again. A new install is not on PATH in windows that were already open, but the launcher also looks in `C:\Program Files\Eclipse Adoptium`.
- "needs Java 17 or newer": an old Java 8 is ahead of the new one. Set `JAVA_HOME` to the new Java folder, or uninstall the old one.
- Copied the folder from a Mac: the remembered file paths in each tab point at Mac locations. Browse to your `.ork` files once and they are remembered again.

## Remove

Run `Install-Windows.bat uninstall` from a Command Prompt in the folder (removes the shortcuts), then delete the folder. Java stays installed; remove it from *Settings > Apps* if nothing else needs it.

## Build from source (optional)

You only need this if you change the code. With a JDK 17+ installed (`winget install -e --id EclipseAdoptium.Temurin.21.JDK`), open a Command Prompt in the folder and run:

```
mvnw.cmd package
copy /y target\arc-sim-1.2.0.jar ArcSim.jar
```

`mvnw.cmd` downloads Maven 3.9.11 on first use, so Maven does not need to be installed. `mvnw.cmd test` runs the test suite.
