# ARC-SIM

Rocket flight simulation and design toolkit, built on top of the OpenRocket core engine (RK4 integration, Barrowman aerodynamics). Three engines, a rocket builder, and a couple of utility tabs, all in one desktop app.

## Engines

1. *Full Factorial Sweep* — exhaustive grid sweep over wind, turbulence, temperature, pressure, launch rod angle and launch site (145,530 combinations by default). Outputs Parquet plus a CSV summary. Ranges, step counts, targets and named presets (Quick/Standard/Fine) are editable in the GUI or in `sweep_grid.properties`. Every row carries a `grid_index` column. If a run is cancelled or crashes partway, the summary gives a safe resume index and you can continue from it; the new file can be merged with the old one on `grid_index`. Before a run starts, the app times a few real simulations on your machine and prints a runtime estimate. A one-click PDF report is available once it finishes.
2. *Design Solver* — solves ballast mass, fin height, and parachute spill-hole radius against a target apogee/flight-time window, for one fixed atmosphere.
3. *Weather-Driven Design* — pulls live current or forecast weather, then chains the Design Solver and Geometry Exporter together with a local-conditions sensitivity sweep and margin fin-set generation (four margin conditions, solved in parallel, each against its own snapshot of the solved design). Also gets a one-click PDF report when it finishes.

## Utility tabs

Not simulation engines — no target/atmosphere inputs, no Run button:

