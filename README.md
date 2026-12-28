# ARC-SIM

Rocket flight simulation and design toolkit, built on top of the OpenRocket core engine (RK4 integration, Barrowman aerodynamics). Three engines, a rocket builder, a component library and a couple of utility tabs. Runs as a desktop app or, with the same features, in a web browser on the same computer (browser mode).

## Engines

1. *Full Factorial Sweep* — exhaustive grid sweep over wind, turbulence, temperature, pressure, launch rod angle and launch site (145,530 combinations by default). Outputs Parquet plus a CSV summary. Ranges, step counts, targets and named presets (Quick/Standard/Fine) are editable in the GUI or in `sweep_grid.properties`. Every row carries a `grid_index` column. If a run is cancelled or crashes partway, the summary gives a safe resume index and you can continue from it; the new file can be merged with the old one on `grid_index`. Before a run starts, the app times a few real simulations on your machine and prints a runtime estimate. A one-click PDF report is available once it finishes.
2. *Design Solver* — solves ballast mass, fin height, and parachute spill-hole radius against a target apogee/flight-time window, for one fixed atmosphere. Saves the solved `.ork` and exports every part of the solved design as its own STL and OBJ (see *CAD parts* below).
3. *Weather-Driven Design* — pulls live current or forecast weather, then chains the Design Solver and Geometry Exporter together with a local-conditions sensitivity sweep and margin fin generation (four margin conditions, solved in parallel, each against its own snapshot of the solved design; each margin condition exports one fin, laid flat for printing). The main design is exported whole and as separate parts. Also gets a one-click PDF report when it finishes.

## Utility tabs

Not simulation engines — no target/atmosphere inputs, no Run button:

- *Rocket Builder* — a from-scratch `.ork` editor built directly on OpenRocket core's component model. Tree editor for stages, nose cones, body tubes, transitions, fin sets, internal structure, recovery hardware, ballast — geometry/material/position fields per component, plus a live schematic preview and a live stability-margin readout (calibers, color-coded, updates as you edit). Any body tube or inner tube can be flagged as a motor mount and assigned a real motor from OpenRocket's thrust-curve database (1,452 curves for 1,088 motors in OpenRocket 24.12, plus anything in the `motors/` folder), or a custom one — hand-define a motor from designation/impulse/burn-time/mass specs (idealized trapezoidal thrust curve, exact impulse match) or import a real `.eng`/`.rse`/zipped thrust-curve file. Imported files are copied into `motors/` next to the app and load again at every start, so a saved `.ork` that uses one reopens correctly; hand-defined motors still last only for the session. Every material dropdown has a "+" to define a custom material by name and density; it is saved in `arc-sim-library.json` and shows up everywhere. Parachute and shock-cord editors have a *From catalog* row, printed parts have a *3D print* row that sets the material from a print profile, and the *Library* menu opens an ARC design, applies a print profile to every printed part, or swaps the payload. Full undo/redo (Ctrl+Z / Ctrl+Y) across every edit — geometry, materials, motors, adding/removing/reordering components. New, never-saved rockets default their first Save into `OpenRocket/Rocket Builder/` next to the app, alongside the other tools' output folders. Saves plain `.ork` files usable anywhere else in Arc-Sim — component drag, mass, and small appendages (rail buttons, launch lugs, etc.) all flow straight into every engine's physics automatically, since Arc-Sim hands the real component tree to OpenRocket's own simulation engine. No special-casing needed, and none of it is faked.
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

### Live Launch

The CFD tab now has two sub-tabs, *Rocket* (everything above) and *Live Launch*. *Live Launch* flies the loaded `.ork` in OpenRocket, then runs a CFD frame at every interval of the flight (0.25 s by default) and at each flight event: rail clear, burnout, ejection, deployment, apogee and landing. Where the airspeed moves fast it adds frames until no two neighbouring frames of the same model differ in airspeed by more than 8% (of the larger airspeed, or of a quarter of that model's peak, whichever is more, so the first few m/s off the pad don't eat a dozen solves). On `CSWARCMOD1E.ork` that is 183 frames: 49 on the rocket, 132 under the parachute, with 21 of the rocket frames packed into the first 1.4 s of the boost. Frames play back on a trajectory view (altitude against downrange at equal scale, rocket icon pitched to the flight angle, flame while thrust is above 0.5 N, parachute icon after deployment) beside the flow field of the current frame. A timeline under both shows the flight phases, the events, and which frames are solved; click or drag it to seek. The body, the fin section and the canopy are solved on separate threads (up to the *CPU Limit* setting). Each keeps its own warm-start chain in time order, so a frame's answer does not depend on how many cores ran it. The canopy chain starts from one cold solution at deployment and, when cores are free, splits the rest of the descent into blocks that each warm-start from it. With *Follow the solver while it runs* on, playback moves to the end of the unbroken run of solved frames from launch, so it steps forward even though frames finish out of order. *Plots* shows Cd, drag force, altitude and airspeed against time with OpenRocket alongside, and *Export Frames CSV* writes `OpenRocket/CFD/live_launch_frames.csv`.

*Flight View* puts the vehicle inside its CFD field. It uses the same heatmap as the *Rocket* tab's flow-field viewer (velocity magnitude, axial velocity, pressure coefficient or eddy-viscosity ratio, on the same colour scales, with contour lines and optional streamlines), mirrored about the axis and rotated onto OpenRocket's flight angle. Up to deployment the rocket is drawn from the `.ork` at that angle, with the flame while the motor burns. From deployment it is the inflated canopy, with the shroud lines and the rocket hanging below. Between two solved frames on the same mesh the field is blended linearly in time, so the heatmap changes continuously as the launch plays. The view prints the blend weights and the two frame times, and it never blends across a frame that has not been solved yet. Each screen pixel keeps its mesh cell and bilinear weights, so recolouring for a new blend weight costs one pass over the raster.

Moving tracers ride on top. They follow the frame's cell velocity, rescaled to the current airspeed and slowed by the factor the view prints (about 20× under the parachute, 40× to 50× in boost). In the boundary layer and wake each tracer also takes a random walk with diffusivity equal to the local eddy viscosity $\nu_t$, which is how the RANS solution models the turbulent mixing it does not resolve. The mouse wheel zooms in on the vehicle (up to 12×) and a double-click resets. The ground scrolls into view on the pad and over the last few metres before touchdown, when the view zooms out to the whole system.

Each frame uses one of two models.
- Rail, boost and coast: the axisymmetric finite-volume solver on the body at the frame's airspeed (OpenRocket's Mach times speed of sound, times $\cos\alpha$), with density and viscosity from the frame's atmosphere (Sutherland's law) and the `.ork` finish as sand-grain roughness (Aupoix-Spalart rough-wall SA; 150 µm on `CSWARCMOD1E.ork`). The fins are solved as the planar fin section at the mean aerodynamic chord, the same case the *Rocket* tab runs, with the leading edge resolved to a small fraction of its radius and the roughness starting where the leading-edge circle ends (see `docs/PHYSICS_AUDIT.md` §9 and §10); lugs and rail buttons come from the fast model. The first frame starts cold. The rest start from the previous frame's field rescaled to the new speed: with $r = U_\text{new}/U_\text{old}$, velocity, face flux, $\tilde\nu$ and $\nu_t$ scale by $r$ and pressure by $r^2$. A frame stops when the mean Cd over the last 100 iterations differs from the 100 before by less than 0.05% and its total x-momentum imbalance is under 5% of its drag; the second test matters for the canopy, whose wall force settles long before its wake does. The force on the rocket uses the dynamic pressure of the axial speed the CFD solved.
- Deployment to landing: the inflated canopy as a thin shell of revolution, open at the mouth, so the air inside the canopy is solved along with the wake. The inflated diameter is $D_p = 0.70\,D_0$ (flat circular canopies run $D_p/D_0 = 0.67$ to $0.70$ in Knacke, *Parachute Recovery Systems Design Manual*, NWC TP 6575, 1991), and the crown is a half ellipsoid $0.6\,R_p$ deep with an optional spill hole at the apex. The mesh hugs the outer crown, and the cloth is a band of solid cells at least $0.02\,R_p$ thick and never less than about 1.6 cells across, so it is watertight on any mesh (a test walks 60 paths through it). The domain is sized in canopy radii (8 upstream, 24 in the wake, 10 to the far field). The panel reports Cd on the projected area and on the flat area $\pi D_0^2/4$, which is how OpenRocket and manufacturers quote it. *Canopy model* switches back to the older closed-body canopy.
- Canopy opening: the canopy fills over Knacke's fill time $t_f = n\,D_0/V_s$ with $n = 8$ for a solid flat circular canopy, its drag area growing as $(t/t_f)^6$ (the solid-cloth exponent in NSWC TR 86-142). Eight frames fall inside the fill, at 0.5, 0.6, 0.7, 0.8, 0.85, 0.9, 0.95 and 1.0 of $t_f$, which puts them at 1.6%, 4.7%, 12%, 26%, 38%, 53%, 74% and 100% of the full drag area, and the opening load in each is the CFD canopy drag times that fraction. Set the fill constant to 0 for OpenRocket's instant opening.

Pad frames and frames below 2 m/s airspeed are shown as still air.

#### Base drag, and why it is anchored

