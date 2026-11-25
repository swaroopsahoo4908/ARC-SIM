# Changelog

## Unreleased

### Added
- *Fin Lab* tab (package `com.arc.sim.fin`) for the WYVERN fin study, split out of the CFD tab. One fin turning about its hinge, laminar, Spalart-Allmaras or transitional (SA-BCM, with the freestream turbulence intensity as an input), static sweeps and commanded motions (sine, servo step, doublet), CSV export.
  - 2D section model: rotating-frame Navier-Stokes on a body-fitted O-grid (`OMesh2D`, `AerofoilSolver`, `AerofoilStudy`) against a Hess-Smith panel method and Theodorsen/Wagner theory. Point-vortex far field from the enclosed circulation, Venkatakrishnan limiter, a 480 × 180 preset and a 40-chord far field on the fine meshes.
  - 3D model: the right-triangular fin on a reflection plane or no-slip wall, turning about a hinge axis normal to the wall (`FinPlanform`, `FinMesh3D`, `FinSolver3D`, `FinStudy3D`). Sheared H-grid fitted to the fin's faces, alternating-direction line solvers, chordwise and crossflow slices, surface Cp, spanwise loading and centre of pressure. Vortex-lattice reference with the wall image (`VortexLattice`).
  - 10 tests in `FinLabTest`, including the Bertin & Smith vortex-lattice example and the exact Theodorsen function.

### Changed
- Rocket Builder (and the other previews) draw the ARC V2 CAD model with a depth-buffered software renderer (`MeshRenderer`) instead of Java2D polygons in painter's order: smooth vertex normals with creases kept above 38°, a fill light, 2 × 2 supersampling at rest and full speed while dragging, rendering spread over the CPU-limit pool. Fins and the fin-body joint no longer break into jagged edges when zoomed. Zoom goes to 24 × toward the cursor, and right-drag or Shift-drag pans.
- CFD tab back to the rocket solver only; `AxiMesh.graded` is public for the fin meshes.

### Added (earlier in this release)
- CFD tab: fast panel / boundary-layer / vortex-lattice solver and a finite-volume SIMPLE/SIMPLEC + Spalart-Allmaras solver (axisymmetric body, planar fin section, rough-wall extension), flow-field viewer with streamlines, surface Cp and Cf, Cd vs Mach, CN and CP vs angle of attack, stability margins, 1-DOF apogee from the CFD drag curve, fin design sweeps with save-to-.ork, PDF report, and OpenFOAM case read/write (2D wedge of the built-in mesh, 3D snappyHexMesh case around a watertight outer mould line). 10 validation tests in `CfdTest`.
- ARC V2 CAD template (Onshape `ARC_V2_1`, STEP AP242) as the default 3D shape for the Engine 2 and 3 previews, the Geometry Exporter and the Rocket Builder. A shared *ARC V2 CAD model* toggle (`mesh.source`) switches back to the generated mesh; the Geometry Exporter and Engine 3 output groups carry their own checkbox, which covers the STL/OBJ for the main design and the margin fin sets.
- `OpenRocket/ARC_V2_template.ork` (PLA Basic, weighed 306 g) and `ARC_V2_template_aero.ork` (PLA Aero, weighed 180.6 g): CSWARCMOD1E edited to the CAD, per-part masses scaled from the CAD volumes to the weighed totals. Every engine's rocket-file row has an *ARC V2 template* menu for both, the preview panels have a print-material box, and Rocket Builder's New Rocket starts from the chosen one.
- The CAD is used only when the loaded rocket has the template airframe; otherwise the generated mesh is used and the preview says why. Fins follow the loaded fin set.
- `CadModelTest` (10 tests).
- CFD views: *3D Surface* tab (rotatable rocket coloured by surface Cp, using the ARC V2 CAD when it matches the loaded rocket), smooth per-pixel field shading with contour lines, zoom presets (whole rocket, nose, base and wake), plot hover readout, right-click PNG export and CSV copy on every plot, Pareto front on the fin-sweep scatter, and a surface-pressure page in the PDF report.
- CPU limit (status-bar *CPU* button, on/off): caps engine threads and the shared CFD pool at N cores; pins the process to chosen cores on Windows and Linux; *Efficiency cores only* on macOS; optional lower priority. Saved and re-applied at start-up (`CpuLimit`, `CpuLimitDialog`, 3 tests).
- Jobs run side by side. Every run (engines, exports, reports, CFD) gets its own row along the bottom of the window with a status, progress bar and count, elapsed time, ETA and its own Cancel; *Run at once* sets how many run together (the rest queue), *Cancel All* stops everything. While more than one job runs, each line a job prints to the log carries its number, for example `[#2]`.
- Full 3D finite-volume option in the CFD tab with the fins in the mesh: one-fin symmetric sector at 0°, half rocket at an angle of attack, fins as solid cells following their section, rough-wall log law on the fins, all CPU cores. New *Cross Section* view (body and fins in section, crossflow arrows), two-plane *Flow Field* (fin plane and plane between fins), 3D Surface coloured on body and fins, 3D series in the Cp, Cf, drag and CN plots, a cross-section page in the PDF report, and a cell/memory/time estimate before the run. `Mesh3D`, `Fv3Solver`, `Field3D`, `CrossSectionView`; 3 new tests.
- `ArcSim.bat` starts Java with `-XX:MaxRAMPercentage=70` so the 3D solver has room.
- Classic look for the whole app: Metal/Ocean theme (`Theme.java`) with dark instrument canvases for plots, previews and the log, replacing the old dark theme.
- Windows setup: `Install-Windows.bat` (Java 17+ check, optional Java 21 install via winget, Desktop and Start-menu shortcuts, `uninstall`), `ArcSim-Debug.bat`, `WINDOWS.md`, and the Maven wrapper (`mvnw`, `mvnw.cmd`) so the project builds without a separate Maven install.

