# Live Launch physics verification

Every model in the Live Launch pipeline checked against something independent of it: closed-form solutions, standard tables, conservation laws, flat-plate correlations, published measurements, and grid and iteration convergence. Each check names its reference and its result. Where a check failed, the defect, the fix and the number after the fix are given. The fast checks run in `mvn test` (`PhysicsTest`, `LaunchTest`); the CFD checks were run with the audit harness described at the end, on `CSWARCMOD1E.ork` (wind 3 m/s, 15 °C, 1013 mbar, coarse mesh unless stated).

## Summary

| # | Model | Check | Result | Status |
|---|---|---|---|---|
| 1 | Air properties | ISA tables, Sutherland's law | $T$, $p$, $\rho$, $\mu$, $\nu$, $a$ to table precision | pass |
| 2 | Air state for the fin and lug model | Use OpenRocket's own $T$ and $p$ | was ISA at height above ground (missed site elevation and launch-day pressure) | fixed |
| 3 | Rocket-frame drag force | $q$ on the axial speed the CFD solves | used full airspeed | fixed |
| 4 | 3-DOF integrator | powered ascent, drag fall, ballistic arc, wind drift, closed form | all within 2 mm / 1 ms | pass |
| 5 | 3-DOF step size | 5 ms against 1 ms | apogee within 2 cm | pass |
| 6 | 3-DOF against OpenRocket | OpenRocket's own Cd through the 3-DOF | apogee −1.4%, flight time −1.0% | pass |
| 7 | Wind | sign of OpenRocket's wind vector | `airSpeed = velocity + windVelocity` in OpenRocket, so the air moves against it; canopy drift agrees | pass |
| 8 | Canopy opening | Pflanz closed form for drag area $\propto (t/t_f)^6$ | integrator to 0.2%; on the rocket, 19.7 N against 20.6 N analytic | pass |
| 9 | Opening frames' load | load at the re-flown airspeed | used OpenRocket's instant-opening airspeed, which has already collapsed | fixed |
| 10 | Descent rate | $\sqrt{2mg/(\rho C_D S_0)}$ | 7.81 m/s against 7.81 m/s | pass |
| 11 | CFD mass conservation | control volume on mesh faces | net flux $10^{-9}$ of inflow | pass |
| 12 | CFD momentum conservation | control volume + residual = wall force | holds to rounding error at any iteration | pass |
| 13 | CFD convergence | x-momentum residual in the wake | wall Cd settled while the canopy wake still held 27% of the momentum | fixed |
| 14 | Path independence | cold start against warm start | rocket Cd within 0.5% | pass |
| 15 | Grid convergence, canopy | three grids, Celik et al. procedure | $C_{D0}$ 0.783 / 0.787 / 0.792; not yet asymptotic, so no extrapolation; spread 1.2% | uncertainty stated |
| 16 | Body friction | Schlichting fully rough plate × Hoerner form factor | CFD 0.188, correlation 0.180 (+4%) | pass |
| 17 | Fin leading edge | refinement study, $C_p \le 1$ | peak $C_p$ 1.35 and fin Cd 60% high on the old mesh | fixed |
| 18 | Rough-wall SA | formulation against NASA TMR; validity | formulation correct; invalid at a 1.5 mm leading edge, where it diverged | fixed |
| 19 | Tracer diffusion | well-mixed condition | missing $\nabla K$ drift: 32% pile-up in 400 steps | fixed |
| 20 | Compressibility | Prandtl–Glauert at the top speed | 1.4% on pressure terms at M 0.167 | negligible |
| 21 | Base drag | measured base pressure (Rigas et al. 2014) | RANS suction about 2× too strong; anchored | documented |
| 22 | Canopy opening peak | overinflation | not modelled; mass ratio 0.114 is near the infinite-mass regime | limit |

## 1. Air properties

`Atmosphere` against the ICAO standard atmosphere: at sea level $T$ = 288.15 K, $p$ = 101 325 Pa, $\rho$ = 1.2250 kg/m³, $\mu$ = 1.7894×10⁻⁵ Pa·s, $\nu$ = 1.4607×10⁻⁵ m²/s, $a$ = 340.29 m/s; at 1 km, 281.65 K, 89 875 Pa, 1.1117 kg/m³. All match to the tables' precision (`PhysicsTest.standardAtmosphere`).