Steady RANS over-predicts the suction behind a blunt base, because it cannot shed the unsteady vortices that pump the base region in a real wake. To size the error, this solver was run on the body Rigas, Oxlade, Morgans and Morrison measured at Imperial College ("Low-dimensional dynamics of a turbulent axisymmetric wake", *J. Fluid Mech.* 2014): a blunt-based body of revolution, $D$ = 196.5 mm, $L/D$ = 6.48, $Re_D = 1.88\times10^5$, turbulent at separation, meshed with the rocket recipe. They measured a nearly uniform base $C_p$ of about $-0.11$ to $-0.12$; the solver gives $-0.240$ on the coarse mesh and $-0.221$ on the medium one. The rocket at 4.5 s flies at $Re_D = 1.85\times10^5$, so the same factor applies: with *Anchor base pressure to wind-tunnel data* on (the default), each frame's base drag is scaled by $-0.117/C_{p,\text{CFD}}$ for its mesh (0.49 coarse, 0.53 medium). The raw base drag is logged beside the anchored value and exported in the CSV. For reference, OpenRocket uses $C_{p_b} = -(0.12 + 0.13M^2)$ on the full base (`BarrowmanCalculator.calculateBaseCD`), which happens to sit on the measured value, and Hoerner's correlation $C_{D_b} = 0.029/\sqrt{C_{D_f}}$ gives about 0.07 here, which is too low for this body.

#### Re-flying the trajectory with the CFD drag

Once every frame is solved, the flight is flown again in a point-mass 3-DOF model (`CfdTrajectory`): thrust and mass from OpenRocket's run against time, air density from its run against altitude, and its logged wind projected on the downrange axis and averaged in 5 m altitude bands (OpenRocket forms airspeed as velocity plus its wind vector, so the air moves against that vector). The rocket rides the rail, then flies with its thrust along OpenRocket's logged attitude during the burn and its drag along the relative wind, and the canopy deploys at OpenRocket's deployment time, since an ejection charge fires on a timer. RK4 at 5 ms. Flying OpenRocket's own Cd through this model lands within 1.5% of OpenRocket's 6-DOF apogee and flight time, which is the model's own error. The *Results* tab lists OpenRocket, the 3-DOF with OpenRocket's Cd, the 3-DOF with the CFD drag, and OpenRocket's figures scaled by the CFD/OpenRocket ratio from the same 3-DOF model, which cancels most of that error.

#### Results on `CSWARCMOD1E.ork`

Wind 3 m/s, 15 °C, 1013 mbar, coarse mesh, defaults: 183 frames in 22.7 minutes on 2 cores (the cold body and fin frame 468 s for 12,300 iterations, warm rocket frames 20 to 28 s of solver time split over the two threads, the cold canopy frame 442 s for 21,000 iterations, warm canopy frames about 5 s). The previous default, a frame a second, solved 45 frames in 18.8 minutes on one thread. Denser frames did not move the integrated answers: apogee, descent rate, flight time and peak opening load agree with the 45-frame run to the last digit shown, which says the drag curve between the old frames was already close to linear in time. What they add is a resolved low-speed end of the boost (Cd 0.448 at 8.1 m/s on the rail, which the old schedule never sampled) and a twelve-point opening curve.

| Quantity | Live Launch CFD | OpenRocket |
|---|---|---|
| Ascent Cd, rail clear to apogee | 0.422 to 0.439 (0.448 at 8.1 m/s on the rail) | 0.436 to 0.445 |
| Body friction (rough wall) | 0.180 to 0.192 | |
| Base drag | 0.083 to 0.085 anchored (raw CFD 0.170 to 0.174) | 0.122 |
| Fins (fin-section CFD) plus lugs and buttons | 0.153 to 0.160 | |
| 18 in. canopy $C_{D0}$, on the flat area | 0.782 to 0.785 (1.60 projected) | 0.80 |
| Opening load at 12%, 26%, 53%, 74%, 100% of the drag area | 2.8, 6.0, 11.6, 15.5, 19.5 N; peak 19.7 N (Knacke fill, $t_f$ = 0.207 s) | 25.2 N, instant opening, same 3-DOF model |
| Apogee | 207.2 m in 3-DOF; 210.2 m as OpenRocket × CFD ratio | 208.3 m (6-DOF); 205.3 m (3-DOF) |
| Descent rate, last 30% of the descent | 7.81 m/s | 7.73 m/s |
| Flight time | 35.0 s in 3-DOF; 35.3 s as OpenRocket × ratio | 35.2 s |

Under the parachute OpenRocket counts only the canopy's drag (`BasicLandingStepper.computeCD`), so both descent rates are canopy-only.

#### Validation

| Case | This solver | Measured |
|---|---|---|
| Hemispherical cup, open side into the flow, $Re = 1.3\times10^5$ | 1.587 | 1.42 (Hoerner, *Fluid-Dynamic Drag*) |
| Hemisphere, flat face forward | 1.376 | 1.17 (Hoerner) |
| Flat disk | 1.42 | 1.17 (Hoerner) |
| Flat circular canopy $C_{D0}$, shell model, 0.6 R crown, coarse / medium / fine grid | 0.783 / 0.787 / 0.792 | 0.75 to 0.80 (Knacke) |
| Blunt-based body of revolution, base $C_p$, coarse / medium | $-0.240$ / $-0.221$ | about $-0.117$ (Rigas et al. 2014) |
| 3-DOF re-flight with OpenRocket's Cd: apogee, flight time | 205.3 m, 34.9 s | 208.3 m, 35.2 s (OpenRocket 6-DOF) |

Every model in this pipeline was also checked against closed-form solutions, conservation laws, flat-plate correlations and grid and iteration convergence; the checks, the defects they found and the fixes are in [`docs/PHYSICS_AUDIT.md`](docs/PHYSICS_AUDIT.md).

The bluff-body cases run 12 to 21% high, which is steady RANS's known bias. The canopy is left as computed, since the whole canopy lands inside Knacke's measured range. The base is anchored because its error is a factor of two, and there is a measured case at the rocket's Reynolds number.

Limits:
- Each frame is quasi-steady: a converged flow at that instant's speed, with no unsteady or added-mass effects.
- No exhaust plume. During the burn the base carries power-off base drag, as in OpenRocket, which overstates it.
- The body is axisymmetric at zero angle of attack. Weathercocking on the rail and any coning are not in the flow field, though $\cos\alpha$ sets the axial speed.
- The canopy is rigid at its fully inflated shape; during the fill the drag area follows Knacke's law but the field drawn is the open canopy's. There is no overinflation, so the peak opening load is a lower bound (the canopy's mass ratio, 0.114, is close to the infinite-mass regime). The cloth is impermeable, and the shroud lines and the rocket hanging below are not in the mesh.
- The canopy $C_{D0}$ moves 1.2% across three grids without settling into the asymptotic range; treat it as uncertain by at least that much.
- The 3-DOF re-flight takes the CFD drag at the frames' (OpenRocket's) airspeeds. Cd changes little with Reynolds number here, so one pass is enough.

### Fin Lab

*Fin Lab* is its own tab (package `com.arc.sim.fin`), the simulation side of the WYVERN fin study: the four sections (2.4 mm flat plate, 6% double wedge, NACA 0006, NACA 0012) on a right-triangular fin, 60 mm root, heights 20 to 40 mm, hinged at 45%, 11 m/s. It has two models.