### Fixed
- CFD math audit:
  - Body normal-force slope was divided by the Prandtl-Glauert factor; slender-body $C_{N\alpha}$ is Mach-independent, so the division is gone.
  - Launch-lug frontal area used the full lug diameter squared; it is now $\pi h^2/4$. Rail buttons use height times diameter.
  - Removed an invented rough-wall factor of $\min(1, 1.4/H)$ in the boundary-layer march.
  - Thwaites' first step now integrates $U_e^5 r^2$ over half the first interval, as the trapezoid rule requires.
  - Fin-sweep Cd used a fixed speed; it now uses the analysis airspeed.
  - Rounded fin leading edges now get the Barrowman/Hoerner pressure drag $(1-M^2)^{-0.417}-1$ times $\cos^2\Lambda_{LE}$; square edges stay at 0.8.
  - Fin friction is fully rough-turbulent when the layer is tripped and the Prandtl-Schlichting mixed formula otherwise.
  - OpenFOAM settings reader treated any non-`linear` scheme as first order; it now checks the token after `Gauss`.
- `ArcSim.bat` now finds Java through JAVA_HOME, PATH or the standard install folders, rejects Java older than 17 with a message instead of failing silently under javaw, forces UTF-8 file encoding, and has a `debug` mode that keeps errors visible. Saved with CRLF line endings.
- Help > Open Quickstart Guide showed an error on Windows, which has no default app for `.md` files; it now shows the guide inside Arc-Sim when no app can open it.
- Engine 1 summary CSV was written in the system code page (Windows-1252 on Windows); it is now always UTF-8.
- "Use Current Location" no longer tries to launch the macOS-only CoreLocationCLI on Windows and Linux.

## 1.2.0 (2026-11-08)

### Fixed
- Wind shear profile passed speed and direction to OpenRocket's `addWindLevel` in the wrong order (it takes altitude, speed, direction, stddev). Since commit aa3a38d (2026-07-30) every simulation that used the shear profile had an effective wind speed equal to the wind direction in radians (0 to 6.1 m/s), while the real wind speed only set a direction. Apogee therefore drifted with `windDir` (about 30 m between 0 and 350 degrees at 11 m/s) and barely responded to real wind speed. Results produced with the app after that commit are not valid and should be re-run: `Engine 3/..._20260802_173320`, `Engine 3/..._20260903_153133`, `Full Factorial/..._20260827_*`, and any solve made with the app after 2026-07-30.
- Gusts were different on every run: OpenRocket gives each wind level a fresh random seed and `setRandomSeed` never reaches them. Added `WindSeeder`, which pins them. Same inputs and seed now give a bit-identical flight.
- Sweep writer blocked forever if a worker thread died with an exception. It now stops, writes what it has, and rethrows the failure.
- Safe resume index only counted rows produced, not rows written, and was dragged back to the start of thread 0's chunk. Work is now handed out in blocks of 256 indices and the index advances only past blocks fully on disk. Cancelling also writes the results still in the queue.
- `GridAxis.count()` could yield a last value above `max` (0..8 step 5 gave 0, 5, 10) and turned a zero step into Integer.MAX_VALUE. It now floors, caps at `max`, and rejects invalid axes.
- Engine numbering in console output and `Main` usage text now matches the README.

### Added
- `grid_index` column in sweep Parquet output so partial and resumed runs can be merged.
- Calibrated runtime estimate: times 24 real simulations before a sweep and in the GUI Preview button, replacing the fixed 30 ms guess.
- `sweep_grid.properties` keys: `targetApogeeM`, `apogeeToleranceM`, `targetTimeS`, `timeToleranceS`, `baseSeed`, `maxHoursSafety`.
- 36 tests (`mvn test`), including regression tests for the wind-argument bug, the worker-failure hang, resume correctness, and run-to-run repeatability.

### Changed
- Default grid trimmed from 36,673,560 to 145,530 combinations: `windStdDev` (not read by the multi-level wind model) and `windDir` (under 0.05 m effect with launch-into-wind) default to one value. GUI presets are now Quick (675/site), Standard (72.8k/site), Fine (1.6M/site).
- `.gitignore` now excludes `.arc-sim-config.properties`, `target/` and `dependency-reduced-pom.xml`.