Sutherland's law appeared in two forms, $1.458\times10^{-6}\,T^{3/2}/(T+110.4)$ and $1.716\times10^{-5}(T/273.15)^{3/2}(383.55)/(T+110.4)$. They are the same law with rounded constants and differ by 0.005%; `LaunchStudy.nu` now uses the first so the code has one constant.

The fin and lug model took its air from ISA at the height above ground with a temperature offset, which ignored the site elevation and the 1013 mbar setting. It now builds the air from OpenRocket's logged $T$ and $p$ (ideal gas, Sutherland). On this flight that moves $\nu$ by under 1%, but it would matter at a high site.

## 2. Forces on the rocket

The body CFD solves the flow at the axial speed $V\cos\alpha$ and its Cd is on that dynamic pressure. The frame's drag force used $\tfrac12\rho V^2$; it now uses $\tfrac12\rho(V\cos\alpha)^2$. Off the rail $\alpha$ is 0.1° to 0.3° and nothing changes, but on the rail in a crosswind $\alpha$ reaches about 15° and the old form overstated the force by $1/\cos^2\alpha \approx 7\%$.

## 3. 3-DOF trajectory

The integrator was rebuilt around a `Vehicle` interface so it can be tested on cases with exact answers. RK4 at 5 ms throughout; the rail phase is now a two-state RK4 (distance, speed) instead of a trapezoid for position; time stays on an exact grid $t_0 + n\,\Delta t$; touchdown is interpolated inside the last step; apogee is refined with a parabola through the sign change of $v_z$.

| Case | Exact solution | Tolerance met |
|---|---|---|
| Constant thrust, no drag, then coast | $z_{max} = z_b + v_b^2/2g$ | 5 mm at 0.5 ms; error falls with the step (the thrust cut-off is a step, resolved to first order) |
| Fall from rest with drag | $v = v_t\tanh(gt/v_t)$, $\Delta z = (v_t^2/g)\ln\cosh(gt/v_t)$ | 1 mm/s, 2 mm |
| Ballistic arc | apogee $v_z^2/2g$, time $2v_z/g$, range $2v_xv_z/g$ | 10⁻⁶ m |
| Drift in steady wind | horizontal speed → wind speed | 10⁻⁶ m/s |
| Real flight, 5 ms against 1 ms | — | apogee 2 cm, flight time 0.02 s |