*2D section* (minutes) turns one section about its hinge on a body-fitted O-grid (`OMesh2D`, `AerofoilSolver`). Defaults: 40 mm chord (the triangle's mean chord), hinge at 45% chord.

*3D fin on a wall* (tens of minutes to hours) solves the actual triangular fin on a reflection plane (`FinMesh3D`, `FinSolver3D`), so the tip vortex, the swept leading edge and any leading-edge vortex are in the flow. The fin turns about a hinge axis normal to the wall at 45% of the root chord.

Both use the same formulation. The mesh turns with the fin, and the equations are solved for the absolute velocity in the rotating frame: the frame rate $\omega = -\dot\delta$ gives a source $-\boldsymbol{\Omega}\times\mathbf{U}$, convective fluxes are taken relative to the grid velocity $\boldsymbol{\Omega}\times\mathbf{r}$, and the fin surface moves at $\boldsymbol{\Omega}\times\mathbf{r}$. The freestream is turned into fin axes, $U_\infty(\cos\delta\,\mathbf{i} + \sin\delta\,\mathbf{j})$. In 3D the rotation axis is normal to the wall, so the wall maps onto itself as the fin turns. Time stepping is BDF2 with PIMPLE outer iterations, SIMPLEC pressure correction with Rhie-Chow fluxes, and upwind convection with a Venkatakrishnan-limited linear correction.

The *Flow Field* tab keeps the frames of the last eight runs, 2D and 3D, in its *Run* picker. Picking one switches the viewer to the 2D section or the 3D fin as needed, and keeps playing if it was playing. Switching the *Model* between 2D and 3D also brings up the latest run of that kind.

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

### Wind Tunnel

The WYVERN bench tunnel, simulated (`WindTunnel`, a Java version of the fin study's `wt_sim.py`, `bench.py` and `vlm.py`): 4:1 contraction, 100 x 100 x 175 mm test section, one 60 mm root fin on the floor panel, a servo cradle on two 1 kg load cells 60 mm apart, an AS5600 on the hinge and a 1:10 water manometer.

- *The air*: a vortex lattice of the triangle and its image in the floor, scaled by the section's own 2D slope through Helmbold's equation; Polhamus vortex lift for the leading-edge suction each section loses (all of it for the wedge, 10% for NACA 0012); a floor boundary layer; and for round noses, less lift within a few degrees of zero at low Reynolds number. Predicted control authority over +/-10 degrees is within 0.7% of the study's own numbers for all 20 fins (`WindTunnelTest`).
- *The bench*: servo gain, trim and 0.45 to 0.75 degrees of backlash, cell noise, creep, hysteresis and crosstalk, zero drift, 1.2 to 1.8% turbulence, a manometer read to half a millimetre, and 1.5% print-to-print scatter, drawn once for each *Bench number*. *Perfect bench* turns them off. The two cells go through the study's pulley calibration and tare, so a sweep lands a percent or two off the prediction, as a real one would.
- *Run Sweep* (-15 to +15 degrees and back in half-degree steps), *Speed Test* (55 to 100% fan), *Test All 20 Fins* (two prints, both ways, check fin first and last in every session). The blockage correction is part of the reduction.
- *Add Log* reads the CSV the real balance sends (`wt_balance_daq`, the lines starting with R) and plots it beside the prediction. Name the fin in the file or its name, like `DW-H25-P2`. *Save CSV* writes the same columns; files the tab makes start with SIM_ and say SIMULATED on their first line. They are not measurements.

### Fin sweep

Ranges for root chord, tip chord, span and sweep (plus 3 or 4 fins) generate every combination. Each design gets the fast solver's drag curve, CN-alpha and CP, launch and burnout margins with the fin mass scaled by volume from the loaded fin set, and a 1-DOF apogee. Designs inside the margin band rank first, by closest apogee to the target, lowest drag or highest apogee. *Save Selected Design as .ork* writes a copy of the rocket with that fin set; the CFD output goes in `OpenRocket/CFD/` next to the rocket file.

- *Component Library* — motors (search, thrust curve, import, ThrustCurve.org sync), 3D-print filaments and print profiles with a density calculator, materials, parachutes, shock cords, payload presets and the bundled ARC designs. See below.

## ARC score and its +/-

Every leaderboard has an *ARC score* column: |apogee - target| in feet plus 4 points per second the flight time falls outside the window, lower is better (2027: 800 ft, 37-40 s, so 812 ft and 41.5 s score 12 + 6 = 18). Full Factorial Sweep scores against its target +/- tolerance, the Design Solver and Weather-Driven Design against their apogee target and time window.

When a run ends, the top 5 rows are flown again 12 times each, with other gust draws and the average wind scaled by a normal factor (sd 10%, clipped at 2 sd), and the cell turns into mean +/- one standard deviation, e.g. `6.8 +/- 4.1`. Before that it shows the row's own single-flight score. Design Solver's result box reports the best design's +/-, and Weather-Driven Design prints the score spread across all its weather samples. The +/- is weather only: build-to-build variation (motor impulse, real mass) adds on top. Cancelling skips the re-flights.

## Launch Day (phone)

A phone opening the site gets just the *Launch Day* page (on a computer it's the last tab; *Full app* on the phone switches back; `/#launchday` forces it). It is meant for the field:

1. Pick the rocket (your files or the ARC designs), the motor (*As in the rocket file*, or search the motor library by name with an 18 / 24 / 29 mm filter and tap one) and its ejection delay, and type the weighed mass, ready to fly with that motor and the eggs. The difference from the file's launch mass goes into the ballast components, so predictions start from the rocket as built.
2. Pick the field or *Here (use GPS)*, and *Pull weather here*, or type wind, gust, direction, temperature, pressure and rail tilt.
3. *Check this flight* (8, 12 or 20 flights per prediction, about 20-40 s).

It answers with the ballast to add or remove for the altitude target (bisection on the mean apogee of a fixed set of flights), the predicted ARC score, apogee and flight time as mean +/- sd, how often the time lands in the window, where it lands (distance and compass direction, with a small compass), speed off the rail, stability at rail exit, and a go / no-go list: wind against the NAR 20 mph limit, rail exit speed (15 m/s), stability (1.0 cal minimum, a caution above 3 cal in wind), the time window, parachute deployment speed (with the delay that would put it at apogee) and landing speed for the eggs. The rocket needs a mass component named as ballast for the ballast answer; one in the nose cone is used first.

*Windy-day card.* *Work out the card* flies the rocket in calm, 5, 10, 15 and 20 mph at several nose weights and keeps the answer on the phone. At the pad, type the wind measured there: it shows how many nickels to add or take out, the height and time to expect, and go, go with care, or no-go. It needs no signal by then. Make it again if the motor, chute or weighed mass changes. Cautions that hold in calm air too are listed apart, since they are about the rocket.

## Flight logs and calibration

OpenRocket's drag and a parachute's catalogue Cd are both estimates; a printed airframe with rough layer lines, a rail button or a canopy that doesn't open fully moves the real flight off the prediction. The *Flight Logs* tab fits the simulation to an altimeter log so every later prediction starts from how the rocket actually flew.

1. Pick the rocket as flown: the .ork, the motor and delay (*Pick motor...* in the options), and the weighed launch mass (the difference goes into the ballast, as on Launch Day).
2. Enter that day's site and weather.
3. Pick the log (*Browse...* lists your files, and *Upload from this computer...* takes a CSV or text file). The delimiter, header, columns and units are read from the file: time in s, ms or µs; altitude in ft or m; or pressure in Pa, mbar, kPa, inHg or psi when there is no altitude column (converted with the ISA barometric formula from the pad pressure). Pre-launch samples are found and dropped, the pad becomes zero, and the log's apogee, descent rate (least-squares slope between 60% and 10% of apogee height), flight time and top speed are shown. When the altitude column doesn't name its unit, the fit reads it as whichever of feet or metres lands closer to the simulation and says so. Every guess can be changed in the column and unit boxes.
4. *Fit Drag + Parachute*. The drag factor scales OpenRocket's drag coefficient through boost and coast (a simulation listener on the aerodynamic forces) and is found by regula falsi on ln(apogee) against ln(factor) over three fixed gust draws. The parachute factor scales every parachute's Cd and is fitted to the descent rate, which goes as 1/sqrt(Cd). The chart overlays the log, the simulation as drawn and calibrated; the table compares apogee, descent rate, flight time, RMS altitude error and the flight's ARC score.
5. *Save to Notebook*. With *Use it for this rocket* ticked, the factors are saved as `<rocket>.flightcal.json` beside the .ork, and from then on every engine and Launch Day fly that rocket calibrated (their output says so). Rocket-option copies and Design Solver's solved designs carry the file along. A web user's fit of a shared ARC design goes into their own `Flight Logs/` folder with a copy of the design. *Remove Calibration* deletes the file; Launch Day also has a tick box to fly as drawn. The CFD tab always uses OpenRocket's own drag, since checking it is the point.

The drag factor's +/- is printed for a 1% altimeter error. Apogee is not very sensitive to drag on these rockets (on MOD3B, +30% drag costs about 5% of apogee), so a 1% altitude error moves the factor about 5%. Fitting two or three flights and comparing their factors in the notebook is the honest way to read it. If the fit hits its limits (drag x0.4 to x3, parachute x0.25 to x4) the mismatch is almost surely something else: the mass, the motor, the delay, the wind, or the log's units.

The notebook (`Flight Logs/notebook.json`, with a dated copy of each log) lists every fit: rocket, motor, mass, logged apogee and time, the ARC score that flight earned, what the drawing predicted, the two factors and your notes.

## Checking a rocket (Rocket Builder, browser)

The Rocket Builder's toolbar in browser mode has four buttons that work on the rocket as it is in the editor (with its flight-log calibration, if it has one). Each asks for the conditions first and remembers them.

- *Fly It*: one flight; apogee, flight time, the ARC score, top speed and Mach, peak acceleration, rail exit, deployment and touchdown speeds, the ejection delay that would open the parachute at apogee, and the altitude curve.
- *Check Rocket* (`SafetyCheck`): a go / caution / no-go list in three groups.
  - ARC 2027 rules (rules rev. 7/15/26):
    - 650 g at liftoff and 650 mm long.
    - Body tubes: one section at least 66 mm OD and 300 mm long, the others at least 9 mm different.
    - F class or lower, 80 N-s in total.
    - A parachute and a shock cord.
    - Two eggs of 55-63 g (mass components named "egg").
    - 6 ft of launch guide.
  - Flight: thrust-to-weight (average thrust, and on the rail), rail exit speed, stability at the rail and its lowest point above 15 m/s, top speed, Mach, peak dynamic pressure and acceleration.
  - Structure:
    - Fin flutter: the NACA TN 4197 boundary as simplified in Apogee *Peak of Flight* #291, $V_f = a\sqrt{G \,/\, \frac{1.337\,AR^3 P(\lambda+1)}{2(AR+2)(t/c)^3}}$, evaluated at every point of the climb with that point's speed of sound and pressure, and reported as the smallest ratio of flutter speed to airspeed (go at 1.5 or more).
    - The opening shock at deployment: steady drag at the deployment speed times 1.5.
    - The shock cord against its rated strength and the rocket's length.
    - Touchdown speed against the eggs.
- *Mass Budget*: OpenRocket's component mass analysis at launch, largest first, with each part's share and CG, mass overrides marked, and a bar against 650 g.
- *Compare Motors* (`MotorCompare`): flies the rocket on every ARC-legal motor in production that fits its mount. Each motor uses its standard delay nearest the one that would open the parachute at apogee, and the list is ranked by ARC score. *Put Selected Motor In the Rocket* puts the chosen one in. The score uses today's ballast, so a motor that overshoots can still win after Launch Day finds its ballast.

The fins' shear modulus comes from the material.
- PLA: Young's modulus from the Bambu Lab data sheets (PLA Basic 2580 MPa in X-Y, PLA Tough 2330 MPa, PLA Aero's bending modulus 1690 MPa), with $G = E/2(1+\nu)$ and $\nu = 0.36$.
- Infill: an OpenRocket material lighter than solid PLA (1240 kg/m³) has $G$ scaled by its density. The ARC designs' "PLA - 20% infill" at 420 kg/m³ gets 0.32 GPa.
- Aluminium: 26 GPa.

Prints are weaker across their layers than this isotropic estimate, so keep the 1.5 margin. Launch Day adds the rules and structure items that its own go / no-go list doesn't already cover.

## Quick solver in the browser

After a Launch Day check, the server sends the page a small model of the rocket (`QuickModel`, `/api/quick`, about 15 KB), and the phone flies it itself with `quick.js`. The model holds:

- thrust and mass against time;
- the drag coefficient against Mach, boosting and coasting, read off one OpenRocket flight, so the shape, finish and any flight-log calibration are in it;
- OpenRocket's normal force and centre of pressure against angle of attack, from its Barrowman calculator, 0-90°;
- CG and pitch inertia against time, and OpenRocket's pitch-damping terms;
- the parachutes' Cd × area, the deployment delay and the launch rail.

`quick.js` is a planar 3-DOF solver (downwind, up, pitch) that reproduces OpenRocket's force model:

- Thrust and axial drag along the axis, with OpenRocket's axial-drag multiplier against angle of attack.
- Normal force across the axis.
- Restoring moment about the CG, plus OpenRocket's quadratic pitch damping.
- Wind at the app's levels (0, 10, 25 … 2000 m, $(h/10)^{0.14}$, linear in between).
- RK4 at 10 ms to deployment, then OpenRocket's landing model (parachute drag only) at 20 ms.

A flight takes 2-40 ms on a laptop.

The *Try changes* card under the Launch Day result uses it. Changing the ballast, the wind or the delay answers instantly with the ARC score, apogee, time, landing point and speeds, and *Ballast for the target* bisects on it. The last six models stay on the phone, and the page itself is kept by a service worker (`sw.js`, network first). At the field with no signal, *Check this flight* answers from the saved model instead, marked *Offline estimate*. The full Launch Day spread (gusts, ±10% wind) still needs the server.

Validation against OpenRocket (calm models, same conditions, `node src/test/js/quick-validate.js <models>`):

| Design | 0 m/s apogee / time | 3 m/s | 6 m/s |
| --- | --- | --- | --- |
| MOD1E | -0.02% / +0.14% | -0.27% / -0.03% | -1.44% / -1.00% |
| MOD2A | +0.01% / +0.20% | -0.14% / 0.00% | -0.76% / -0.51% |
| MOD2B | +0.03% / +0.19% | +0.01% / +0.25% | -0.07% / +0.09% |
| MOD3A | +0.01% / +0.14% | -0.17% / +0.01% | -0.88% / -0.62% |
| MOD3B | +0.02% / +0.27% | 0.00% / +0.17% | -0.09% / +0.07% |
| MOD3C | -0.02% / +0.19% | -0.22% / +0.04% | -1.18% / -0.68% |

The worst case is 1.44% in apogee and 1.00% in time: the slow F15 rockets in 6 m/s wind, where the planar model turns into the wind slightly more than OpenRocket's 6-DOF does. Ballast changes the mass but not the CG or inertia in the quick model, so large ballast changes on a marginally stable rocket are better checked on the server.

## 3D viewer in the browser

Rocket previews in browser mode are drawn by the browser with WebGL. The server sends the mesh once (gzip, 16-bit coordinates, about 0.8 MB for the ARC V2 CAD model) and every drag, pan and zoom after that is local: no picture per frame, which is what used most of a tunnel's data before. The browser keeps meshes it has seen (Cache Storage) and the server answers 204 when the page already has one, so revisiting costs almost nothing. Same controls as the window, plus one-finger rotate and pinch on touch screens. Browsers without WebGL get the server-drawn picture as before.

*3D View* on any WebGL preview opens a larger perspective view: the rocket standing on a ground grid with a launch rail, orbit and zoom, an *Explode* slider that pulls the body sections apart and the fins out, and a part list (body sections, fins, internals, point masses) that lights up each part on hover. In the Rocket Builder, *Fly It* then *Watch in 3D* plays the flight back: position and attitude from OpenRocket (east, north, altitude, elevation and heading), the parachute after deployment, the flown path highlighted, with cameras that follow the rocket, show the whole flight (rocket enlarged), or stand at the pad.

## CAD parts

The Design Solver, Weather-Driven Design and the Geometry Exporter (*Each part separately*, on by default), in the window and in browser mode, write every part of the rocket to its own file:

- With *Team CAD model* ticked and the V2 airframe loaded: `nose_cone`, `upper_tube`, `transition`, `lower_tube`, `motor_mount`, `retainer_cap` and `fin`, from the Onshape export.
- With it ticked and the MOD3C airframe loaded: `nose_cone`, `upper`, `mid`, `lower_body`, `motor_mount`, `retainer_cap`, `motor_spacer` (83 mm motors only) and `fin`. The joints between them are not at the .ork's section ends: the tail and boattail are one print.
- Any other rocket: one closed solid per body section of the .ork (`01_nose_cone`, `02_body_tube`, ...; outer surface and end caps, no wall thickness), plus the fin. The fin is still a CAD airfoil fin when the CAD model is ticked (MOD3C's on a 40 mm tube, V2's otherwise), since it conforms to any planform, and a flat plate when it isn't.
- Fins are exported as one fin per fin set, not the whole set. The fin follows the .ork's root, tip, sweep, span and thickness (MOD3B's 4 mm fins come out 4 mm thick).
- Placement for printing: body parts stand on their aft face with the axis along +Z (MOD3C's lower body and motor mount on their forward end); a fin lies flat with the root along +X. Millimetres. STL files are binary.
- `parts.csv` in the same folder lists each part's size, volume, triangle count and source.

Design Solver writes `<solved .ork name>_parts/` next to the solved .ork; Weather-Driven Design writes `<name>_weatherdesign_<time>_parts/` in its run folder and `..._fin_wind<speed>ms_<plus|minus><n>sigma.stl/.obj` for each margin condition.

## Rocket options

The Full Factorial Sweep, Design Solver and Weather-Driven Design each have a *Rocket options* group that changes the rocket for that run only: motor and delay, payload preset, parachute, shock cord and length, ballast, and print profile. The engine writes a modified copy to `OpenRocket/Prepared/` (the input `.ork` is never touched) and logs every change. The same options work in browser mode and on the command line (`prepare`).

## Component library

Everything below lives in the *Component Library* tab. Built-in entries are read-only; your own are kept in `arc-sim-library.json` next to the app.

- *Motors.* OpenRocket's database plus every `.eng`/`.rse` in `motors/`. *Sync from ThrustCurve.org* lists every motor on ThrustCurve.org that has data files (all impulse classes, in and out of production), downloads the ones OpenRocket lacks into `motors/thrustcurve/` (RockSim format preferred, certification data preferred over manufacturer and user data), and loads them. With *also cert curves* it fetches the certification curve for motors already present too.
- *Thrust curves.* 333 of OpenRocket's 1,088 motors have more than one curve, and they can disagree: the AeroTech F20W/L has a 60.6 Ns curve listed first and a 51.7 Ns curve made from NAR data, a 31 % difference in apogee for MOD3B (949 ft against 726 ft in calm air). A motor named by designation (`F20W`, `AeroTech|F42T`) uses the curve made from certification data when the first curve does not say where its data came from (13 motors in 24.12), otherwise the first. The motor tables show one row per curve with its point count and source, and picking a row pins that exact curve by digest. The run log names the curve used and lists the others.
- *3D print.* Filaments with densities from the Bambu Lab technical data sheets (PLA Basic 1.24, PLA Matte 1.31, PLA Glow 1.26, PLA-CF 1.22, PLA Aero 1.21 with a 0.605 foam factor, PETG Basic 1.25, PETG HF 1.28, ABS 1.05, ASA 1.05, TPU 95A HF 1.22, TPU for AMS 1.26, Support for PLA/PETG 1.28 g/cm³). A print profile turns a filament, wall count, line width and infill into a density that depends on part thickness $t$:
$$f(t) = \begin{cases} 1 & t \le 2s \\ \dfrac{2s + i\,(t - 2s)}{t} & t > 2s \end{cases}, \qquad s = n_{walls}\, w_{line} \times 1.112$$
  where $i$ is the infill fraction. The 1.112 factor calibrates the model to the weighed V2 fins (0.747 of solid at 2.66 mm with 2 walls, 0.42 mm lines, 15 % infill). The calculator gives $f$ and the density for any thickness, and you can save a profile with your own calibration factor from a weighed print.
- *Materials.* OpenRocket's bulk, surface and line materials plus solid-printed filaments and 1.1, 1.7 and 1.9 oz/yd² ripstop.
- *Parachutes.* Fruity Chutes Classic Elliptical (CFC-12, -15, -24-S, -36, -48, published mass and $C_d$ 1.5), TFR X-type, PML, Rocketman and generic flat and hex chutes. A blank mass or $C_d$ means OpenRocket computes it.
- *Shock cords.* Rocketman 5/8 in and 1.25 in tubular nylon (weighed per 5 ft) and every OpenRocket line material, by linear density.
- *Payloads.* ARC 2027 egg presets (2 x 55 g, 2 x 59 g, 2 x 63 g, 2 x 80 g with holders), a single egg, and none. Applying one replaces mass components typed as payload or named "Egg...".

## ARC designs

Six team rockets ship inside the jar and open from *ARC designs* in any engine's rocket row, from the Rocket Builder's *Library* menu, or from the browser. Opening one copies it to `OpenRocket/Designs/`; the copies in `OpenRocket/` are the same files.

| Design | What it is | Motors in the file |
|---|---|---|
| MOD1E | V2 baseline, team mass model, 132 g ballast | Estes F15-4 |
| MOD2A | Shorter V2 with a 56 mm upper section | Estes F15-4, F20W, F25W, F26FJ |
| MOD2B | MOD2A with a 100 mm transition and PLA Basic masses (305.2 g printed, internals included) | AeroTech F42T-4 (52.3 g ballast, 20.1 in chute), F20W-4, F15-4 |
| MOD3A | Boattail layout, team mass model | Estes F15-4 |
| MOD3B | MOD3A with PLA Basic skins and the MOD2B internal mounts | AeroTech F42T-4 (59.4 g ballast, 20.0 in chute), F20W-4, F15-4 |
| MOD3C | MOD3B light build: 0.84 mm ribbed skins, 273.8 g printed, 15 in chute, no ballast | Estes F15-4, F20W-4, F42T-4 |
| MOD3C-CAD | The default rocket in every tab. MOD3C as printed: masses from the MOD3C CAD (254.6 g, nickel cup included), 50 mm fins, 18 in chute, 13 US nickels (65 g) screwed into the nose; on the F20W-4, a median of 806 ft and 37.7 s over real late-March afternoons | AeroTech F20W-4 (default), F42T-4, Estes F15-4 |

The ballast and chute sizes in MOD2B and MOD3B were tuned in OpenRocket 24.12 for 800 ft on the F42T-4.

## Browser mode

`java -jar ArcSim.jar --web` (or *File > Open Browser Mode* in the desktop app) starts a small web server on `127.0.0.1:8765` and opens the page. The page is the desktop window: the same File and Help menus, the same tabs in the same order, the same forms, live leaderboards, job list and status bar (*Run at once*, *CPU*, *Cancel All*). There is no Log panel in the browser: one-line messages show in the status bar for a few seconds, warnings in a message box, and the server never sends its log to visitors, drawn in the window's Metal look. The rocket previews are the app's own `RocketPreviewPanel` rendered on the server, so they rotate, pan and zoom the same way. The CFD tab (*Rocket* and *Live Launch*) and Fin Lab are the window's own panels, drawn on the server and driven from the page: clicks, drags and the wheel go to the real controls, combo boxes and text fields get page editors on top, and a frame is only sent when the picture changed. Their message boxes show in the page and their file pickers browse the Arc-Sim folder. *File > Preferences* holds the weather API key, as in the window. The server listens on this computer only, refuses requests from other sites, and only reads and writes files inside the Arc-Sim folder.

### Sharing it

`java -jar ArcSim.jar web --share` (or *File > Share Browser Mode on Network...*) listens on every network interface and prints one link per address of this computer, for example `http://192.168.1.20:8765/?key=...`. Teammates open the link; the key becomes a cookie, so later visits need only the address. Without the key, other computers get a 403.

- Same Wi-Fi: send the link. macOS asks once whether Java may accept incoming connections; click Allow.
- Different networks without a public link: install Tailscale on your Mac and on their devices, sign in to the same tailnet, and send the link with your Mac's Tailscale address (100.x.y.z).
- The key is kept in the local settings so a link stays valid across restarts. `--new-key` (or *New key* in the share dialog) replaces it and old links stop working. The app has to stay open for others to use it.

### Public link (Cloudflare)

Install Cloudflare's connector once: `brew install cloudflared`. Then *File > Share Publicly with Cloudflare...* or

```
java -jar ArcSim.jar web --public
```

prints a link like `https://random-words.trycloudflare.com/?key=...`. It works from anywhere, needs no Cloudflare account, and changes every time you start it. Add `--allow you@gmail.com,@school.org` (or fill in *Only these emails*) and Cloudflare asks each visitor for a one-time PIN sent to an allowed address before the page loads; this needs cloudflared 2026.9.3 or newer. Quick links are meant for testing: Cloudflare caps them at 200 requests in flight and gives no uptime guarantee. A quick link won't start while `~/.cloudflared/config.yaml` exists (a named-tunnel setup); rename that file or use the named tunnel.

### Fixed address with a password (ngrok)

A free ngrok account comes with one dev domain, something like `https://abc123xyz.ngrok-free.dev`, that never changes. Visitors open it, click through ngrok's one-time "you are about to visit" notice (free plan), and sign in with the Arc-Sim password.

Once: make a free account at ngrok.com, copy the authtoken from the dashboard, then in Terminal

```
brew install ngrok
ngrok config add-authtoken <your token>
```

Then *File > Public Fixed Address...* in Arc-Sim (it asks for a password the first time), or from Terminal:

```
java -jar ArcSim.jar password
java -jar ArcSim.jar web --ngrok
```

The free plan allows 1 GB of traffic a month, plenty for the page and results but worth watching if people download many STL files. ngrok passes the visitor's address and the public hostname through, so Arc-Sim treats them as remote and asks for the password. ngrok stops when Arc-Sim quits.

Run these from the arc-sim folder (`cd` into it first), or Java answers *Unable to access jarfile*. Don't also run `ngrok http ...` yourself: the free dev domain can only be online once, and a hand-started `ngrok http 8080` holds it while pointing at a port where nothing is listening, which shows visitors *ERR_NGROK_8012*. Arc-Sim now refuses to start in that case and says which agent to close (`pkill ngrok` closes them all).

### Hosting from the app (menu bar)

The *Hosting* tab (also *File > Hosting...*) runs the ngrok address from inside ArcSim.app, so the site is the app you already have open rather than a second Java process. *Start Hosting* asks for the access password the first time and shows the address with *Copy Link* and *Open*.

- On macOS 26 the icon needs `ArcSim.app` (not `java -jar`), because the system ties it to the app's own main program; System Settings > Menu Bar > *Allow in the Menu Bar* has a switch for it. The launcher in the app is `tools/launcher/arcsim.c`: it loads Java's `libjli` into itself, with the arguments `Contents/Resources/start.sh --plan` prints, and falls back to starting Java the plain way.
- Menu bar icon: Arc-Sim adds an icon to the macOS menu bar (a plain rocket that macOS colours to suit the bar, with a dot beside it while hosting; a green dot elsewhere). From it: open or hide the window, *Ask Skye*, start or stop hosting, copy or open the link, pick the web CPU cores, see who is signed in and kick or block them, the count of web jobs, quit. While hosting, closing the window leaves Arc-Sim running in the menu bar; clicking the Dock icon brings it back. With the Dock icon hidden, closing the window always leaves it in the menu bar; *Quit Arc-Sim* there ends it.
- Running in the background: *Start hosting when Arc-Sim opens*; *Hide the Dock icon* (menu bar only, takes effect at once; `MacDock` asks macOS for it through JNA, because Java's own switch does nothing on current systems); *Keep the Mac awake while hosting* (`caffeinate -i -w <pid>`, so idle sleep can't drop the site; a closed lid on battery still sleeps); *Open Arc-Sim in the background at login* (a LaunchAgent, `~/Library/LaunchAgents/org.arcsim.app.plist`, that runs `open -g -a ArcSim.app --args --background`: no window, hosting starts if a password is set).
- Web CPU cores (default half the Mac's cores): every web job runs inside a shared budget of that many threads, so visitors together use at most that many cores at full load. Your own work in the window isn't limited. macOS can't pin an app to particular cores, so this is a thread budget rather than core affinity.
- Web memory (default 4 GB): each web job reserves an estimate for its kind (design 450 MB, weather 700 MB, CFD 600 MB, geometry and reports 300 MB) and waits in the queue while the running ones would pass the budget or the Java heap is short. One job may always run. ArcSim.app starts Java with `-Xmx` = the web budget + 3 GB (at most 3/4 of the Mac's RAM), read from the settings file at launch.
- Users: visitors pick a user ID on the sign-in page (2 to 32 letters, digits, `.`, `_`, `-`) along with the password. The ID is their workspace: their own folder `OpenRocket/Web Users/<ID>/` (uploads, saved rockets, outputs), their own open rockets, CFD and Fin Lab pages, jobs and log. They can read the bundled designs in `OpenRocket/Designs/` and the motors, but not each other's folders. Signing in again with the same ID gets the files back. IDs are self-chosen, not accounts: two people typing the same ID share a workspace.
- The Users table shows each ID, whether it's connected (seen in the last 20 s), the tab it's on, its address, browsers and jobs. *Kick* signs it out and stops its jobs; *Block* also refuses that ID and the addresses it used until *Unblock All* or a restart.
- The Web jobs table lists every visitor's job with its priority, state, progress, threads and memory. *Raise Priority*, *Lower Priority* and *Run Next* reorder the queue (highest priority first, then oldest), *Cancel Job* stops one, *Kick Its User* removes its owner. Each user may have 3 jobs queued or running.
- Left out of shared links because they run for hours: Live Launch, the 2D and 3D finite-volume solvers (the button is greyed out) and the Fin Lab 3D model. The CFD fast solver, fin sweep and Fin Lab's quick models stay. Your own browser on the Mac, and `/admin`, keep them. Full Factorial Sweep is off the website for everyone, your own browser included; it runs in the window.
- Stopping hosting signs everyone out and stops their jobs; browser mode on this Mac stays on.
- ngrok needs the internet, so the site is down whenever the Mac is offline.

#### Through Cloudflare instead of ngrok (no data cap)

ngrok's free plan stops at 1 GB of data a month. A Cloudflare named tunnel has no data cap and no warning page, but needs a domain whose DNS is on Cloudflare. A free one works:

1. Register a name at [DigitalPlat FreeDomain](https://domain.digitalplat.org), for example `arcsim.dpdns.org`.
2. At [dash.cloudflare.com](https://dash.cloudflare.com) add it as a site on the Free plan. Cloudflare shows two nameservers.
3. In the DigitalPlat dashboard set the domain's nameservers to those two, and wait until Cloudflare marks the site active (minutes to a few hours).
4. On the Hosting tab pick *Through: Cloudflare*, enter the hostname, and press *Set Up Cloudflare...*. It installs `cloudflared` with Homebrew if it's missing, runs `cloudflared tunnel login` (your browser opens: sign in and pick the domain), creates the tunnel (`arcsim` unless you rename it) and points the hostname at it (`cloudflared tunnel route dns`). The Log shows each step; running it again skips what's done.
5. *Start Hosting*. The address is `https://<hostname>/`, same every time, with the same password and user IDs as ngrok.

Cloudflare keeps the sign-in and tunnel credentials in `~/.cloudflared/` (`cert.pem`, `<tunnel id>.json`), not in the Arc-Sim folder. The menu bar's *Host Through* switches between ngrok and Cloudflare while hosting is off. From Terminal: `java -jar ArcSim.jar web --public --tunnel arcsim --hostname arcsim.dpdns.org`.

#### Both addresses at once, and the admin page

*Through: Both* runs the Cloudflare address and an ngrok address at the same time, so if one goes down the other still works. The Hosting tab and the menu bar show both links. While hosting, a watchdog checks every minute and starts a tunnel again if its process has stopped (network loss, a crash, the Mac waking up).

To manage hosting when you're away from the Mac, set an admin password: *File > Set Admin Password...*, or `java -jar ArcSim.jar admin-password`. It needs 10+ characters and isn't the visitors' password. Then open `<address>/admin` (the Cloudflare or the ngrok link) on any computer and sign in. You get the same rights as a browser on the Mac itself: the Hosting tab (users with *Kick* / *Block*, every job, web cores and memory, start/stop) and the long runs visitors don't get. Both links lead to the same Arc-Sim on the Mac, so `/admin` on either one sees every user and job, including people who came in on the other link; the Users table's *Via* column says which link each one used. The user ID `admin` is reserved, so nobody can take it on the normal sign-in page. Leave the admin password blank to close `/admin`.

For a Mac that hosts full time: tick *Start hosting when Arc-Sim opens*, *Keep the Mac awake while hosting*, *Open Arc-Sim in the background at login* and *Keep Arc-Sim running*, keep it on power, and in System Settings turn on *Start up automatically after a power failure* (where the Mac offers it).

`/admin` lives inside Arc-Sim, so it can't start Arc-Sim when Arc-Sim isn't running: with the app closed, neither link answers. *Keep Arc-Sim running* covers that instead. It installs a LaunchAgent (`~/Library/LaunchAgents/org.arcsim.keepalive.plist`) that checks once a minute and reopens Arc-Sim in the background, hosting included, when it isn't running: after a crash, a force quit, or the Mac restarting and logging in. Quitting it yourself (Quit in the menu bar or window, Cmd+Q) writes `~/Library/Application Support/Arc-Sim/quit-on-purpose` and the agent leaves it closed until you open it again. After a restart the Mac has to log in to your account before any LaunchAgent runs, so for a Mac nobody is at, turn on automatic login (System Settings > Users & Groups; it's unavailable while FileVault is on).

While it runs, `/admin` has *Restart Arc-Sim* on the Hosting tab: Arc-Sim quits and opens again in the background (about half a minute), for example after you put a new ArcSim.jar on the Mac. Everyone is signed out, you included; sign in on `/admin` again.

### Fixed address with a password (Tailscale Funnel)

Same `https://<mac-name>.<tailnet>.ts.net` address every time, no domain needed, free. Visitors open it, see a sign-in page and type the Arc-Sim password; they don't need Tailscale.

Once: install Tailscale (tailscale.com/download or the Mac App Store), open it and sign in. Then in Arc-Sim choose *File > Public Fixed Address...* (pick Tailscale Funnel if ngrok is also installed). It asks for a password the first time, turns on Funnel, and shows the address. The very first time, Tailscale opens a browser page to allow Funnel for the Mac; approve it and choose the menu item again. From Terminal instead:

```
java -jar ArcSim.jar password            # set the password (blank removes it)
java -jar ArcSim.jar web --funnel
```

- The password is stored only as a salted PBKDF2-SHA256 hash (210,000 rounds) in `.arc-sim-access.properties` next to the app, with the share key. That file is git-ignored and readable only by your user, so it never ends up on GitHub with the rest of the folder.
- Five wrong passwords from one visitor lock that visitor out for 15 minutes; 25 wrong tries from everyone together pause sign-in for 15 minutes.
- Signing in sets a 30-day cookie. Changing the password (*File > Set Access Password...* in the window or the page, or `password`) signs everyone out.
- Key links (`?key=`) keep working alongside the password.
- Funnel stays on only while Arc-Sim runs; quitting the app turns it off. Manual off: `tailscale funnel --https=443 off`.

`web --keyed` is the manual version: key or password required, Arc-Sim on 127.0.0.1, and you run your own tunnel in front.

### Your own domain

The domain has to be on Cloudflare: add it to a free Cloudflare account and switch its nameservers to the two Cloudflare gives you (re-create any existing records first, such as the ones a website host needs). Then, once:

```
cloudflared tunnel login                                   # pick the domain in the browser
cloudflared tunnel create arcsim
cloudflared tunnel route dns arcsim arcsim.example.org     # makes the DNS record
```

and each time:

```
java -jar ArcSim.jar web --public --tunnel arcsim --hostname arcsim.example.org
```

(or enter the tunnel name and hostname in the Share Publicly dialog). The address stays the same. To let in only your team, add a Cloudflare Access application for `arcsim.example.org` in the Zero Trust dashboard with an email allow-list and one-time PIN login; it is free for up to 50 users and stops everyone else at Cloudflare, before anything reaches the Mac.

### What a shared or public link exposes

- No router ports are opened. The tunnel is an outbound connection from the Mac to Cloudflare, and it forwards only to Arc-Sim on `127.0.0.1:8765`; the Mac's other services, files and the LAN stay unreachable. Public mode keeps Arc-Sim bound to `127.0.0.1` unless network sharing is also on.
- Every visitor from another computer, or through any proxy or tunnel on this Mac, needs the key. Arc-Sim treats Cloudflare and other forwarded requests as remote even though they arrive on `127.0.0.1`.
- Remote visitors sign in with a user ID and can only write inside their own `OpenRocket/Web Users/<ID>/` folder (reading also `OpenRocket/Designs/` and `motors/`), can only upload rocket, motor and data files (`.ork .eng .rse .rkt .csv .parquet .xlsx`), never see the Mac's folder paths, and cannot change Arc-Sim's settings. The app, its launchers, the settings file and the source tree are out of reach, so a visitor can't plant a program for the Mac to run.
- They can still run simulations (CPU time, within the web core and memory budgets) and fill their own folder, so give the link only to the team, use an email allow-list for anything public, rotate the key with *New key* if a link leaks, and stop the public link when you're done (*Stop public link*, or quit Arc-Sim).

## Command line

```
java -jar ArcSim.jar fullsweep <input.ork> <sweep_grid.properties> [outputDir] [--force] [--resume=N]
java -jar ArcSim.jar design <input.ork> <apogeeM> <timeMinS> <timeMaxS> <site> <wind> <windSd> <turbPct> <windDir> <tempC> <mbar>
java -jar ArcSim.jar web [port] [--no-browser] [--share | --keyed] [--new-key] [--ngrok | --funnel] [--public [--allow EMAILS] [--tunnel NAME --hostname HOST]]
java -jar ArcSim.jar motors [search text]
java -jar ArcSim.jar motorsync [--cert]
java -jar ArcSim.jar password
java -jar ArcSim.jar admin-password
java -jar ArcSim.jar prepare <input.ork> '{"motor":"F42T","delayS":4,"payload":"arc2027-eggs-max"}' [outDir]
```

`prepare` keys: `motor` (designation, `Maker|Designation` or a `digest:` key from `motors`), `delayS`, `payload`, `parachute`, `cord`, `cordLengthM`, `ballastG`, `printProfile`, `printReplacesOverrides`.

## Wind noise and repeatability

Wind gusts come from OpenRocket's pink-noise model and are random. ARC-SIM fixes the seed so results can be reproduced:

- The sweep derives one seed per grid index from `baseSeed` in `sweep_grid.properties`, so a sweep gives the same numbers every time, on any thread count, and a resumed run matches the original for the same indices.
- The Design Solver and Weather-Driven Design use one fixed seed, which keeps their objective function smooth enough for the solver to converge to 0.1 m.
- The local-conditions sweep draws a fresh seed per sample on purpose.

At 30% turbulence and 5 m/s wind, different seeds move apogee by about 6.5 m (standard deviation, 20 seeds, CSWARCMOD1E), far more than the 0.25 m sweep tolerance. Treat a single seeded pass/fail at high turbulence as one draw of the weather, not a probability.

`windStdDev` is accepted for compatibility but the multi-level wind model does not read it; gust strength comes from `turbulencePct`. `windDir` changes apogee by under 0.05 m because the rod points into the wind, so both axes default to a single value.

## Building and testing

`mvn test` runs 121 tests: unit tests, the per-part CAD export, the CFD, Live Launch and Fin Lab validation cases, end-to-end sweep runs on a 12-combination grid, every bundled ARC design flown once, the rocket options, the component catalogs and print model, motor lookup and a ThrustCurve.org sync against a fake server, and a browser-mode smoke test on a free port. The physics and sweep tests need `OpenRocket/CSWARCMOD1E.ork` and skip themselves if it is missing. `mvn package` builds the shaded jar.

## Settings file

`.arc-sim-config.properties` holds your weather API key and absolute paths. It is in `.gitignore`; do not commit it.

## Late-March weather and launch sites

*Weather.* `src/main/resources/weather/late_march_lancaster.csv` holds the weather at each hour from 7 am to 6 pm EDT on 20 to 31 March 2007 to 2026: wind, gust, direction, temperature and rain measured at Lancaster Airport (KLNS, about 10 miles from the field; Iowa Environmental Mesonet), with pressure at the pad from ERA5 at 2 pm and from the airport's altimeter setting at the other hours. `LateMarch` takes the median flyable day (dry, 20 mph or less) as the typical one and a gust as 2.5 sd above the mean. 2 pm is the default; *Conditions* in the Design Solver and Weather-Driven Design lists the other launch times. Nobody measures wind at the field itself, so a reading there on the day still beats all of this.

*Wind above the field.* At 2 pm the wind above 10 m follows the median forecast profile of 2021 to 2026. The other hours use a straight-line fit of the same forecasts, wind aloft = A + B x surface wind at each height. Mornings need it: at 7 am the median pad has 6 mph while the wind at 800 ft is near 19, and that wind is smooth, so gusts there scale with B, not with the wind.

*Solving for it.* `DesignSolver.Bounds.lateMarch` solves on the typical day, flies the result on every flyable day at that hour (`LateMarch.check`), then solves again aimed off by what the median day missed by, up to three rounds. Fins never go below the height that keeps 1.0 cal off the rail in calm air.

### Ask

The first tab. Say what you want the way you'd say it to a teammate and press Enter:

- `gimme a MDRA higgs farm on 01/03 with the F15-4 on the Mod3C 18" chute and std PLA profile`
- `best setup with the 42 or the 20, then make the wind card`
- `how windy is it saturday at spaar`, then `ok fly it then`, then `what about the 42`, then `same but in petg`
- `so are we cooked? data on the 3c airframe gives us what?`, then `oof`, then `aight how do we fix it`, then `you sure about that`
- `why does it turn into the wind`, `how does scoring work`, `is it legal`, `what's its cd`, `will the tube snap`

*What it reads.* Motors (also "the 42"), chutes, nickels ("take out 3 nickels"), egg mass, winds (with or without a number: "windy af" is 18 mph, "kinda windy" 10), heights and times, temperature, launch hour, MOD names, print profiles ("std PLA", "petg 3 walls 20% infill"), places (SPAAR, both MDRA fields, every NAR club by name, number or initials) and days ("01/03", "saturday", "tomorrow", "next weekend"). It shows what it understood before it runs it. Anything left out comes from the rocket's file, from earlier in the conversation, or from a typical late-March day at SPAAR. "Start over" forgets the conversation. When it isn't sure it asks "did you mean", and "yes" runs it.

*Talking about the rocket.* "Are we cooked", "are we winning this year or nah" or "3b any good" flies the rocket on every late-March day on file (190 of them, about 15 s), runs the safety check and gives the verdict first, then the weak spot. "How do we fix it" names the one change that helps most in the last result and offers to run it. "Wdym" puts the last result in plain words, "says who" says how far to trust it, "what did the last one get again" repeats it, and "bruh" gets an answer that fits how it went. A flight answers the part you asked about first: "will the eggs live", "does it make it to 800", "how far am I walking to get it back".

*Weather.* A day within 15 days uses Open-Meteo's forecast for that hour and place, with its winds aloft. Past that, for a date gone by, or with no internet, it uses the usual weather there for the month (`weather/typical.csv`: medians of dry, flyable hours, 2017 to 2026, for SPAAR and the two MDRA fields) and says so.

*Print profiles.* The weights in the MOD files are for PLA Basic, two walls, 15% infill. Another profile scales each printed part by how much heavier or lighter that wall comes out.

*Voice.* Answers are read aloud with [Voicebox](https://voicebox.sh), which has to be installed on the computer running Arc-Sim and opened once, but doesn't have to be running. When something needs saying and no Voicebox answers, `VoiceboxEngine` starts the speech engine inside the app (`Voicebox.app/Contents/MacOS/voicebox-server`) on the app's own voices and models: no window, no Dock icon. It takes 10 to 30 s to come up, stops after 10 minutes without use, and quits with Arc-Sim, after a crash too (`--parent-pid`). If the Voicebox app is open, Arc-Sim uses that one and never stops it. Tick *Talk*, pick a voice. It starts on your own cloned voice if you have a fast one (*Skye Fast*, a LuxTTS clone of Skye: 2 to 3 s for a sentence on an Apple Silicon Mac), else Kokoro's Heart. Voices made with Qwen voice design take several times longer to make a sentence than to say it, so they only say the first one. To clone one with LuxTTS, use a clip under 5 s that ends on a pause: it reads only the first 5 s, and a clip cut mid-sentence makes it swallow first words. Lines said before are kept in `OpenRocket/Voice` (60 MB at most). Only a loopback address is used (`voice.url`, default `http://127.0.0.1:17493`). In the browser, only the host's own page and `/admin` speak; shared links don't.

*Skye.* The voice has a character: dry, opinionated, on the team's side. She talks while a job runs. Quick lookups (weather, weight, drag, loads, wobble, safety) run beside it, longer tasks wait their turn, and `how long left`, `cancel that`, `is that good` and `why` work any time. *Clear chat* (or `clear the chat`) empties the window, forgets the conversation and deletes the kept sound files; the Log and saved results stay. Small talk that fits no written line goes to the language model in Voicebox, Qwen3 4B or 1.7B if it is downloaded (`Banter`; Arc-Sim never downloads one). It gets no say in facts: a reply with a number nobody mentioned, a motor name or a claim to have done something is thrown away for a written line. Voicebox keeps every model it loads until it quits, so Arc-Sim unloads the ones it caused: chat after 2 minutes without use, the voice after 8, both when Arc-Sim quits. A model that was loaded already is left alone. While macOS reports memory pressure she skips the language model and uses written lines (`VoiceboxMemory`). Her opinions can still be wrong. Shared links get the written lines only. Her lines are in `ask/replies.txt`.

*Reading results.* Every run in any tab leaves a short reading behind: the verdict, the reasons, what to do next and how far to trust it. `what does the sweep tell us`, `is the cfd usable`, `anything weird in the loads`, `can i trust it`, `how do we fix that` and `interpret all my results` use it; without a tab's name she means the newest result. She shows the whole reading and says the short version. A finite-volume run that hadn't settled is called unusable before any number, and a sweep is judged by its average against the target, because its hit count only accepts a height within 0.25 m. The readings are fixed rules in `Interpret`, one method a tab, with the limits the Safety Check and Launch Day use. `Findings` keeps the latest of each kind in `.arc-sim-results.json` beside the settings (not in git); each visitor of a hosted link has a list of their own, in memory. For a sweep run before this existed she reads the newest `_summary.csv`.

*How it works.* No key, and everything but the forecast stays on the computer. No large language model reads your tasks or answers rocket questions. `AskText` writes out slang, `AskParser` takes the values out, and two small models pick the task or the written answer together. `AskModel` is a softmax classifier over words and word pairs, trained in a few seconds at first use. `AskMeaning` is a sentence encoder, [all-MiniLM-L6-v2](https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2) (Apache License 2.0, `ask/encoder-LICENSE.txt`), which compares what a phrase means with the 6,200 it knows, so it copes with words it was never taught. It is plain Java: 16 MB in the jar, about 50 MB in memory, 50 ms a phrase. `tools/make_encoder.py` cut it to about 17,000 tokens and rounded the weights to 4 and 8 bits.

To teach her more, add lines to `ask/examples.txt` (phrases), `ask/knowledge.txt` (76 rocket and app answers) or `ask/slang.txt`, compile, run `java -cp target/classes:... com.arc.sim.AskMeaning` (about 3 minutes; it rewrites `ask/meaning.bin`, and a test fails until you do), and rebuild. `src/test/resources/ask/phrases.txt` holds 364 prompts she has to keep reading right, and `chatty.txt` 225 passing remarks. On 60 very informal prompts written after the last round of teaching, she got 51 right first time; the word model alone got 42 of 80 on a set like it.

### Setup Finder

For a rocket that is already printed: which motor, parachute and nose weight, and what time to fly (`SetupSearch`, window and browser).

- *Find Best Setup* flies each motor you list on its two delays nearest the ideal one, with each chute, at four nose weights on 24 days spread evenly over the winds. Height and time are interpolated between those weights for each day, and the weight with the lowest mean ARC score is read off in 5 g steps (a US nickel is 5.000 g). A delay that opens the chute over 25% faster than the motor's best delay is dropped. The best two of each motor then fly every day on file, at that weight and 10 g either side. Anything over 645 g at liftoff, under 1.0 cal off the rail, or over the 23 nickels the printed cup holds is left out. The winner is saved as an `.ork`.
- *Best Hour to Fly* takes the rocket as it is and flies it at each hour from 7 am to 6 pm, as it is and with the nose weight that suits the hour.
- A crash or failed flight counts as 400 points in the mean.

*Launch sites.* `LaunchSite.all()` is SPAAR (default), MDRA's two fields (Central Sod Farm and Higgs Farm), then the 257 other clubs on NAR's club finder (nar.org/LocalClubs, read 22 Dec 2026) from `src/main/resources/sites/nar_clubs.csv`. Section numbers are their ids (`NAR_464`). Positions are the clubs' listed ones rounded to 0.01 degrees, not their launch fields; heights are the ground there.

## ARC V2 CAD template

The Onshape model `ARC_V2_1` (revision of 2026-12-04, STEP AP242, nose cone, upper tube, mid section, lower body, motor mount, retainer cap, four fins) was the default rocket until MOD3C-CAD took over (22 Dec 2026). It is one of two CAD models behind the 3D views in the Design Solver and Weather-Driven Design, the Geometry Exporter and the Rocket Builder. Each preview has a *Team CAD model* checkbox, and the generators carry their own (*Mesh source* in the Geometry Exporter form, *CAD export mesh* in Weather-Driven Design's Output group), so the STL/OBJ files, including the Design Solver and Weather-Driven Design part exports and Weather-Driven Design's margin fins, come from whichever source is ticked when the run starts; one setting (`mesh.source` in the app config) drives all four, and unchecking it returns the generated revolve-and-extrude mesh. The preview is software rendered (`MeshRenderer`: depth-buffered, smooth shading with creases kept, 2 × 2 supersampling at rest and full speed while dragging). Drag to rotate, right-drag or Shift-drag to pan, wheel to zoom at the cursor (up to 24 ×), double-click to reset.

- *MOD3C.* The same checkbox covers the MOD3C airframe (nose 100, tube 300, boattail 115, tail 138 mm; 66 mm to 40 mm), whose meshes are in `src/main/resources/cad/mod3c/`. The rocket is matched section by section, within 0.75 mm of length and 0.4 mm of radius; fins of any planform are conformed.
- *Template rocket.* `OpenRocket/ARC_V2_template.ork` is CSWARCMOD1E (the 2026-12-04 file, kept as `OpenRocket/CSWARCMOD1E_2026-12-04.ork`) loaded through the OpenRocket API and edited to the CAD. Airframe: 726.84 mm (nose 152, upper 160, transition 114.84, lower 300), radii 27.0 and 33.0 mm, ellipsoid nose (0.08 mm RMS against the CAD), parabolic-series transition (parameter 0.015, 0.54 mm RMS; the CAD is an S-curve). Fins: trapezoid 130 / 55 mm chords, 55 mm sweep, 70 mm span, airfoil, 2.66 mm (area-weighted; the CAD tapers from 2.41 mm at the root to 3.00 mm at the tip), flush with the aft face. The motor mount and retainer cap sit 12 mm behind the airframe, which is also the motor overhang (the cap holds every motor's aft end there; the forward stop at 102 mm takes a 114 mm F15). Two printed rail guides are modelled for drag with zero mass. Eggs (80 g each), altimeter (10 g), parachute, shock cord and the ballast component come from MOD1E, placed in the V2.1 bays: altimeter ending at the nose's threaded socket, eggs stacked on the upper's conical bulkhead, chute and cord 80 to 125 mm aft of the upper/mid joint. MOD1E's separate bulkhead is dropped (the upper print has one).
- *Masses.* Each part is sliced at 0.20 mm in its print orientation with Bambu Studio's 0.20 mm Standard settings (2 walls, 5 top and 3 bottom layers, 15% sparse infill); walls and solid layers count fully and sparse regions at 15%, which gives the extruded volume (248.53 cm³ for V2.1, 92% of the 270.53 cm³ solid). The same model on the V2 parts reproduces the weighed prints: *PLA Basic* 306 g at 1.2406 g/cm³ (Bambu's PLA Basic TDS V2.0 gives 1.24 g/cm³, ISO 1183), *PLA Aero* 180.6 g at 0.7322 g/cm³ (inside the 0.55 to 1.05 g/cm³ print density Bambu lists for Aero). V2.1 estimates: Basic 308.34 g, Aero 181.97 g. Each printed part carries a mass override and a CG override at the centroid of its extruded material; the per-part table is `src/main/resources/cad/arc_v2_parts.json`.

| Part (OpenRocket component) | Extruded cm³ | PLA Basic g | PLA Aero g | CG from tip, mm |
|---|---|---|---|---|
| Nose cone | 26.96 | 33.45 | 19.74 | 84.33 |
| Upper (incl. threaded shoulder, coupler, bulkhead) | 38.68 | 47.99 | 28.32 | 246.48 |
| Transition (mid, forward half, incl. shock cord plate) | 19.60 | 24.32 | 14.35 | 372.68 |
| Lower (mid straight half + lower body) | 75.60 | 93.79 | 55.36 | 580.44 |
| Fins × 4 | 49.69 | 61.65 | 36.38 | 663.03 |
| Motor mount + retainer cap | 38.00 | 47.14 | 27.82 | 684.48 |

- *Tuned for ARC 2027.* Both templates are tuned to 800 ft and 38.5 s (the middle of the 37 to 40 s window) under the `.ork`'s conditions (10° rail into the wind, calm, ISA, 115 m site). PLA Basic: AeroTech F42T-4, 47.3 g ballast, 20 in chute, 615.8 g at liftoff, 800.0 ft, 38.41 s. PLA Aero: AeroTech F20W-4, 113.3 g ballast, 470 mm (18.5 in) chute, 557.8 g, 799.9 ft, 38.53 s. All of MOD1E's motor configurations stay in the files; the tuned motor is the default.
- *Choosing the material.* The *ARC designs* menu on each rocket-file row has both files at the bottom. With V2 loaded, the preview panels have a material box that sets the mass shown (`print.material` in the config).
- *When the CAD is used.* Only if the loaded rocket has the template airframe (nose, tube, transition, tube; section lengths within 0.75 mm, radii within 0.4 mm). Anything else falls back to the generated mesh and the preview says why. Fins always follow the loaded fin set (root, tip, sweep, span, thickness, rotation).
- *Regenerating.* `java -cp target/classes:<classpath> com.arc.sim.CadTemplate <MOD1E.ork> <out.ork> [basic|aero]` builds the untuned template (MOD1E's motor, ballast and chute).

## Repository layout

```
ArcSim.jar, ArcSim.command, ArcSim.app      the app and its macOS launchers
ArcSim.bat, ArcSim-Debug.bat,
Install-Windows.bat, ArcSim.ico             Windows launchers and installer (see docs/WINDOWS.md)
README.md, QUICKSTART.md, CHANGELOG.md      read me, user guide (also under Help), release notes
sweep_grid.properties                       default Full Factorial Sweep grid
docs/                                       PHYSICS_AUDIT.md, WINDOWS.md, screenshots/
OpenRocket/                                 team .ork files and V2 templates
  CAD Files/                                ARC V2 CAD exports
  CFD/, Weather-Driven Design/, Full Factorial/,
  OpenRocket Solves/, Rocket Builder/       run outputs, one folder per engine or tool
  Designs/, Prepared/                       written by the app (ARC design copies, rocket-option copies); not tracked
motors/                                     imported and synced motor files, loaded at every start
src/main/java/com/arc/sim/                  app, engines and Swing UI
  lib/                                      component library, motors, designs, rocket options
  web/                                      browser mode server
  cfd/, fin/                                CFD and Fin Lab solvers
src/main/resources/                         designs/ (bundled .ork), web/ (browser page), cad/, logback.xml
src/test/java/                              tests
```

## Running it

Double-click `ArcSim.app` or `ArcSim.command` (Mac, unsigned — right-click > Open the first time to approve it) or `ArcSim.bat` (Windows). Needs Java 17+, nothing else to install. Self-contained: settings live in a hidden file next to the jar, file dialogs always start in the app's own folder, and per-tab field values (rocket paths, targets, output folders) persist across launches. First launch shows a one-time setup dialog for an optional weather API key.