- *Rocket Builder* — a from-scratch `.ork` editor built directly on OpenRocket core's component model. Tree editor for stages, nose cones, body tubes, transitions, fin sets, internal structure, recovery hardware, ballast — geometry/material/position fields per component, plus a live schematic preview and a live stability-margin readout (calibers, color-coded, updates as you edit). Any body tube or inner tube can be flagged as a motor mount and assigned a real motor from the bundled ~3,300-motor thrust-curve database (`Application.getThrustCurveMotorSetDatabase()`), or a custom one — hand-define a motor from designation/impulse/burn-time/mass specs (idealized trapezoidal thrust curve, exact impulse match) or import a real `.eng`/`.rse`/zipped thrust-curve file. Both register into the live motor database so a saved `.ork` referencing them reloads correctly within that session (custom/imported motors don't survive an app restart — re-define or re-import them if you need to reopen a rocket that uses one). Every material dropdown has a "+" to define a custom material by name and density, which then shows up everywhere for the rest of the session. Full undo/redo (Ctrl+Z / Ctrl+Y) across every edit — geometry, materials, motors, adding/removing/reordering components. New, never-saved rockets default their first Save into `OpenRocket/Rocket Builder/` next to the app, alongside the other tools' output folders. Saves plain `.ork` files usable anywhere else in Arc-Sim — component drag, mass, and small appendages (rail buttons, launch lugs, etc.) all flow straight into every engine's physics automatically, since Arc-Sim hands the real component tree to OpenRocket's own simulation engine. No special-casing needed, and none of it is faked.
- *Geometry Exporter* — exports an STL/OBJ mesh of the rocket's outer shape, including rail buttons and launch lugs as simple protruding boxes (a CAD sanity-check shape, not to spec). Its preview (and Weather-Driven Design's) skips internal mass callouts like ballast/altimeter/recovery hardware to keep the schematic clean — those still show up in Rocket Builder's preview.
- *Data Viewer* — sort/filter/highlight for browsing `.parquet`/`.csv`/`.xlsx` output.
- *CFD* — aerodynamics of the loaded rocket from two solvers (a fast panel / boundary-layer / vortex-lattice method and a finite-volume RANS solver written in the style of OpenFOAM's simpleFoam), a flow-field viewer, surface plots, drag and stability curves, fin design sweeps, a PDF report and OpenFOAM case export. See *CFD tab* below. It reads the `.ork` and does not change the other engines.

## Running several jobs

Jobs no longer queue behind one another. Each run gets a row along the bottom of the window (status, progress bar with count, elapsed time, ETA, Cancel), and up to *Run at once* jobs run together, two by default on small machines and four on larger ones. The setting is remembered. Log lines from concurrent jobs are prefixed with the job number. CFD runs keep their solver settings per thread, so two CFD jobs with different settings don't interfere.

## CPU limit

The *CPU* button in the status bar (it reads *CPU: all 10 cores* while off) opens the limit, which you can switch on and off at any time.

- *Use at most N cores* caps every engine's worker threads. The CFD solvers share one pool of N threads between all running jobs.
- Windows and Linux: tick the exact cores to run on, and the whole process is pinned to them (Windows process affinity, Linux `taskset`), a hard cap whatever the thread count.
- macOS: apps can't choose individual cores, so instead *Efficiency cores only* puts Arc-Sim in the background QoS band (`taskpolicy -b`), which Apple silicon runs on the efficiency cores and keeps off the performance cores.
- *Lower priority* (nice 10, or *below normal* on Windows) lets other apps win whenever they want the CPU. On macOS and Linux it lasts until Arc-Sim restarts, since raising priority again needs admin rights.

The settings are saved and applied again at start-up. New runs pick up a change; a run already going keeps the threads it started with.

## CFD tab

Two solvers share one input form (rocket, airspeed, altitude, temperature, surface roughness, boundary-layer state). Roughness defaults to the finish in the `.ork`; the ARC V2 parts are *Unfinished* (150 µm). FDM layer lines usually trip the boundary layer, so *Fully turbulent* is the default.

### Fast solver (seconds)

- Body pressure: Hess-Smith axisymmetric source panels (ring sources integrated numerically) with a cylindrical extension behind the base for the separated wake.
- Boundary layer: Thwaites (Rott-Crabtree axisymmetric form), Michel or roughness-Reynolds transition, then Head's entrainment method with Ludwieg-Tillmann skin friction and a Schlichting rough-wall floor. Body drag from the base momentum thickness by Squire-Young, base drag from Hoerner's correlation $C_{D,b} = 0.029/\sqrt{C_{D,fb}}$.
- Fins: horseshoe vortex lattice (8 chordwise x 20 spanwise) on the Prandtl-Glauert stretched planform, Barrowman body interference $K_{T(B)} = 1 + r/(s + r)$, $N/2$ effective fins, turbulent rough-wall friction with the form factor $1 + 2(t/c) + 60(t/c)^4$ and trailing-edge base drag.
- Normal force: slender-body nose and transition terms in Barrowman's volume form, fins from the lattice, Jorgensen crossflow lift at angle of attack.
- Outputs: Cd breakdown, $C_D(M)$ to the chosen Mach, $C_N(\alpha)$ and $X_{cp}(\alpha)$, launch and burnout stability margins (CG from OpenRocket's mass model), and the apogee of a vertical 1-DOF flight with the rocket's motor and the CFD drag curve, next to OpenRocket's own apogee.

### Finite-volume solver (minutes)

- Algorithm: steady incompressible SIMPLE or SIMPLEC (OpenFOAM's `consistent yes`) with collocated variables and Rhie-Chow face fluxes, kinematic pressure, deferred-correction linearUpwind, line Gauss-Seidel for momentum and turbulence, DIC-preconditioned CG for pressure.
- Turbulence: Spalart-Allmaras resolved to the wall (first cell sized for the chosen $y^+$), with the Aupoix-Spalart rough-wall extension ($d \to d + 0.03 k_s$) so the printed finish is felt.
- Mesh: body-fitted structured axisymmetric mesh in the blockMesh style, graded to the wall, refined at the tip, joints and base; the fin drag comes from a planar run of the fin section at the mean chord.
- Case files: with *Write the OpenFOAM case* ticked, the run first writes a complete simpleFoam case (`system/`, `constant/` with a 5° wedge `polyMesh`, `0/`) and then reads its controls back from those files, so edits to `controlDict`, `fvSchemes`, `fvSolution` or `transportProperties` change the built-in run. The same folder runs in OpenFOAM unchanged.
- *Export 3D snappyHexMesh Case* writes a full 3D case at an angle of attack: a watertight outer mould line STL (body of revolution plus solid fins with the real section), blockMesh background, surfaceFeatureExtract, snappyHexMesh with wall layers, simpleFoam with Spalart-Allmaras and forceCoeffs, plus `Allrun`. On Windows, run it in WSL or the `opencfd/openfoam-default` Docker image.

### Full 3D finite volume (hours)

Pick *Model: Full 3D, fins in the mesh* in the finite-volume box. (For one control fin turning on a wall, see *Fin Lab* below.)

- Mesh: the same body-fitted meridian grid, swept around the axis (`Mesh3D`). Every fin is a layer of solid cells whose angular width follows the fin section at each grid point, so the rounded leading edge, flat middle, tapered trailing edge and 0.6 mm blunt base are all in the mesh. At 0° it solves one fin's sector between symmetry planes (45° for four fins, forces times 8). At an angle of attack it solves the half rocket on one side of the pitch plane, with a freestream far field so the crossflow can pass. *3D fin roll* puts a fin in the pitch plane (+) or puts the pitch plane between fins (×).
- Solver (`Fv3Solver`): the same SIMPLE/SIMPLEC and Spalart-Allmaras as the axisymmetric solver, in Cartesian velocity, written cell by cell so every loop uses all CPU cores. The body stays resolved to the wall. The fins use the rough-wall log law, $U^+ = \ln(E y^+)/\kappa - \ln(1 + 0.3 k_s^+)/\kappa$, because a $y^+ = 1$ fin mesh needs cells a few microns thin across centimetres of open flow, and those stalled the pressure-velocity coupling. Convection is in the bounded form, Rhie-Chow runs along the centroid line, and gradients are Barth-Jespersen limited, which keeps the skewed cells at the nose tip and the fin edges stable.
- Size and time: the estimate under the model box gives cells, memory and hours from about 5 µs of one core per cell and iteration. Coarse sector: 0.67 M cells, 0.5 GB. Medium half rocket: 3.2 M cells, 2.4 GB. If Java does not have the memory, the run stops with a message before it starts. `ArcSim.bat` now lets Java use 70% of RAM; on the Mac start the jar with `java -XX:MaxRAMPercentage=70 -jar ArcSim.jar`.
- Views: *Flow Field* shows two meridian planes, the fin plane on top and the plane between fins (or the windward side) below, with the fins drawn solid. *Cross Section* shows a slice across the rocket at any station with the fins in section and crossflow arrows. *3D Surface* colours body and fins by the 3D surface Cp. Cp and Cf plots add the 3D meridian, the drag bars a 3D bar, and the CN plot the 3D point.
- Rail buttons and lugs are not meshed; their drag comes from the fast solver.

### Checks

| Check | Result |
|---|---|
| Laminar flat plate, $Re_L = 10^5$ | plate drag 3.6% above Blasius, local $C_f$ within 2 to 5% |
| Turbulent flat plate, $Re_L = 2 \times 10^6$ | plate drag 5.3% below Schlichting $0.455/(\log_{10} Re)^{2.58}$ |
| Sphere, panel method | minimum $C_p$ = -1.228 against the exact -1.25 |
| Vortex lattice, rectangular AR 3 | lift slope 2.7% below Helmbold, CP at 0.227 chord |
| ARC V2 vs OpenRocket 24.12 Barrowman, 50 m/s | $C_{N\alpha}$ 12.77 vs 12.50 /rad (+2.1%), CP 572.9 vs 573.8 mm, Cd 0.481 vs 0.457 (+5.3%), apogee 127.5 vs 128.4 m (−0.7%) |
| ARC V2 body at 50 m/s, smooth wall, built-in FV (15,000 iterations) vs OpenFOAM v1912 simpleFoam (14,000) on the same exported mesh | total Cd 0.3374 vs 0.3381 (0.2%), base 0.189 vs 0.190, viscous 0.146 vs 0.147 |
| Panel method vs finite volume, ARC V2 body | surface $C_p$ curves overlay along the whole body |
| Exported 3D case | snappyHexMesh 667k cells, checkMesh OK, simpleFoam runs |
| 3D solver, bare ARC V2 body, 45° sector (6 cells around) vs the axisymmetric solver on the same meridian grid, 6,000 iterations each | total Cd 0.3358 vs 0.3346 (+0.4%), viscous 0.1459 vs 0.1444, pressure 0.1898 vs 0.1902 |
| 3D solver, ARC V2 with fins, 4°, coarse half rocket, 150 to 600 iterations (not converged) | CN 1.28 to 1.35 against 0.935 from the fast solver: fins 0.83 to 0.89 against 0.75, body 0.44 to 0.51 against about 0.19; fin drag 0.17 to 0.19 against 0.157 |

The 3D runs above stopped well short of convergence because they ran on a 2-core test machine; on a 4-fin rocket the half-rocket case needs a few thousand iterations, which is hours on a desktop. Treat the 3D normal force as provisional until a converged run has been checked against the fast solver and OpenRocket. Base drag is the least certain number in every method. Steady RANS behind a blunt base converges slowly: both solvers needed about 10,000 iterations for the base value to settle (at 4,000 it is still about 2% high), so the default is 8,000 and the solver reports forces averaged over the last window. Hoerner's correlation, used by the fast solver, gives about a third of the RANS base drag for this body and OpenRocket sits between the two. Treat absolute Cd as good to about 15% and differences between designs as much more reliable.

### Fin Lab

*Fin Lab* is its own tab (package `com.arc.sim.fin`), the simulation side of the WYVERN fin study: the four sections (2.4 mm flat plate, 6% double wedge, NACA 0006, NACA 0012) on a right-triangular fin, 60 mm root, heights 20 to 40 mm, hinged at 45%, 11 m/s. It has two models.

*2D section* (minutes) turns one section about its hinge on a body-fitted O-grid (`OMesh2D`, `AerofoilSolver`). Defaults: 40 mm chord (the triangle's mean chord), hinge at 45% chord.

*3D fin on a wall* (tens of minutes to hours) solves the actual triangular fin on a reflection plane (`FinMesh3D`, `FinSolver3D`), so the tip vortex, the swept leading edge and any leading-edge vortex are in the flow. The fin turns about a hinge axis normal to the wall at 45% of the root chord.

Both use the same formulation. The mesh turns with the fin, and the equations are solved for the absolute velocity in the rotating frame: the frame rate $\omega = -\dot\delta$ gives a source $-\boldsymbol{\Omega}\times\mathbf{U}$, convective fluxes are taken relative to the grid velocity $\boldsymbol{\Omega}\times\mathbf{r}$, and the fin surface moves at $\boldsymbol{\Omega}\times\mathbf{r}$. The freestream is turned into fin axes, $U_\infty(\cos\delta\,\mathbf{i} + \sin\delta\,\mathbf{j})$. In 3D the rotation axis is normal to the wall, so the wall maps onto itself as the fin turns. Time stepping is BDF2 with PIMPLE outer iterations, SIMPLEC pressure correction with Rhie-Chow fluxes, and upwind convection with a Venkatakrishnan-limited linear correction.

Flow models:
- *Laminar*: the Navier-Stokes equations with no model.
- *Turbulent*: Spalart-Allmaras resolved to the wall, fully turbulent from the leading edge.
- *Transitional*: SA-BCM, the Bas-Cakmakcioglu algebraic transition model (SA production times an intermittency from a correlation on $Re_\theta$ and the freestream turbulence intensity; $\chi_1 = 0.002$, $\chi_2 = 0.02$, freestream $\tilde\nu = 0.02\,\nu$, per NASA's turbulence-modeling resource). The proposal's tunnel measures 1.2 to 1.8% turbulence.

2D details:
- O-grid out to 25 chords (40 on the fine meshes). Four presets, from 160 × 72 to 480 × 180.
- The far field carries a point vortex with the circulation enclosed by the domain (the vorticity integral, so the shed wake still inside counts in unsteady runs). This removes most of the finite-domain effect on lift.
- Panel-method reference (`PanelMethod2D`, Hess-Smith). Its hinge moment is extrapolated from 400 and 800 panels because the pressure integral converges slowly at sharp edges.
- Quick 3D estimate from the 2D slope (Helmbold).

3D details:
- Sheared H-grid. At every height the chordwise lines land on the local leading and trailing edges, and the grid surfaces next to the fin follow its faces, so the boundary layer is resolved on the fin directly.
- The fin interior is one layer of solid cells. Blunt edges (the flat plate's) are wall faces at its ends.
- The tip is cut where the local chord reaches 1.5 mm. That matters: a slender fin's lift scales with its span, so the cut costs about 4% of the potential-flow slope. The reference uses the same cut.
- Line Gauss-Seidel alternates between the fin-normal and spanwise directions (red-black), and the pressure PCG uses the same sweeps as a symmetric preconditioner.
- Three presets: about 78k, 215k and 600k cells. The status line shows the memory and a time estimate for the current settings.
- Base: reflection plane (slip, matching an image fin) or a no-slip wall.
- Reference: a vortex-lattice method (`VortexLattice`, horseshoe vortices with the wall image; Katz & Plotkin, ch. 12) for the same cut planform: $C_{N\alpha}$, hinge-moment slope, centres of pressure and spanwise loading.

Runs:
- *Run Static Sweep*: holds each deflection until the forces settle and averages them, then mirrors the polar (the sections are symmetric). Flow that sheds is re-averaged time-accurately and flagged. *All four sections* runs one job per section at once.
- *Run Active Motion*: sine, servo step at a set slew rate, or doublet, with the fin turning every time step. The reference is Wagner's indicial lift (R. T. Jones' fit) plus the apparent-mass terms (Theodorsen 1935). In 2D that is thin-aerofoil theory. In 3D the circulatory part is scaled to the vortex-lattice slope on the mean chord.
- Views:
  - *Flow Field*: 2D, the whole O-grid. 3D, a chordwise slice at mid-height, a crossflow slice at 80% of the root chord showing streamwise vorticity (the leading-edge and tip vortices), or the fin's suction-side $C_p$ in planform.
  - *Static Polar*, *Active Response* and *Spanwise (3D)*: loading and spanwise centre of pressure.
  - *Summary* gives forces in N and hinge moments in N·mm.
- CSV export of the polars and time histories.

| Check | Result |
|---|---|
| 2D laminar NACA 0012, $Re = 5000$, $\alpha = 0$ | $C_D$ 0.0551 against 0.0555 in the literature (−0.7%) |
| 2D SA NACA 0012, $Re = 6 \times 10^6$, $\alpha = 10°$, medium mesh | $C_L$ 1.096 against 1.091 from NASA's turbulence-modeling resource (+0.5%); $C_D$ 0.0141 against 0.0123 |
| 2D NACA 0012, $Re = 3.94 \times 10^6$, $\alpha = 0$, SA (fully turbulent) | $C_D$ 0.00888 against 0.0087 measured with a grit trip (Ladson, NASA TM-4074) (+2%) |
| Same, SA-BCM, Tu 0.1% | $C_D$ 0.0054 against 0.0066 measured with free transition (−18%: the model puts transition late here) |
| Theodorsen reference, $k$ = 0.2 and 0.5 | amplitude within 1.7% and phase within 0.8° of the exact Bessel-function solution |
| 2D NACA 0012 pitching about $c/4$, SA, $Re = 10^6$, $\pm 2°$, $k = 0.2$ | $|C_N/\delta|$ 4.60 /rad at +0.8°, against 4.66 at +4.5° from Theodorsen scaled to the CFD static slope |
| Same, $k = 0.5$ | 4.18 /rad at +29.1°, against 4.50 at +33.5° |
| Vortex lattice, Bertin & Smith example 7.2 (AR 5, 45° sweep) | 0.0601 /deg, the textbook value |
| Vortex lattice, delta wing AR 1 | 1.293 /rad, matching an independent implementation; below slender-wing theory (1.571) as it should be |
| 3D double wedge, H = 40 mm, laminar, coarse mesh, 5° | $C_{N\delta}$ 2.67 /rad against 2.64 from the vortex lattice (+1.1%) |
| 3D double wedge, H = 40 mm, laminar ($Re$ 44k on the root), medium mesh (215k cells), 0 to 15° | $C_{N\delta}$ 2.686 /rad against 2.644 from the vortex lattice (+1.6%), $R^2$ 0.9997. $C_N$ runs 2 to 5% above linear from 7.5° to 12.5° (a weak leading-edge vortex), back to linear at 15°. Coarse to medium at 5°: −1.2% |
| 3D NACA 0012, same conditions | $C_{N\delta}$ 2.250 /rad (−15% from the vortex lattice). $C_N$ at 2.5° is only 48% of linear: the low-Reynolds-number laminar dead band the 2D runs also show, now on the 3D fin |
| 3D hinge moment, both sections | $C_{h\delta}$ −0.40 (double wedge) and −0.30 (NACA 0012) /rad against −0.50 from the vortex lattice: the CFD puts the centre of pressure 1 to 2 mm closer to the hinge |

The dynamic 2D runs were checked for convergence inside each time step. At the defaults (8 PIMPLE iterations, continuity to $10^{-7}$), going to 20 iterations changes $|C_N/\delta|$ by 0.1%, while looser settings cut the amplitude by 5 to 12%. That's why the static sweeps, which march in pseudo-time with looser settings, switch to the tight ones when the flow sheds.

### Fin sweep

Ranges for root chord, tip chord, span and sweep (plus 3 or 4 fins) generate every combination. Each design gets the fast solver's drag curve, CN-alpha and CP, launch and burnout margins with the fin mass scaled by volume from the loaded fin set, and a 1-DOF apogee. Designs inside the margin band rank first, by closest apogee to the target, lowest drag or highest apogee. *Save Selected Design as .ork* writes a copy of the rocket with that fin set; the CFD output goes in `OpenRocket/CFD/` next to the rocket file.

## Wind noise and repeatability

Wind gusts come from OpenRocket's pink-noise model and are random. ARC-SIM fixes the seed so results can be reproduced:

- The sweep derives one seed per grid index from `baseSeed` in `sweep_grid.properties`, so a sweep gives the same numbers every time, on any thread count, and a resumed run matches the original for the same indices.
- The Design Solver and Weather-Driven Design use one fixed seed, which keeps their objective function smooth enough for the solver to converge to 0.1 m.
- The local-conditions sweep draws a fresh seed per sample on purpose.

At 30% turbulence and 5 m/s wind, different seeds move apogee by about 6.5 m (standard deviation, 20 seeds, CSWARCMOD1E), far more than the 0.25 m sweep tolerance. Treat a single seeded pass/fail at high turbulence as one draw of the weather, not a probability.

`windStdDev` is accepted for compatibility but the multi-level wind model does not read it; gust strength comes from `turbulencePct`. `windDir` changes apogee by under 0.05 m because the rod points into the wind, so both axes default to a single value.

## Building and testing

`mvn test` runs 77 tests (unit tests, the CFD and Fin Lab validation cases, and end-to-end sweep runs on a 12-combination grid; the physics and sweep tests need `OpenRocket/CSWARCMOD1E.ork` and skip themselves if it is missing). `mvn package` builds the shaded jar.

## Settings file

`.arc-sim-config.properties` holds your weather API key and absolute paths. It is in `.gitignore`; do not commit it.

## ARC V2 CAD template

The Onshape model `ARC_V2_1` (STEP AP242, nose cone, upper tube, mid section, lower body, motor mount, retainer cap, four fins) is the default shape for the 3D views in Engines 2 and 3, the Geometry Exporter and the Rocket Builder. Each preview has an *ARC V2 CAD model* checkbox, and the generators carry their own (*Mesh source* in the Geometry Exporter form, *CAD export mesh* in Engine 3's Output group), so the STL/OBJ files, including Engine 3's main design and margin fin sets, come from whichever source is ticked when the run starts; one setting (`mesh.source` in the app config) drives all four, and unchecking it returns the generated revolve-and-extrude mesh. The preview is software rendered (`MeshRenderer`: depth-buffered, smooth shading with creases kept, 2 × 2 supersampling at rest and full speed while dragging). Drag to rotate, right-drag or Shift-drag to pan, wheel to zoom at the cursor (up to 24 ×), double-click to reset.

- *Template rocket.* `OpenRocket/ARC_V2_template.ork` is CSWARCMOD1E loaded through the OpenRocket API and edited to the CAD: airframe lengths and radii, ellipsoid nose, trapezoid fins (130 / 55.2 mm chords, 55 mm sweep, 70 mm span), motor mount seated 12 mm forward of the aft face, 10.5 mm motor overhang. Motor configurations, parachute, shock cord, eggs, altimeter and the 132 g ballast come from MOD1E unchanged. Rocket Builder's New Rocket starts from this file.
- *Masses and print material.* Each part starts as CAD volume times PLA Basic density, $\rho = 1.24\ \mathrm{g/cm^3}$ (Bambu Lab, PLA Basic Technical Data Sheet V2.0, ISO 1183), which sums to 332.8 g. Every part is then scaled so the printed parts total the weighed print of the chosen material: *PLA Basic 306 g* (scale 0.9196, effective 1.140 g/cm³) or *PLA Aero 180.6 g* (scale 0.5427 on the raw CAD mass, effective 0.673 g/cm³, which is 0.590 of the Basic print). Bambu lists Aero print density at 0.55 to 1.05 g/cm³ for a 1.21 g/cm³ filament (PLA Aero TDS V4.0), so the Aero figure sits inside the foaming range. Electronics, ballast, motor and recovery gear are not in these totals. Each printed part carries a mass and CG override in the template. The calibration keys (`measuredPrintedMassG`, `measuredPrintedMassAeroG`) are in `src/main/resources/cad/arc_v2_parts.json`.
- *Choosing the material.* Two templates ship: `OpenRocket/ARC_V2_template.ork` (PLA Basic) and `OpenRocket/ARC_V2_template_aero.ork` (PLA Aero). Every engine's rocket-file row has an *ARC V2 template* button that fills in either one. The preview panels have a material box that sets the mass shown and what Rocket Builder's New Rocket starts from (`print.material` in the config). With the F15 and MOD1E's 132 g ballast the still-air apogee is 123.4 m in Basic and 192.6 m in Aero.
- *Transition.* OpenRocket has no S-curve shape; an ogive with parameter 0.026 fits the CAD profile to 0.54 mm RMS.
- *When the CAD is used.* Only if the loaded rocket has the template airframe (nose, tube, transition, tube; section lengths within 0.75 mm, radii within 0.4 mm). Anything else falls back to the generated mesh and the preview says why. Fins always follow the loaded fin set (root, tip, sweep, span, rotation).
- *Regenerating.* `java -cp target/classes:<classpath> com.arc.sim.CadTemplate <MOD1E.ork> <out.ork> [basic|aero] [massScale]`. A `massScale` multiplies on top of the 306 g calibration.
- *Performance note.* Neither print reaches the 243.84 m (800 ft) target on the F15 with the 132 g ballast; Aero is much closer (192.6 m) and has the headroom to get there once the ballast is trimmed.

## Running it

Double-click `ArcSim.app` or `ArcSim.command` (Mac, unsigned — right-click > Open the first time to approve it) or `ArcSim.bat` (Windows). Needs Java 17+, nothing else to install. Self-contained: settings live in a hidden file next to the jar, file dialogs always start in the app's own folder, and per-tab field values (rocket paths, targets, output folders) persist across launches. First launch shows a one-time setup dialog for an optional weather API key.