Flying OpenRocket's own Cd through the model gives apogee 205.3 m against OpenRocket's 6-DOF 208.3 m (−1.4%), time to apogee 7.77 s against 7.78 s, flight time 34.9 s against 35.2 s. The remaining gap is the point-mass assumption (OpenRocket's rocket has rotational inertia and filters gusts) and flying in one vertical plane.

OpenRocket forms airspeed as `velocity.add(windVelocity)` (`AbstractSimulationStepper`, line 61), so its logged wind vector points against the air's motion. The 3-DOF negates it; the mean drift under the canopy agrees in sign (`LaunchTest`).

## 4. Canopy opening

Pflanz's model: drag area $C_DS_0(t/t_f)^j$ through the fill, $t_f = nD_0/V_s$ with $n = 8$ (Knacke) and $j = 6$ (solid cloth, NSWC TR 86-142). With no gravity and level flight the velocity has a closed form,

$$\frac1v = \frac1{V_s} + \frac{\rho\,C_DS_0\,t_f}{2m(j+1)}\,\tau^{\,j+1},\qquad \tau = t/t_f,$$

and the force $F = \tfrac12\rho v^2C_DS_0\tau^j$. The integrator matches the velocity at $t_f$ and later to 10⁻⁴ m/s and the peak force to 0.2% (`PhysicsTest.canopyOpeningMatchesPflanz`).

On the rocket: $t_f$ = 0.207 s, ballistic parameter $A = 2m/(\rho C_DS_0V_st_f) = 1.73$, force-reduction factor $X_1 = 0.853$, so the level-flight Pflanz peak is 20.6 N against $q_sC_DS_0$ = 24.1 N. The 3-DOF, which also has gravity and a climbing path, gives 19.7 N.

The opening frames' loads were computed at OpenRocket's airspeed, but OpenRocket opens the canopy instantly, so by mid-fill its airspeed has already collapsed and the loads came out at 2 to 9 N. They now use the re-flown airspeed: 4.1, 11.6 and 19.5 N at 18%, 53% and 100% of the drag area.

Limit: the drag-area law never exceeds the steady value, so there is no overinflation. NASA's CPAS opening-load work places the infinite-mass regime at mass ratios $R_m < 0.1$; this canopy has $R_m = \rho(C_DS)^{3/2}/m$ = 0.114, close to it. Near that regime the dynamic pressure barely falls during inflation and the peak comes at maximum projected area, overinflation included. Read 19.7 N as a lower bound on the peak.

## 5. Descent

Equilibrium sink rate $v = \sqrt{2mg/(\rho C_DS_0)}$ with $m$ = 0.4892 kg, $\rho$ = 1.2201 kg/m³, $S_0$ = 0.1642 m², $C_D$ = 0.784: 7.81 m/s; the 3-DOF gives 7.81 m/s over the last 30% of the descent. With OpenRocket's 0.80: 7.74 m/s against OpenRocket's 7.73 m/s.

## 6. Conservation in the CFD

The solver's momentum equation is in conservative form: every face term (upwind convection with the linear-upwind correction, diffusion with the explicit transpose stress, interpolated pressure) is added to one cell and subtracted from its neighbour, and $a_P = \sum a_{nb} + \sum F$. Two diagnostics were added to `FvSolver`: `xMomentumResidual`, the residual of the x-momentum equation in each cell, and `controlVolumeDrag`, the drag from a box of cells using the same face terms.

Mass: a box around the canopy passes a net flux of 10⁻⁹ of its inflow.

Momentum: box drag plus the residual summed inside the box equals the wall force to rounding error, at any iteration (`PhysicsTest.discreteMomentumIsConserved`). So the discretisation conserves momentum exactly.

Convergence: the box drag still fell with the box's length, from 1.55 (outlet 2 R behind the canopy) to 1.26 (16 R) at 6,000 iterations, while the wall gave 1.60. The difference was all residual in the wake: the stopping test watched the wall Cd, which settles long before a large separated wake does.

| Canopy, coarse | Wall Cd | $C_{D0}$ | Residual as Cd | Box to 16 R |
|---|---|---|---|---|
| 5,000 iterations | 1.6049 | 0.786 | 0.43 | 1.22 |
| 10,000 | 1.5934 | 0.781 | 0.25 | 1.38 |
| 15,000 | 1.5897 | 0.779 | 0.13 | 1.48 |
| 20,000 | 1.5898 | 0.779 | 0.07 | 1.54 |

Fix: every frame must now also bring its total x-momentum imbalance under 5% of its drag (`Settings.momentumTol`). The canopy frames now read 0.782 to 0.785 from first to last, where they used to drift from 0.797 to 0.785; rocket frames close to 0.1–1.5%. The cold canopy start takes 21,000 iterations (about 6 minutes) once per run.

The body passes the same box check with sampled values: 0.352 to 0.378 against the wall's 0.363, inside the sampling scatter.

Path independence: the rocket at 48.6 m/s gives Cd 0.3633 from a cold start and 0.3645 to 0.3650 when warm-started from a 42 m/s solution, 0.5% apart.

## 7. Grid convergence

Canopy at 8 m/s on three grids, each run until its momentum imbalance was near 2% of its drag:

| Grid | Cells | Projected Cd | $C_{D0}$ | Iterations | Momentum imbalance |
|---|---|---|---|---|---|
| Coarse | 16,896 | 1.5969 | 0.7825 | 25,500 | 1.97% |
| Medium | 25,216 | 1.6050 | 0.7865 | 33,300 | 1.95% |
| Fine | 35,260 | 1.6160 | 0.7918 | 40,000 (limit) | 2.24% |

Following Celik et al. ("Procedure for estimation and reporting of uncertainty due to discretization in CFD applications", *J. Fluids Eng.* 2008), the convergence ratio $R = \varepsilon_{21}/\varepsilon_{32}$ = (−0.0110)/(−0.0081) = 1.36. Above 1, the change grows with refinement, so these grids are not in the asymptotic range, and an observed order or a Richardson-extrapolated value would be meaningless. What can be said is that the canopy's $C_{D0}$ carries a discretisation uncertainty of at least the 1.2% spread across these grids, with the coarse grid low. Every value, including the fine grid's 0.792, sits inside Knacke's measured 0.75 to 0.80. The refinement ratios in cell size are small (1.18 and 1.22), and a proper study would need a grid about twice as fine as the fine one, at several hours of CPU here.

Rocket base drag, coarse against medium: 0.178 and 0.183 (3%). The base anchor is stored per mesh density for that reason.

## 8. Wall friction

Body at 48.6 m/s: $Re_L = 2.32\times10^6$, $k_s$ = 150 µm, $Re_{k_s}$ = 494 (fully rough above about 70). Schlichting's fully rough plate $C_f = (2.87 + 1.58\log_{10}(L/k_s))^{-2.5}$ = 0.00452, times $S_{wet}/A_{ref}$ = 37.91 and Hoerner's body form factor $1 + 1.5/(L/D)^{1.5} + 7/(L/D)^3$ = 1.049 at $L/D$ = 10.68: 0.180. CFD friction plus forebody pressure: 0.188 (+4%). On a smooth wall the CFD friction is 0.146 against Prandtl–Schlichting $0.455/(\log_{10}Re)^{2.58}$ × wetted ratio = 0.1456.

OpenRocket's Barrowman roughness limit $C_f = 0.032(k_s/L)^{0.2}$ gives 0.0059, 31% above Schlichting's fully rough value, which is part of why OpenRocket's friction (0.310 for body and fins) runs high.

## 9. Fin leading edge

The `.ork` fin is a 3 mm section with a rounded leading edge of radius 1.5 mm. On the old fin-section mesh the first wall face at the nose carried $C_p$ = 1.35. In incompressible flow nothing exceeds stagnation pressure, so $C_p \le 1$ is a hard bound. That face, nearly normal to the flow, gave the section a pressure drag of 0.0088 per side, three times its friction. Refining the leading edge:

| First spacing | Per-side Cd | Pressure | Friction | Peak $C_p$ | 4 fins |
|---|---|---|---|---|---|
| 0.234 mm (old) | 0.01171 | 0.00882 | 0.00289 | 1.352 | 0.152 |
| 0.059 mm | 0.00813 | 0.00412 | 0.00401 | 1.114 | 0.106 |
| 0.015 mm | 0.00740 | 0.00307 | 0.00432 | 1.035 | 0.096 |
| 0.004 mm (new) | 0.00716 | 0.00272 | 0.00444 | 1.018 | 0.093 |

The step-to-step change shrinks by 3 to 5 times per refinement and the peak $C_p$ tends to 1. The fin mesh now sets the leading-edge spacing from the leading-edge radius (1.6×10⁻³ radii per spacing unit), and a test holds the first column under 1% of the radius. The remaining 0.0014 per side on the nose arc is the forebody drag of a semicircular nose on a 3% section. The finer mesh needs the gentler SIMPLE relaxation (0.5 / 0.2), which is now used for fin sections. The same mesh serves the *Rocket* tab, so its fin drag drops by the same amount.

## 10. Rough-wall turbulence model

Checked against the Aupoix–Spalart extension as NASA's Turbulence Modeling Resource states it: $d_{new} = d + 0.03k_s$; $\chi = \hat\nu/\nu + c_{R1}k_s/d_{new}$ with $c_{R1} = 0.5$; $f_{v2} = 1 - \hat\nu/(\nu + \hat\nu f_{v1})$; wall condition $(\partial\hat\nu/\partial n)_{wall} = \hat\nu_{wall}/(0.03k_s)$. The solver matches all four.

The model assumes the roughness sits inside a developed boundary layer. At the stagnation point of a 1.5 mm leading edge the layer is microns thick against 150 µm grains, and with the leading edge resolved the rough fin section diverged (even at 45 µm). Roughness now starts where the leading-edge circle ends (`Settings.roughnessFromX`); the rough section then converges to 0.00867 per side, friction 0.00620 against 0.0069 for a fully rough plate (the first 1.5% of chord is smooth). Four fins: 0.1125, against 0.162 before.

## 11. Tracer diffusion

The tracers took a random walk with variance $2\nu_t\,\Delta t$. That is the Itô form of $\partial_tc = \nabla\cdot(K\nabla c)$ only if $K$ is uniform; with $K$ varying, the stochastic equation is $dx = (u + \nabla K)\,dt + \sqrt{2K}\,dW$, and without the $\nabla K$ drift particles gather where $K$ is small (Thomson 1987, the well-mixed condition). A dye also diffuses with $K = \nu_t/Sc_t$, $Sc_t \approx 0.7$ (Tominaga and Stathopoulos 2007). Both are now in `FlightView.tracerStep`. Test: a dye in a periodic field with a fourfold change in $K$ stays within 5% per bin after 400 steps with the drift; without it the worst bin is off by 32% (87% after 2,000 steps).

## 12. Compressibility

Peak Mach 0.167. Prandtl–Glauert $1/\sqrt{1-M^2}$ = 1.014, so the incompressible solver understates pressure terms by 1.4% at the top speed; stagnation density rises 1.4%. Pressure drag is about a quarter of the rocket's Cd, so the effect on Cd is under 0.5%.

## 13. Base drag

Not a defect to fix but a measured model bias. Steady axisymmetric RANS cannot shed the wake's unsteady vortices and over-predicts the suction on a blunt base. On the body Rigas, Oxlade, Morgans and Morrison measured at Imperial College (*J. Fluid Mech.* 2014; $D$ = 196.5 mm, $L/D$ = 6.48, $Re_D = 1.88\times10^5$), this solver gives base $C_p$ −0.240 (coarse) and −0.221 (medium) against about −0.117 measured. The rocket flies at $Re_D = 1.85\times10^5$, so the base drag is anchored by that ratio unless the option is off.

## Results after the fixes

`CSWARCMOD1E.ork`, coarse mesh, defaults, 45 frames:

| | Before the audit | After | OpenRocket |
|---|---|---|---|
| Ascent Cd | 0.474 to 0.490 | 0.422 to 0.439 | 0.436 to 0.445 |
| Fins and appendages | 0.204 to 0.211 | 0.153 to 0.160 | |
| Canopy $C_{D0}$ | 0.786 to 0.797 | 0.782 to 0.785 | 0.80 |
| Apogee, 3-DOF with CFD drag | 201.8 m | 207.2 m | 205.3 m (3-DOF), 208.3 m (6-DOF) |
| Apogee, OpenRocket × CFD ratio | 204.7 m | 210.2 m | |
| Descent rate | 7.79 m/s | 7.81 m/s | 7.73 m/s |
| Peak opening load | 20.1 N | 19.7 N | 25.2 N, instant opening |

### Frame-density check

The same flight re-solved at the new default schedule (a frame every 0.25 s, adaptive frames so the airspeed changes by at most 8% between neighbours, eight frames inside the canopy fill): 183 frames against 45. This is a temporal resolution test of the drag curve the 3-DOF re-flight integrates. Apogee 207.2 m, descent 7.81 m/s, flight time 35.0 s and peak opening load 19.7 N are unchanged at the digits reported, so at one frame a second the interpolation error in time was already under 0.1 m of apogee. The denser schedule adds one new sample range: rail frames at 8.1 to 9.3 m/s, Cd 0.448 to 0.442, where friction rises at low Reynolds number. Canopy $C_{D0}$ stays 0.783 to 0.785 over 132 frames.

## Audit harness

Scratch programs in the `com.arc.sim.cfd` package, run from copied class directories: `Audit cvCanopy N` (box and residual against the wall force), `Audit longCanopy DENSITY CHUNKS` (wall Cd and residual every 5,000 iterations), `Audit cvBody ORK` (box check, cold against warm), `Audit gci` (three canopy grids), `Fin`, `FinRef`, `FinRelax` (fin-section breakdown, leading-edge refinement, relaxation). The fast checks are permanent tests in `PhysicsTest` and `LaunchTest`.

# Flight engines, Structural Loads, Dynamic Stability and Atmosphere (December 2026)

The same approach applied to the models every engine flies with and to the three newer tabs. OpenRocket 24.12's sources were read alongside. The checks are permanent tests.

| # | Model | Check | Result | Status |
|---|---|---|---|---|
| 23 | Canopy fill law | NSWC TR 86-142, solid cloth: drag area $\propto (t/t_f)^6$, as Live Launch uses | the flights used $(t/t_f)^2$ | fixed |
| 24 | Canopy fill, time step | fine integration (10 µs) of the same law | OpenRocket's descent stepper took steps up to 85 ms across a 240 ms fill; now 1/60 of the fill, drag area at mid-step. Peak 16.55 N against 16.52 N (MOD3B), 12.75 N against 12.71 N (MOD2B) | fixed |
| 25 | Canopy fill, speed | $t_f = nD_0/V$ is on airspeed | used ground velocity | fixed |
| 26 | Finite-mass opening | Pflanz: $1/v = 1/v_0 + \rho C_DS\,t_f x^7/(14m)$ | matches to 0.001 m/s | pass |
| 27 | Ejection scatter | reference time of the delay | OpenRocket queues the charge at burnout + delay, so the scatter is on the delay itself | pass |
| 28 | Weather pressure | what WeatherAPI's `pressure_mb` is | sea-level pressure (its Denver page reads 1000 to 1030 mb at 1600 m), flown as pad pressure; 1.4% too dense at Lancaster (118 m), about 2 ft of apogee | fixed |
| 29 | Sea level to pad | NWS Denver, 14 Dec 2026: 832.1 mb at 1655 m, altimeter setting 1016.3 mb | within 1 mb | pass |
| 30 | Air density aloft | OpenRocket's `ExtendedISAModel` over a whole flight | within 0.03% | pass |
| 31 | Normal force, Structural Loads | OpenRocket's total $C_N$ at 1° to 20° | a straight line from 1° missed body lift: 8% low at 5.5°, 21% low at 15°; now tabulated by angle, within 0.3% at 5.5° and up, centre of pressure within 0.4 mm | fixed |
| 32 | Bending moment | free uniform beam pushed at one end: $M = Fx(1-x/L)^2$, peak $4FL/27$ at $L/3$ | within 0.02% of the peak; closes to zero at the tail | pass |
| 33 | Body-tube lift | where it acts | was one point load at mid-tube; now spread along the tube | fixed |
| 34 | Egg landing padding | work and energy with gravity: $d = v^2/2(F/m - g)$ | gravity was left out, 1 to 2% too little padding | fixed |
| 35 | Shell buckling | NASA SP-8007 | the axial-compression knockdown is used for bending too, which is conservative | pass |
| 36 | Jet damping, frequency, damping ratio | Barrowman's $C_1$, $C_{2A}$, $C_{2R}$ | formulas agree on reading | pass |
| 37 | Wall thickness, Structural Loads | the CAD, sectioned | the design files say 2.00 mm, the parts print 0.84 mm (nose tube, mid) and 1.26 mm (lower body), so tube stress read about 2.4 times too low; the tab now asks for the printed wall, 0.84 mm to start | fixed |
| 38 | What the 3D views draw | part forces against the station loads; fin root stress; a uniformly bent tube's sag, $ML^2/8EI$ | force and moment within 0.2%, stress within 1%, sag within 1% | pass |

What it changes on the team's rockets: apogee moves by about 2 ft at Lancaster after a weather pull. Peak bending moves under 3%, because the worst case for these rockets comes near burnout, where the angle of attack is small and extra tail lift offsets the body's. Peak opening load, same flight before and after (2 m/s wind): MOD3B 15.1 to 18.6 N, MOD2B 11.7 to 14.6 N, up 23% and 25%. With the printed 0.84 mm wall instead of the file's, MOD2B's smallest tube margin of safety goes from 144 to 42, so the plain tube is still far from its limit.

Not modelled, so read results with these in mind: couplers, threads, screws and glue joints (the tube wall is checked, the joints are not); canopy overinflation and the shock cord's snatch; gust correlation between altitude levels, which are drawn independently and so vary a little less between levels than real air; aeroelastic bending.

Tests: `ChuteOpeningTest`, `AirframeAnalysisTest`, `AtmosphereStudyTest`, `LaunchDayTest`, `Scene3DTest`.
