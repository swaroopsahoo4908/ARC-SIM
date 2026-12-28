# Changelog

## Unreleased

### Added (Skye reads your results)
- Skye explains the result of any tab: what it says, why, what to do next and how far to trust it. Ask "what does the CFD run tell us", "was the solver any good", "can I trust that", "how do we fix it" or "interpret all my results". Covers the sweep, Setup Finder, best hour, Design Solver, Weather-Driven Design, motor comparison, CFD (fast, finite volume 2D and 3D, mesh study, fin sweep), Live Launch, Fin Lab, Wind Tunnel, Structural Loads, stability, Atmosphere and flight-log fits. The rules are fixed code, not a language model, so every number she says comes from the run. `Interpret`, `Finding`, `Findings`.
- She keeps the latest result of each kind, across restarts, in `.arc-sim-results.json` beside the settings. Visitors on a hosted link only get their own, in memory.

### Changed (Skye)
- The *Ask* chat starts empty. The list of what she can do shows when you ask `what can you do?`.
- Drier: about 120 more lines, remarks after every kind of job and not only flights, and new ones in "are we cooked", "how do we fix it" and "wdym". Lines start at a random one each launch. Still no jokes when something is unsafe, broke, or someone is upset. All in `ask/replies.txt`.

### Added (Ask: actual conversation)
- *Ask* follows a conversation about the rocket: "so are we cooked? data on the 3c airframe gives us what?" flies every late-March day on file, checks safety and gives the verdict first. "How do we fix it", "wdym", "says who", "what did the last one get again" and plain reactions work on the last result, and a flight answers the part you asked about first.
- `AskMeaning`: a small sentence encoder (all-MiniLM-L6-v2, plain Java, 16 MB in the jar) reads phrases by what they mean, next to the word model. On 60 informal prompts neither had seen, 51 came out right; the word model alone got 42 of 80 on a similar set.
- The voice no longer needs the Voicebox app open. Arc-Sim starts Voicebox's speech engine by itself, without a window or Dock icon, stops it after 10 idle minutes and at quit. `VoiceboxEngine`.
- Menu bar icon: *Open Arc-Sim* / *Hide Arc-Sim* and *Ask Skye* at the top. With the Dock icon hidden, closing the window keeps Arc-Sim in the menu bar even when it isn't hosting.

### Fixed
- The Mac menu bar icon was the full logo, a black blob on a dark bar. It is a one-colour rocket now (a template image), with a dot while hosting.
- *Hide the Dock icon* did nothing. Java's switch for it (`apple.awt.UIElement`) needs a private Apple class that current systems don't have, and without it Java always gives itself a Dock icon. Arc-Sim now asks macOS directly (`MacDock`, with JNA), and the checkbox works without a restart.
- The menu bar icon didn't show on macOS 26, which leaves out the icon of an app whose main program is a script that hands over to Java. `ArcSim.app` has a small compiled launcher now that runs Java inside itself (`tools/launcher/arcsim.c`, built for Apple silicon and Intel by `tools/launcher/build.py`). What the old script worked out is in `Contents/Resources/start.sh`. Opening `ArcSim.app` while it runs brings its window back. `ArcSim.command` opens the app. The background helpers (*Keep Arc-Sim running*, *Start from a message*) recognise it and update themselves once.

### Added (Ask: conversation and voice)
- *Ask* reads slang and shorthand, places, dates and print profiles: `gimme a MDRA higgs farm on 01/03 with the F15-4 on the Mod3C 18" chute and std PLA profile`. It keeps the conversation going ("what about the 20", "same but in petg", "ok fly it then"), and when unsure asks "did you mean" and takes yes for an answer. It is still a small model on this computer. `AskText`, `ask/slang.txt`.
- 76 written answers to rocket, ARC and app questions (`ask/knowledge.txt`), and new tasks: the weather for a place and day, what the rocket weighs, its drag, structural loads, wobble, cold against warm air, scoring a flight, opening a tab.
- A flight for a day also gives the nickels for the target height. Several flights end with the one closest to the target.
- Spoken answers through the Voicebox app on the same computer: *Talk*, a voice picker and *Stop talking*, in the window and on the host's own page. It starts on your own fast cloned voice (Skye Fast). `Voice`, `Voicebox`.
- Skye has a character now, dry and opinionated, and chats through Qwen3 in Voicebox when it is downloaded. Numbers, motor facts and claims of having done something are filtered out of chat. `Banter`.
- Arc-Sim unloads the Voicebox models it caused to load once they sit unused, and doesn't load the chat model while macOS reports memory pressure. `VoiceboxMemory`.
- She talks while a job runs: quick lookups run beside it, longer tasks queue, and "how long left", "cancel that", "is that good" and "why" work any time.
- *Clear chat* button, and `clear the chat`.
- `Forecast`: hourly forecast for any site up to 15 days out, and the usual weather for the month (in the jar) past that or offline.
- *MDRA Higgs Farm*, MDRA's winter field, is a launch site, third in the list.

### Fixed
- CFD, fast analysis: a sharp boattail blew the boundary layer up. At the tab's own settings MOD3C-CAD came out at Cd 2.08 and MOD3B at 268; they are 0.35 and 0.40 now. Designs without a boattail don't change. The layer now recovers pressure only as fast as it can without separating.
- Print profiles never reached the nose, tubes, transition or fins, only rings and bulkheads. They do now, in the engine options, the Rocket Builder and the browser.

### Added (Ask, Wind Tunnel)
- *Ask* tab, first in the window and the browser: type one task or several in plain words ("best setup with F20W and F42T, then make the wind card") and it runs them. It shows the list it understood first, then each answer. It can fly the rocket, solve the ballast, search setups and launch hours, make the windy-day card, compare motors, run the Design Solver and Weather-Driven Design, check safety, export parts, run the wind tunnel and, in the app, the quick Full Factorial Sweep. Later steps use the rocket an earlier step saved.
- It is a very small model of its own (a word classifier trained on about 280 example phrases in `ask/examples.txt`, in a quarter of a second at first use), so it needs no key and no network, and costs nothing. It got 35 of 40 phrases it had not seen right; on four of the other five it said it didn't understand. Whatever it can't place, it leaves out and says so. `AskModel`, `AskParser`, `AskRunner`, `AskPanel`, `AskTest`.
- *Wind Tunnel* tab: the WYVERN bench tunnel from the fin study, simulated, with a live side view. Turn the fin by hand, sweep it, run it at four speeds, or test all 20 fins (80 sweeps). The bench has the faults of the real one: servo backlash, load cell creep and hysteresis, turbulence, manometer reading. It is a Java version of the study's `wt_sim.py`, and its predicted control authority is within 0.7% of the study's for all 20 fins.
- *Add Log* on that tab reads the CSV the real balance sends and puts it beside the prediction. Everything the tab makes itself is marked SIMULATED. `WindTunnel`, `WindTunnelPanel`, `TunnelView`, `WindTunnelTest`.

### Added (setup finder, launch time, windy-day card)
- *Setup Finder* tab (window and browser): picks the motor, delay, parachute and nose weight together over the real late-March days, without touching the printed parts. For MOD3C-CAD it picks the F20W-4 with an 18 in chute and 65 g in the nose: mean ARC score 26, against 40 for the best F42T and 105 for the best F15. `SetupSearch`, `SetupPanel`, `SetupSearchTest`.
- *Best Hour to Fly* on the same tab, 7 am to 6 pm. With the F20W-4 the hour matters little: mean score 17 at 7 am with the nose weight set for it, 26 at 2 pm.
- *Launch time* for late March in the Design Solver and Weather-Driven Design. Weather for each hour is from Lancaster Airport, with its own wind aloft: at 7 am the pad has 6 mph and 800 ft has about 19.
- Launch Day, *Windy-day card*: type the wind at the pad, get the nickels to add or take out, the height and time to expect, and go or no-go. It works with no signal once made. `WindCard`.
- MOD3C CAD: a printed cup for up to 23 US nickels (115 g) that screws into a threaded socket in the nose, shown and exported with the other parts.

### Changed (default rocket)
- *MOD3C-CAD* now flies the F20W-4 with 13 nickels in the nose and the motor spacer: median 806 ft and 37.7 s over the 190 afternoons, 62% inside the time window. An untouched copy of the F15-4 version is brought up to date.
- Ballast in the nose cone is used before ballast in the lowest tube by the Design Solver, Launch Day, rocket options and flight-log fits.
- The motor spacer counts only with motors short enough to need it.

### Added (late-March weather, NAR sites)
- *Late March, 2 pm, SPAAR Lancaster* is the default weather in the Design Solver and Weather-Driven Design, in the window and the browser. The wind is what Lancaster Airport measured at 2 pm EDT on 20 to 31 March, 2007 to 2026: 190 of the 240 afternoons were flyable (dry, wind up to 20 mph). The typical one is 4.6 m/s (10 mph) gusting 7.7 from 285 degrees, 27% turbulence, 10.6 C and 1004.8 mbar at the pad, with wind above 10 m following the median forecast profile. The first version used the ERA5 grid, whose wind ran 15 to 20% under the station. Pick *Entered below* or *Live weather or forecast* for anything else.
- With it, the solver flies each design on all 190 afternoons and solves again, aimed off, so the median real day hits the targets. The log and the result show apogee, time, share inside the window and ARC score over those days.
- It also holds the fins to 1.0 cal or more off the rail. Before this, asking MOD3C-CAD on the F15-4 for 800 ft gave 39 mm fins, no static margin, and a crash on more than 1 real afternoon in 10.
- Every club on NAR's club finder is a launch site: SPAAR first and the default, MDRA second, then 257 clubs by state. Their positions are the ones clubs list with NAR (to about 1 km), usually not the launch field.
- Weather-Driven Design no longer fetches today's weather by itself unless *Live weather* is picked.

### Changed (default rocket)
- Every tab now starts on *MOD3C-CAD* instead of ARC V2, in the window and in the browser: Rocket Builder and *New Rocket*, Full Factorial Sweep, Design Solver, Weather-Driven Design, Geometry Exporter, CFD, Live Launch, Atmosphere, Structural Loads, Dynamic Stability, flight logs and Launch Day. It is first in the *ARC designs* menus, and the *ARC V2* buttons are now *MOD3C-CAD*.
- On the first start, tabs that still held a V2 template, CSWARCMOD1E or the 60 mm CSWARCMOD3C move over; any other saved rocket stays, and so does a V2 file picked after that. The V2 templates are still at the bottom of the *ARC designs* menu.
- The print material box shows only for V2, the one rocket with masses in both filaments. `DefaultRocket`, `DefaultRocketTest`.

### Added (MOD3C CAD)
- The MOD3C printable CAD is in the app. A rocket with the MOD3C airframe now shows its real parts in the previews, *3D View*, *Structural Loads*, *Dynamic Stability* and the CFD surface view, and the Design Solver, Weather-Driven Design and Geometry Exporter write `nose_cone`, `upper`, `mid`, `lower_body`, `motor_mount`, `retainer_cap`, `motor_spacer` and `fin`, turned the way they print. ARC V2 works as before. The checkbox is now called *Team CAD model*.
- The CAD fin is picked by tube size: a 40 mm tail (MOD3A, 3B, 3C) gets the MOD3C fin, whose tab clears the motor mount; a 66 mm body gets the V2 fin.
- New bundled design *MOD3C-CAD*: MOD3C with the CAD's printed masses (241.6 g), 50 mm fins, an 18 in chute and the F15-4: 762 ft, 39.5 s, 1.03 cal off the rail, no ballast. The first version had 40 mm fins and 0.19 cal; an untouched copy of it in OpenRocket/Designs is replaced at start. The 60 mm *MOD3C* design is unchanged.

### Fixed (physics audit; docs/PHYSICS_AUDIT.md, checks 23-38)
- Weather pressure. WeatherAPI reports sea-level pressure at every height, and it was flown as the pad's. It is now brought to the pad's height (window, browser, Launch Day, forecasts). At Lancaster that is 14 mbar, 1.4% in density, about 2 ft of apogee. A pressure you type is still the pad's own.
- Parachute opening. Drag area now grows as the sixth power of time (solid cloth, NSWC TR 86-142, as Live Launch already did; it was the square), the filling time uses airspeed instead of ground speed, and flights take 60 steps per filling time. OpenRocket's own steps were up to a third of the whole fill. Peak load is within 0.3% of a fine integration, and about 24% higher than before on the same flight (MOD3B 15.1 to 18.6 N), so egg opening checks read higher. Launch Day answers saved in memory from the old model are not reused.
- *Structural Loads*: normal force per part comes from OpenRocket at the actual angle of attack instead of a straight line from 1 degree, which left out body lift (21% low at 15 degrees). Body-tube lift is spread along the tube. Bending is checked against the free-beam closed form.
- *Structural Loads* used the design file's wall, 2.00 mm in every ARC file; the CAD prints 0.84 mm (nose tube, mid) and 1.26 mm (lower body), so tube stress read about 2.4 times too low. New *Printed wall* setting, 0.84 mm to start; 0 uses the file's.
- Launch Day's landing padding allows for gravity while the egg stops.
- Browser 3D views of a rocket without the V2 CAD (generated shape): its size was a thousand times too big, so the mass markers bunched up at the nose and *3D View* flew a 665 m rocket.

### Added (3D views)
- *Structural Loads*, *On the Rocket*: the flight's loads on the rocket itself. The wall is coloured at every point by stress (pulled on one side, pushed on the other as it bends), share of the allowable used (fins too, root to tip), bending moment or axial force. Arrows show each part's side force, thrust and drag; rings mark CG and CP; the bend is drawn enlarged with its real size in the caption. Any instant of the flight with the slider, *Play*, or *Worst moment*. Hover for the numbers under the pointer.
- *Dynamic Stability*, *Swing in 3D*: the rocket swinging back after the side gust at rail exit or burnout, in real time or slowed, with the wind, CG, CP and restoring force.
- CFD *3D Surface*: streamlines of the finite-volume solution round the body, coloured by speed; pressure is painted per pixel, hidden parts are hidden properly, and hovering reads Cp.
- Fin Lab 3D: *3D scene* shows the fin's surface pressure with the chordwise and crossflow planes standing where they were cut, see-through.
- All of them orbit, pan, zoom at the pointer and draw at a Retina screen's own pixels, as the rocket preview now does. The web page shows the same views. `view.Scene3D`, `view.Shapes`, `MeshRenderer` (paint, layers, see-through).

### Changed (web)
- Phones are locked to Launch Day. A phone means the browser reports itself as mobile, or it's a touch screen whose short side is under 600 px. That covers iPhones, Android phones, Galaxy Fold inner screens and the Surface Duo; iPads and Android tablets keep the full site. The "Full app" link is gone on locked phones. The host keeps it on a phone when signed in on /admin, so Hosting stays reachable (being on the Mac's own Wi-Fi is not enough; only a browser on the Mac itself counts as the host). The /admin page itself works on any screen.
- A web user's job panel also lists the host's own jobs while they are queued or running, marked "[host]" with no Cancel button, and the summary adds "host: 1 running". A slow queue now explains itself. Other users' jobs stay private, and only the host can cancel host jobs. `HostJobsVisibleTest`.

### Added (tabs)
- *Atmosphere* (window and web): the launch-day air and what each part does to the flight.
  - Pad pressure from a weather report's sea-level pressure (standard lapse).
  - Humid air density: vapour pressure from relative humidity and the Magnus-Tetens saturation pressure, with water vapour lighter than dry air (R_v 461.5 against R_d 287.05 J/kg K). OpenRocket models dry air, so humid flights fly at the pressure that gives dry air the humid density.
  - Density altitude.
  - Plots: density with height (today against a standard day), wind speed with height (the 1/7 power law from the surface wind against Open-Meteo's forecast levels), and wind direction with height.
  - Apogee change against a standard day as each factor is added: today's temperature and pressure, humidity, surface wind, the forecast's winds aloft. Each case is the mean of several gust seeds.
  - New `SimRunner.setPowerLawOnly` keeps a remembered forecast out of the power-law cases. `AtmosphereStudy`, `AtmospherePanel`, `AtmosphereStudyTest` (steam-table saturation pressures, standard atmosphere at 1000 m).
- *Structural Loads* (window and web): one flight's loads on the airframe from OpenRocket's own record (speed, air, thrust, drag, mass, CG, inertia, angle of attack) and its Barrowman force breakdown per component. Axial force along the body, N(x) = m_ahead (T - D) / m + drag ahead. Bending from each component's normal force at its own centre of pressure (the flight's angle of attack plus a design side gust, atan(gust / V), after the rail) against the rigid body's response, with each slice of mass pushing back; the moment closes to zero at the tail, and a test checks it. Wall stress N / A +/- M R / I on each body part's ring section. The tension side is checked against across-layer tensile strength, Bambu PLA Basic Z 35 MPa, since a tube printed upright opens its layers when it bends. The compression side is checked against thin-shell buckling with NASA SP-8007's isotropic knockdown, capped at crushing. Fin roots: one fin's share of the set's normal force at its area centroid, 6 M / (c_r t^2), against X-Y bending strength (76 MPa). Plots: moment and axial force along the body, share of the allowable used, peak moment against time. MOD3B, 3 m/s wind, 5 m/s gust: 0.29 N m peak, about 1% of the wall's allowable at a 1.5 safety factor. Joints, threads, fin tabs and fillets are not modelled; the summary says so.
- *Dynamic Stability* (window and web): the pitch motion as a damped spring at each instant. C1 = q A CNa (x_cp - x_cg), aerodynamic damping C2a = rho V A / 2 sum CNa_i (x_i - x_cg)^2, jet damping C2r = mdot (x_nozzle - x_cg)^2, f_n = sqrt(C1 / I) / 2 pi, zeta = (C2a + C2r) / (2 sqrt(C1 I)). Shows how many cycles a wobble takes to halve, the static margin against time, the turn into the wind after the rail (from OpenRocket's attitude), and the angle of attack after a side gust at rail exit and at burnout. MOD3B: 0.95 Hz and zeta 0.09 off the rail, 3.95 Hz and 0.08 at burnout. `AirframeAnalysis`, `AirframePanel`, `AirframeAnalysisTest`.

### Added (hosting)
- *Start from a message* (Hosting tab, Mac): installs an on-demand LaunchAgent, `org.arcsim.start`, that launchd runs only when asked with `launchctl kickstart gui/$(id -u)/org.arcsim.start` (*Copy Command* copies it). If Arc-Sim is closed, even after you quit it yourself, the agent opens ArcSim.app in the background, which starts hosting, and clears "quit on purpose" so *Keep running* watches it again. If Arc-Sim is open, the agent asks it to start hosting, and it does within 3 s. Put the line in a macOS Shortcuts automation (Message or Email trigger, Run Shell Script) to start the site by texting or emailing a code word. Because launchd runs the agent in your login session, as it does the login item, the shortcut needs no file path and no access to the iCloud folder. Each run is logged to `~/Library/Logs/Arc-Sim-start.log`. `RemoteStartTest`.

### Added (Launch Day)
- Egg survival check. Chute opening: the peak drag-over-mass from the moment the parachute comes out (with canopy fill), over every flight of the spread, times each egg's mass, against what an egg can take (default 49 N, the average that cracked chicken eggs pressed between flat plates in arXiv 2211.00190; padding that spreads the load raises it, so it is a field). Landing: the touchdown speed as an equivalent drop height and the least padding crush that keeps each egg under that force, d = m v^2 / (2 F); enter the padding you have to get a go or caution. The whole rocket is one body here: the shock cord's own snatch and canopy overinflation are not modelled, so the opening force is a lower bound. MOD3B, 3 m/s, 59 g eggs: opening up to 14 g, 8 N per egg; landing up to 7.6 m/s, 35 mm of crush needed at 49 N.

### Fixed
- Canopy fill never reached the flights. When the parachute comes out OpenRocket flies a second, nested copy from the pad to find the optimum delay, with copies of the listeners that share their state; that copy ran the fill and restored the full Cd before the real flight's next step, so every canopy opened instantly. The fill now stays out of that nested flight. MOD3B's opening peak: 10.1 g instant, 5.9 g with the fill. Ejection timing scatter was not affected.

### Changed
- The engines go by name only: *Full Factorial Sweep*, *Design Solver* and *Weather-Driven Design* (tabs, job names, messages, web page, docs). The weather-driven runs' output folder is now `OpenRocket/Weather-Driven Design/` (was `Engine 3/`); earlier runs moved with it. Saved field values keep working.

### Added (flight model)
- Winds aloft: when weather is pulled (window, Launch Day, the Design Solver and Weather-Driven Design on the web), Arc-Sim also fetches Open-Meteo's forecast for the site and hour: wind at 10, 80, 120 and 180 m and on the 1000-800 hPa levels (height above ground from the level's geopotential height minus the site's elevation). Flights use that profile's shape and turning with height in place of the 1/7 power law above 10 m, scaled to the flight's surface wind and turned to its direction, so weather sweeps still vary around it. No key needed; no forecast means the power law as before. *File > Use Forecast Winds Aloft* (on by default). Launch Day shows the profile used. `WindsAloft`, `WindsAloftTest`.
- Parachute opening (*File > Model Parachute Opening*, on by default, every engine): a motor's ejection fires off its label by a per-flight random amount, sd = max(1.5 s, 20% of the delay) / 3, at most 1 s (NFPA 1125's certification tolerance taken as 3 sd), and each canopy fills over t_f = 8 D0 / V (Knacke's filling distance for a solid flat circular canopy) with drag area rising as (t/t_f)^2 from 5%. OpenRocket opened every chute instantly and on time. MOD3B, 2 m/s: flight time 39.2 s before; 36.5-40.7 s over 8 seeds now (with the fill fix below), with apogee moving up to a few metres when the charge fires before apogee. Weather-Driven Design's sweep and Launch Day's spread include it through their seeds. `ChuteOpening`, `ChuteOpeningTest`.

### Added (Launch Day)
- Egg mass slider, 55-63 g per egg (ARC's range), with a box to leave the file's eggs alone: sets every mass component named "egg" (a "2 eggs" component gets twice), so CG follows and, with no weighed mass, the total too.
- Model scorecard (Launch Day only): *Save to scorecard* on a result keeps the prediction; after the flight type the apogee and time or load the altimeter log (apogee and flight time read by the flight-log reader). Per rocket: flights scored, mean miss (bias) in ft, % and s, the miss's spread, and the share of flights inside the predicted +/- (about 68% if the spread is honest). Kept per user (`scorecard.json` in their folder; the host's in the app folder). `Scorecard`.

### Added (hosting)
- Rate limits on the public link, per visitor address: 40 requests then 1 a second before sign-in, 300 then 5 a second signed in (or with the share key); 30 job starts an hour per user on top of 3 at once, and no new web job while 24 are waiting. Wrong passwords were already throttled (5 per address per 15 min, 25 from everyone). `RateLimit`, `ScorecardRateLimitTest`.

### Added (accuracy)
- Weather-Driven Design's local sweep varies the build and motor as well as the weather (*Vary motor impulse, dry mass and CG, parachute Cd and rod tilt too*, on by default, window and browser). Per sample, 1 sd: motor impulse 3% (thrust scaled, burn time kept), dry mass 1% and CG 3 mm (an override on the stage, put back after the flight), parachute Cd 5%, rod tilt 1 deg into the wind. The xlsx gets five more columns; the weather draws are unchanged. `Variation`, `VariationTest`.
- Motor thrust follows the launch temperature in every flight (*File > Correct Motor Thrust for Temperature*, on by default): thrust x (1 + 0.002 (T - 20 C)), burn shortened in step, impulse kept. 0.002/K is the measured pressure temperature sensitivity of AP/HTPB/Al composite propellant (Florczak et al., High Energy Materials 11(2), 2019). MOD3B in calm air: 248.6 m at -5 C, 254.1 m at 20 C, 257.0 m at 35 C (air density included).
- CFD drag in the flights: *Use This Drag in Flights* (CFD tab) saves the last finite-volume Cd against OpenRocket's own Cd at that speed beside the rocket file; every engine then scales OpenRocket's drag by CFD / OpenRocket at the flight's Mach, interpolated between the speeds run. A drag factor fitted to a flight log still wins (real flights beat models); both are kept and shown. `FlightCal.cfdDrag`, `CfdDragAndMeshStudyTest`.
- *Mesh Study (2D)* in the CFD tab: body and fin section on the coarse, medium and fine meshes with the fast solver, then the apparent order, Cd extrapolated to zero cell size and the fine mesh's grid convergence index (Celik et al., J. Fluids Eng. 130, 2008).

### Faster
- CFD runs are kept (`~/Library/Application Support/Arc-Sim/cfd-cache`, newest 2 GB): the same rocket file and settings again returns the stored answer at once (the solvers are deterministic), and with the fast solver a run at another speed or angle of attack starts from the nearest stored flow of the same rocket and mesh, scaled to its speed. `CfdCache`, `CfdCacheTest`.
- *Fast solver* box on the CFD tab, so runs in the window can use the warm starts and the four-window stop too (off by default: the window gives the same numbers as before unless ticked).
- Weather-Driven Design's auto-widen re-solves continue from the best design so far: the hole is cut again from the parachute's original diameter, starting at the radius found. Before, a retry treated the already-cut parachute as uncut and started the hole from zero.
- Launch Day and Compare Motors answer a repeated question (same rocket file and calibration, same settings and weather) from memory. `ResultCache`.

### Added (web and hosting)
- Finite-volume runs checkpoint every 10 minutes; a run that was going when Arc-Sim stopped (crash, Mac restart, *Restart Arc-Sim*) starts again from its checkpoint when Arc-Sim opens, as a background job for whoever started it, and its answer is then waiting in the cache. Cancelled or failed runs are not resumed. `CfdResume`, `CheckpointTest` (a resumed 2D run matches a straight one to 8 digits).
- Browser notification when one of your jobs that ran 30 s or more finishes while the tab is in the background (asked on the first click).
- Fairer queue: among equal priorities the user with the fewest jobs running goes next, and the web cores are shared equally among the users with something running, split among their jobs; running jobs pick up their new share as others start and finish. `FairQueueTest`.
- GitHub Actions runs `mvn test` on every push and pull request (`.github/workflows/test.yml`).

### Tried and left out
- Starting the Design Solver and Weather-Driven Design from the quick 3-DOF model's ballast and hole: it can't change fin height, which the solver moves a lot, so its start was far off (MOD3C took 222 passes instead of 36).
- Multigrid (2 x 2 aggregation, line Gauss-Seidel) for the 2D pressure solve: 32 passes per solve instead of 51, but each costs more; 26 s against 15 s for 300 iterations.

### Faster (same results)
- Every OpenRocket flight is about 5x quicker (MOD3C: 381 ms to 77 ms per flight on one core), bit-for-bit the same flight. `FastSim` takes out work OpenRocket redid for no new answer: the second, whole flight it flies to report the optimum ejection delay whenever the parachute opens before apogee (skipped where nothing reads that number; Launch Day and the Rocket Builder keep it), the airframe gap / diameter check it ran on every force evaluation only to raise warnings (once per configuration now), the structure's mass, CG and inertia on every RK4 sub-step (once per configuration and stage set), and automatic radii looked up through neighbouring parts on every call (pinned on OpenRocket's private flight copy, one-stage rockets only). `-Darcsim.exactSim=true` flies the old way for comparison. `FastSimTest` flies the six ARC designs and 12 of OpenRocket's own examples (two- and three-stage, side boosters, pods, clusters, dual deployment, air start) both ways and compares every recorded point, event and warning.
- Weather-Driven Design's local-weather sweep flies on every allowed core (CPU limit and browser-mode share respected) with a copy of the solved design per thread; the weather draws and gust seeds are made in the same order as before and the rows, leaderboard and summary come back in the same order. `SimRunner.copy`, `ParallelRuns`.
- Weather-Driven Design's solver asks ahead: the Newton probes, the next Levenberg-Marquardt trials, the next two or three levels of the hole-radius bisection and both sides of each pattern-search move fly together, and the solver walks them in its usual order. Same path, same design, same printout on 1 or N threads (`DesignFlightsTest`). `DesignFlights`.
- 2D finite volume: the fin section solves beside the body on a second core (each solver is still single-threaded, so the answers are identical); about 1.6x quicker. The pressure solver's preconditioner, matrix product and dot products are fused into fewer passes (2D and 3D), same sums in the same order.

- Web CFD starts warm (*Web runs stop when converged*, Hosting tab, on by default; the window is unchanged). 2D: the body first solves on the next coarser mesh and the real mesh starts from that flow; V2 template, 60 m/s, medium: settles to Cd 0.33297 by ~3,900 iterations, where a cold start is still drifting at 0.33415 after 8,000. 3D: starts from the axisymmetric flow on its own meridian; coarse V2 at 0 deg was flat (0.4552-0.4557) by ~900 iterations while the cold run was still moving. Web runs stop once four 300-iteration windows of Cd agree to 0.1% (continuity < 1e-4): two windows (the full criterion) can stop on a turning point of the slow wake swing. `FvSolver.startFrom`, `Fv3Solver.startFrom`, `Resolution`, `ResolutionTest`.

### Fixed
- Weather-Driven Design's ballast and parachute-hole changes are set exactly. OpenRocket ignores a new mass or parachute diameter within 1e-8 (relative) of the current one, so a tiny solver step could leave the old value in place and the flight depended on what was set before; the design flown is now always the design reported.
- The parachute and shock cord set in Rocket options are now the ones shown and the ones held fixed. Inspect Rocket (window and browser) applies the options first, so the "Parachute (held fixed)" list shows the options' chute (e.g. Estes Rip Stop Nylon 18, 0.457 m) instead of the file's, and a new "Flies with" line gives the parachute, Cd, mass and shock cord the run will use. Changing an option re-inspects and keeps your picks.
- A parachute option replaces the parachute picked as held fixed, or the main one (largest), everywhere. Before, it replaced the first parachute in the file, which could be a drogue while the engines held the main.
- A shock cord option changes the cord beside that parachute, and a cord length on its own (no cord picked) now takes effect; before it was ignored.
- `RecoveryOptionsTest` (5), `WebInspectOptionsTest` (2).

### Changed
- Full Factorial Sweep is off the website for everyone, the host included (tab, `/api/jobs/sweep`, `/api/jobs/preview`, `/api/gridconfig`, sweep reports): it runs in the Arc-Sim app only.
- The Compare Motors job is its own kind (`motors`) instead of borrowing Design Solver's.

### Added
- `/admin`: the host signs in from any computer through the public link (Cloudflare or ngrok) with a separate admin password (*File > Set Admin Password...* or `java -jar ArcSim.jar admin-password`; PBKDF2 like the site password, same lockout, stored as `web.adminPasswordHash`) and gets the same rights as the Mac's own browser: the Hosting tab and the long runs. The user ID `admin` is reserved. `WebAdminTest` (3 tests).
- *Keep Arc-Sim running* (Hosting tab): a LaunchAgent reopens Arc-Sim in the background within a minute when it isn't running (crash, force quit, the Mac restarting); quitting it yourself leaves a marker so it stays closed. Cmd+Q now goes through the app's own quit. *Restart Arc-Sim* on the browser Hosting tab (`/admin`) quits and reopens the app. `HostingKeepRunningTest`.
- *Through: Both* hosts on the Cloudflare address and an ngrok address at once; either one alone keeps the site up. A watchdog restarts a tunnel whose process stopped, once a minute while hosting. Both links reach the same server, so one `/admin` (on either link) sees and manages everyone; the Users table has a *Via* column (Cloudflare, ngrok, Tailscale, network).
- Hosting tab in browser mode, for the host only (the Mac's own browser, or `/admin`): address with Start/Stop/Copy/Open, web cores and memory, users with Kick/Block/Unblock All, visitors' jobs with Raise/Lower/Run Next/Cancel/Kick Its User. `/api/hosting`.
- Flight Logs tab: reads altimeter logs (CSV or text; delimiter, header, columns and units detected; pressure-only logs converted to altitude), finds launch, pad, apogee, descent rate and flight time, and fits a drag factor (boost and coast, to the logged apogee) and a parachute Cd factor (to the descent rate). Chart of log vs simulation before and after, RMS error, ARC score of the real flight, the drag factor's sensitivity to altimeter error. Saved as `<rocket>.flightcal.json` beside the .ork and applied by every `SimRunner` that opens it (engines, Launch Day), carried to rocket-option copies and solved designs; the CFD tab ignores it. Flight notebook per user with notes and a copy of each log. `FlightLog`, `FlightCal`, `/api/flightlog/*`, `/api/jobs/calibrate`. `FlightCalTest` (2), `WebFlightLogTest`.
- Launch Day: *Use the flight-log calibration* tick box, and the result says whether it flew calibrated.
- Safety and structure checks (`SafetyCheck`): ARC 2027 rules (650 g, 650 mm, body tube diameters, F / 80 N-s, parachute and shock cord, eggs, 6 ft guide), thrust-to-weight, rail exit, stability through the flight, top speed / Mach / max-Q / peak g, fin flutter along the climb (NACA TN 4197 boundary via Apogee Peak of Flight #291; PLA shear modulus from Bambu Lab data sheets scaled by infill density), opening shock at deployment, shock cord rating and length, touchdown speed. *Check Rocket* in the Rocket Builder; Launch Day shows the rules and structure items too. `SafetyCheckTest` (3).
- Rocket Builder (browser): *Fly It* (one flight with the altitude curve and ARC score), *Check Rocket*, *Mass Budget* (OpenRocket component mass analysis against 650 g), *Compare Motors* (`MotorCompare`: every ARC-legal motor in production that fits the mount, best standard delay, ranked by ARC score, one click to put it in). The builder's flights use the rocket's flight-log calibration.
- Quick solver in the browser (`QuickModel`, `/api/quick`, `quick.js`): a planar 3-DOF flight with OpenRocket's force model (Cd against Mach from an OpenRocket flight, CN and CP against angle of attack from its Barrowman calculator, axial-drag multiplier, pitch damping, wind levels, landing model). Within 1.5% of OpenRocket in apogee and 1.0% in time on the six ARC designs at 0, 3 and 6 m/s (`src/test/js/quick-validate.js`). Launch Day's *Try changes* card (ballast, wind, delay, ballast for the target, instant); models kept on the phone and the page cached by a service worker (`sw.js`), so Launch Day gives an offline estimate with no signal.
- 3D View: perspective orbit on a ground grid, exploded parts with a part list, and flight playback (*Watch in 3D* after *Fly It*) with follow / whole-flight / pad cameras.

## 1.4.0 (2026-12-08)

### Added
- Launch Day (phone layout): phones open straight into it, computers get it as the last tab. Rocket (your files or the ARC designs), motor (library search with a diameter filter, or the file's) and ejection delay, weighed mass, field or GPS, live weather; answers the ballast to add or remove for the altitude target, ARC score / apogee / time as mean +/- sd, landing distance and direction, rail exit speed, stability, and go / no-go checks (NAR 20 mph wind, 15 m/s off the rail, 1.0 cal, time window, deployment and landing speed). `LaunchDay`, `SimRunner.runDetailed`, `/api/jobs/launchday`. `LaunchDayTest`.
- ARC score column with +/- on every leaderboard (desktop and browser): |apogee - target| ft + 4 per second outside the window; at the end of a run the top 5 rows are re-flown 12 times (other gusts, wind +/-10%) and show mean +/- sd. Design Solver reports the best design's spread, Weather-Driven Design the spread across its weather samples. `ArcScore`, `TopNLeaderboard.spreadPass`.
- WebGL rocket viewer in browser mode: the mesh is sent once (gzip, int16, ~0.8 MB for the V2 CAD model, cached by hash in the browser) and drawn locally with smooth shading, point masses and captions; drag, pan, zoom and touch cost no traffic. `/api/view/{id}/mesh`.
- Hosting from the app: a *Hosting* tab and *File > Hosting...* start and stop the ngrok address inside ArcSim.app (no separate Java process), plus a menu bar icon (`HostingTray`, green dot while hosting) with start/stop, copy/open link, web CPU cores, users with kick/block, web job counts, show window and quit. While hosting, closing the window keeps Arc-Sim in the menu bar; the Dock icon brings it back. Options: start hosting at launch, hide the Dock icon (`hosting.menuBarOnly`, `-Dapple.awt.UIElement=true`), keep the Mac awake (`caffeinate -i -w`), open in the background at login (LaunchAgent running `open -g -a ArcSim.app --args --background`).
- Hosting through Cloudflare: *Through: ngrok / Cloudflare* on the Hosting tab and *Host Through* in the menu bar. *Set Up Cloudflare...* (`CloudflareSetup`) installs cloudflared with Homebrew if needed, signs in (`cloudflared tunnel login`), creates or reuses the tunnel, writes missing credentials (`tunnel token --cred-file`) and routes the hostname (`tunnel route dns --overwrite-dns`); steps already done are skipped. No data cap, unlike ngrok's 1 GB a month; works with a free DigitalPlat domain. `CloudflareSetupTest` (3 tests, stand-in cloudflared).
- Web budgets: web jobs share a thread budget of *n* cores (`CpuLimit.webCores`, default half, saved as `hosting.webCores`) and a memory budget (default 4 GB, `hosting.webMemoryGb`) with per-kind estimates; queued jobs start highest priority first, then oldest. The launchers set `-Xmx` to the web budget + 3 GB (at most 3/4 of RAM) and pass arguments through.
- Users: the sign-in page asks for a user ID (`Users`); each ID gets a session cookie, its own folder `OpenRocket/Web Users/<ID>/`, its own rockets, panels, jobs (3 at most) and log. The host sees ID, connection, current tab, address and jobs, and can kick (sign out and stop jobs) or block (ID and addresses). Programs can send `X-ArcSim-Key` with `X-ArcSim-User`. The page shows *Signed in as* with *Sign Out* and returns to the sign-in page when kicked.
- Shared links leave out the multi-hour runs: Full Factorial Sweep (tab and API), Live Launch, the 2D/3D finite-volume solvers and the Fin Lab 3D model. The host's own browser keeps them. `WebUsersTest` (7 tests).
- Browser mode now matches the desktop window: File/Help menu bar, the nine tabs in the window's order (Full Factorial Sweep, Design Solver, Weather-Driven Design, Geometry Exporter, Rocket Builder, Component Library, Data Viewer, CFD, Fin Lab), the same forms and hints, Inspect Rocket with ballast/parachute/fin-set choices, live leaderboards, the Log panel, a job list with Run at once / CPU / Copy Log / Clear Log / Cancel All, all in the Metal / Ocean look. The previews are the app's `RocketPreviewPanel` drawn on the server (drag, pan, wheel). CFD (Rocket, Live Launch) and Fin Lab are the window's own panels served as pictures with the page forwarding input (`Views`, `Dialogs`); unchanged frames return 204. The old Flight and Settings tabs are gone like in the window: Preferences and Set Access Password are in the File menu. Several jobs run at once in browser mode too. `WebViewsTest` (5 tests).
- Per-part CAD export (`CadParts`): every part as its own binary STL and OBJ, placed for printing, with a `parts.csv` (size, volume, triangles, source). ARC V2 airframes give the six Onshape parts plus one fin; other rockets give one closed solid per body section plus one fin.
- Design Solver writes `<solved .ork name>_parts/` next to the solved design (desktop, browser mode and the CLI), and has a *CAD parts* mesh-source box.
- Weather-Driven Design writes the main design's parts to `<name>_weatherdesign_<time>_parts/` alongside the whole-rocket STL/OBJ.
- Geometry Exporter: *Each part separately* (on by default) writes a `parts/` subfolder.
- Fixed public address through ngrok's free dev domain (`https://<name>.ngrok-free.dev`, same every time): `web --ngrok` or *File > Public Fixed Address...*, which picks ngrok or Tailscale Funnel.
- ngrok: if another agent already holds the dev domain (for example a hand-run `ngrok http 8080`), Arc-Sim stops with a message naming it instead of reading that agent's link off port 4040 and handing it out as its own (visitors got ERR_NGROK_8012). Only a tunnel forwarding to Arc-Sim's own port is accepted. ERR_NGROK_334 gets a plain explanation.
- Fixed public address with a password: *File > Public Fixed Address...* / `web --funnel` turns on Tailscale Funnel (`https://<mac>.<tailnet>.ts.net`, same every time, no domain) and visitors sign in with the access password. `password` command, *File > Set Access Password...* and the Settings tab set it. Salted PBKDF2-SHA256 hash, per-visitor and global lockouts, 30-day cookie, password change signs everyone out. `WebPasswordTest` (5 tests).
- Share key and password hash live in `.arc-sim-access.properties` (git-ignored, owner-only), not the settings file; earlier keys move over automatically.
- `web --keyed`: key required from other computers while staying on 127.0.0.1, for a tunnel you run yourself (README: Tailscale Funnel gives a fixed `*.ts.net` address without owning a domain).
- Public link through Cloudflare: `web --public` / *File > Share Publicly with Cloudflare...* runs `cloudflared` (quick trycloudflare.com tunnel, optional `--allow` email one-time-PIN gate, or a named tunnel on your own domain with `--tunnel NAME --hostname HOST`). Arc-Sim stays bound to 127.0.0.1 in public mode.
- Remote visitors (shared link or tunnel) are confined to `OpenRocket/` and `motors/`, may upload only rocket, motor and data files, don't see host paths, and can't change settings. Cookie is `Secure` over https.
- Shared browser mode: `web --share` / *File > Share Browser Mode on Network...* listens on the network and admits other computers that present the share key (link, then cookie). Requests through a proxy or tunnel count as remote. Remote visitors cannot change settings. `--new-key` replaces the key. `WebShareTest` (6 tests).

### Changed
- Design Solver and Weather-Driven Design show their final design in a message box in browser mode (the Log used to carry it), and any failed job says so in one.
- Browser mode has no Log panel any more (nor Copy Log / Clear Log): the app's log mixed every user's lines and host details, so `/api/log` now answers 404 to visitors. Short messages show in the status bar for 8 s and warnings in a message box; progress, results and errors stay in each tab and the job rows.
- Remote visitors write only in their own `OpenRocket/Web Users/<ID>/` (uploads, saves, outputs) and read `OpenRocket/Designs/` and `motors/`; the key in a link now leads to the sign-in page instead of straight in. *Run at once* in browser mode is the web core budget, capped at the Mac's core count.
- Weather-Driven Design's margin fin exports are one fin laid flat (`..._fin_wind<speed>ms_<plus|minus><n>sigma.stl/.obj`, so conditions with the same wind no longer collide) instead of the whole four-fin set around the body.
- Fin meshes take the fin thickness from the .ork (the V2 airfoil fin is scaled from its 2.66 mm; the generated plate used a fixed 3 mm).

### Fixed
- A web job cancelled (or its user kicked) in the instant after it was handed to the executor but before it began stayed "running" forever and held a web core; it's now taken back and marked stopped.
- Browser mode used to trust any request from this computer, so a tunnel or proxy running here would have exposed it without a check; those requests now count as remote.
- Generated nose-cone tip triangles were wound inside-out, and the generated fin plate had mixed winding, so their normals and volumes were wrong in STL/OBJ exports.

## 1.3.0 (2026-12-07)

### Added (component library, ARC designs, browser mode)
- Browser mode: `java -jar ArcSim.jar --web` or *File > Open Browser Mode* serves the whole app (Rocket Builder with undo/redo and live stability, flight simulation, The Full Factorial Sweep, Design Solver and Weather-Driven Design with progress, cancel and PDF reports, Component Library, Data Viewer, settings) at `127.0.0.1:8765`. Local only, same-origin writes only, file access confined to the Arc-Sim folder. No external web libraries.
- Component Library tab and `com.arc.sim.lib`: motor browser with thrust curves, `.eng`/`.rse` import into `motors/` (loaded at every start) and ThrustCurve.org sync of every motor OpenRocket lacks; filaments from the Bambu Lab data sheets; print profiles with a thickness-dependent density model calibrated to the weighed V2 fins; extra materials (solid filaments, ripstop); a parachute catalog (Fruity Chutes, TFR, PML, Rocketman, generic) with published masses; a shock-cord catalog (Rocketman tubular nylon plus every OpenRocket line material); payload presets for the ARC 2027 eggs. User entries persist in `arc-sim-library.json`.
- Rocket options group in the Full Factorial Sweep, Design Solver and Weather-Driven Design (motor and delay, payload, parachute, shock cord, ballast, print profile). Runs on a modified copy in `OpenRocket/Prepared/`.
- ARC designs MOD1E, MOD2A, MOD2B, MOD3A, MOD3B and MOD3C bundled in the jar and in `OpenRocket/`, with an *ARC designs* menu in every engine and in the Rocket Builder.
- Rocket Builder: *From catalog* rows for parachutes and shock cords, a *3D print* row for printed parts, and a *Library* menu (open ARC design, apply a print profile to every printed part, replace the payload).
- CLI commands `web`, `motors`, `motorsync [--cert]` and `prepare`.
- Tests: `ComponentLibraryTest`, `DesignsAndOptionsTest`, `WebServerSmokeTest` (17 tests).
- `java -jar ArcSim.jar <command>` runs the command-line tool (`fullsweep`, `design`, `web`, `motors`, `motorsync`, `prepare`); with no command it opens the window as before.

### Changed (repository layout)
- `PHYSICS_AUDIT.md` and `WINDOWS.md` moved to `docs/`; Live Launch screenshots in `docs/screenshots/`. README has a *Repository layout* section.
- Removed the stale `ArcSim-new.jar`; `ArcSim.jar` is the 1.3.0 build.
- `.DS_Store` files untracked; `OpenRocket/Prepared/` and `OpenRocket/Designs/` (written by the app) ignored.

### Changed (ARC V2.1 CAD and print masses)
- CAD template updated to the 2026-12-04 `ARC_V2_1` export: 726.84 mm airframe (upper 160 mm, transition 114.84 mm, lower 300 mm), through-the-wall fins tapering 2.41 to 3.00 mm (2.66 mm area-weighted in OpenRocket), meshes regenerated from the STEP files.
- Print masses re-estimated by slicing every part (0.20 mm, 2 walls, 5/3 solid layers, 15% infill) instead of scaling raw CAD volume; the model reproduces the 306 g PLA Basic weigh-in at 1.2406 g/cm³ (TDS 1.24) and the 180.6 g PLA Aero weigh-in at 0.7322 g/cm³. V2.1: Basic 308.34 g, Aero 181.97 g. CG overrides at the centroid of the extruded material.
- B-rep volumes use adaptive integration: OpenCascade's default overstated the airfoil fin by 2.3%.
- Templates built from the 2026-12-04 CSWARCMOD1E (eggs, altimeter, parachute, shock cord masses kept), nose and transition shapes fitted to the CAD profiles, two printed rail guides added for drag.
- Fixed: the template's motor mount sat 12 mm inside the airframe (OpenRocket's BOTTOM offset is positive aft); it now stands 12 mm proud as in the CAD.
- Templates tuned to ARC 2027 (800 ft, 37 to 40 s): PLA Basic on F42T-4 with 47.3 g ballast and a 20 in chute; PLA Aero on F20W-4 with 113.3 g ballast and a 470 mm chute.


### Fixed (Fin Lab flow field)
- The *Flow Field* viewer could not switch views once a run had loaded its frames: each run replaced the last, and the 2D section view and the 3D fin view only changed when a run finished. A *Run* picker now keeps the last eight runs (2D and 3D, static and active) and switches the view to match, keeping playback going. Changing the 2D / 3D model also brings up the latest run of that kind. *Mesh lines* and *Reset View* are enabled for 2D runs and *3D plane* for 3D runs.
- An active 2D run no longer throws away the frames of the last active 3D run, or the reverse.
- `LaunchStudy.Config.canopyColdIterations` (default 25,000) replaces a hard-coded limit.

### Changed (Live Launch frame density)
- A frame every 0.25 s by default (was 1 s), plus adaptive frames wherever the airspeed would change by more than 8% between neighbouring frames of the same model (`Config.maxSpeedStep`, relative to the larger airspeed or a quarter of the model's peak, gaps no shorter than 10 ms). Eight frames through the canopy fill (was four), at 0.5 to 1.0 of $t_f$. `CSWARCMOD1E.ork`: 183 frames (was 45).
- Frames solve in parallel: the body, the fin section and the canopy each run their own warm-start chain on a pool sized by the CPU limit, and spare cores split the canopy descent into blocks warm-started from one cold deployment frame. 183 frames in 22.7 min on 2 cores, against 45 in 18.8 min before. `Listener.frame` may now arrive out of time order and from several threads.
- *Follow the solver* moves to the end of the unbroken run of solved frames, so it steps forward while frames finish out of order.
- New *Max airspeed change per frame (%)* control. The frame-interval setting is stored under a new key, so an old saved 1 s does not hide the new default.
- Integrated results unchanged to the digits reported (apogee 207.2 m, descent 7.81 m/s, peak opening 19.7 N); the rail frames now resolve the low-speed Cd (0.448 at 8.1 m/s).
- 1 more test in `LaunchTest` (airspeed step between neighbouring frames, frame count against the 1 s schedule); the fill test now wants seven frames inside $t_f$. 94 tests.

### Fixed (Live Launch physics audit, see docs/PHYSICS_AUDIT.md)
- Fin-section leading edge under-resolved: the first wall face carried Cp 1.35 (the bound is 1) and the section 3 times its friction in pressure drag. The leading-edge spacing now follows the leading-edge radius; four-fin Cd 0.152 to 0.093 smooth, 0.162 to 0.113 rough. Affects the *Rocket* tab too. Fin sections use SIMPLE 0.5 / 0.2, which the fine leading edge needs.
- Rough-wall SA diverged at a resolved rounded leading edge, where the boundary layer is thinner than the grains; roughness now starts where the leading-edge circle ends (`Settings.roughnessFromX`). The formulation was checked against NASA's Turbulence Modeling Resource and is unchanged.
- Convergence: a frame now also needs its total x-momentum imbalance under 5% of its drag. The canopy's wall Cd had settled while its wake held 27% of the momentum; canopy C_D0 now 0.782 to 0.785 across the descent (was 0.797 drifting to 0.785). New `FvSolver.xMomentumResidual`, `controlVolumeDrag`, `momentumImbalanceCd`.
- Rocket-frame drag force on the axial dynamic pressure the CFD solved (was full airspeed).
- Fin and lug air from OpenRocket's logged temperature and pressure (was ISA at the height above ground).
- Opening-frame loads at the re-flown airspeed (OpenRocket's instant opening had already slowed the rocket).
- 3-DOF integrator rebuilt on a `Vehicle` interface: RK4 rail phase, exact time grid, interpolated touchdown, parabolic apogee; finer samples through the opening.
- Tracers: Ito drift grad K and K = nu_t / 0.7, so a dye stays well mixed.
- One Sutherland constant throughout.
- `PhysicsTest`: standard atmosphere, powered ascent, terminal velocity, ballistic arc and wind drift, Pflanz opening, step-size convergence, well-mixed tracers, discrete momentum conservation, fin leading-edge resolution. 93 tests.
- Results: ascent Cd 0.422 to 0.439 against OpenRocket's 0.436 to 0.445; apogee with the CFD drag 210.2 m against OpenRocket's 208.3 m.

### Changed (Live Launch fidelity)
- Canopy solved as a thin shell open at the mouth, so the air inside it is part of the solution, with an optional spill hole. Flat-area C_D0 0.786 to 0.796, inside Knacke's measured 0.75 to 0.80 for flat circular canopies; the old closed-body model gave 0.70 and is still selectable. Validated on Hoerner's hemispherical cup (1.587 against 1.42) and hemisphere (1.376 against 1.17). `AxiMesh.Spec.solidRule` lets any thin solid be meshed.
- Canopy opening follows Knacke: fill time t_f = n D0 / V_s with n = 8, drag area as (t / t_f)^6, with four frames inside the fill. Peak opening load 20.1 N against 25.7 N for an instant opening.
- Body CFD uses the .ork finish as wall roughness; fins are solved with the planar fin-section CFD at every frame, warm-started.
- Every frame iterates until Cd settles (0.05% between successive 100-iteration means) instead of a fixed 400 iterations.
- Base drag anchored to Rigas et al. (J. Fluid Mech. 2014): this solver gives base Cp -0.240 (coarse) and -0.221 (medium) on their blunt-based body at Re_D 1.88e5 against about -0.117 measured; the raw value is kept and exported. Ascent Cd 0.474 to 0.490 against OpenRocket's 0.436 to 0.445 (was 0.506 to 0.537).
- New `CfdTrajectory`: the flight re-flown in 3-DOF with the CFD drag (thrust, mass, density and wind from OpenRocket; thrust along OpenRocket's attitude in the burn). With OpenRocket's own Cd it reproduces OpenRocket's 6-DOF apogee and flight time within 1.5%. New *Results* tab with the drag breakdown, the re-flown trajectory and the validation table; the CSV gains the breakdown columns and the re-flown trajectory.
- `LaunchTrajectory` reads OpenRocket's wind log; an event is labelled only on its nearest frame.
- Docs corrected: under the parachute OpenRocket counts only the canopy's drag, not the body's.
- 3 more tests in `LaunchTest` (canopy shell watertight, 3-DOF re-flight against OpenRocket, Knacke inflation).

### Added
- *Live Launch* sub-tab in the CFD tab (`LaunchTrajectory`, `LaunchStudy`, `LaunchPanel`): flies the `.ork` in OpenRocket and solves a CFD frame every interval (1 s default) and at rail clear, burnout, ejection, deployment, apogee and landing. Body frames use the axisymmetric finite-volume solver at the frame's airspeed and atmosphere, warm-started from the previous frame with velocity, flux and turbulence scaled by the speed ratio and pressure by its square (about 8.5 s a frame instead of 79 s cold). From deployment the inflated canopy is solved as a body of revolution ($D_p = 0.70\,D_0$, crown 0.6 $R_p$ deep, vent at 0.25 $R_p$) and reported on the flat and projected areas with the canopy-only descent rate. Trajectory view with rocket and parachute icons, flight-phase timeline with seek, flow-field playback that can follow the solver as frames arrive, Cd, drag, altitude and airspeed plots against OpenRocket, frames CSV export. *Flight View* (`FlightView`): the CFD heatmap of the *Rocket* tab's flow-field viewer (any quantity, contours, streamlines) around the rocket at its flight angle, or around the canopy with the rocket hanging below, blended in time between solved frames so it changes continuously during playback, with moving tracers (eddy-viscosity random walk in the boundary layer and wake), wheel zoom, and the ground at the pad and touchdown. `FieldView.vertexValues` is shared by both views. 4 tests in `LaunchTest`.
- The CFD tab is split into *Rocket* and *Live Launch* sub-tabs.

### Added (Fin Lab)
- *Fin Lab* tab (package `com.arc.sim.fin`) for the WYVERN fin study, split out of the CFD tab. One fin turning about its hinge, laminar, Spalart-Allmaras or transitional (SA-BCM, with the freestream turbulence intensity as an input), static sweeps and commanded motions (sine, servo step, doublet), CSV export.
  - 2D section model: rotating-frame Navier-Stokes on a body-fitted O-grid (`OMesh2D`, `AerofoilSolver`, `AerofoilStudy`) against a Hess-Smith panel method and Theodorsen/Wagner theory. Point-vortex far field from the enclosed circulation, Venkatakrishnan limiter, a 480 × 180 preset and a 40-chord far field on the fine meshes.
  - 3D model: the right-triangular fin on a reflection plane or no-slip wall, turning about a hinge axis normal to the wall (`FinPlanform`, `FinMesh3D`, `FinSolver3D`, `FinStudy3D`). Sheared H-grid fitted to the fin's faces, alternating-direction line solvers, chordwise and crossflow slices, surface Cp, spanwise loading and centre of pressure. Vortex-lattice reference with the wall image (`VortexLattice`).
  - 10 tests in `FinLabTest`, including the Bertin & Smith vortex-lattice example and the exact Theodorsen function.

### Changed
- Rocket Builder (and the other previews) draw the ARC V2 CAD model with a depth-buffered software renderer (`MeshRenderer`) instead of Java2D polygons in painter's order: smooth vertex normals with creases kept above 38°, a fill light, 2 × 2 supersampling at rest and full speed while dragging, rendering spread over the CPU-limit pool. Fins and the fin-body joint no longer break into jagged edges when zoomed. Zoom goes to 24 × toward the cursor, and right-drag or Shift-drag pans.
- CFD tab back to the rocket solver only; `AxiMesh.graded` is public for the fin meshes.

### Added (earlier in this release)
- CFD tab: fast panel / boundary-layer / vortex-lattice solver and a finite-volume SIMPLE/SIMPLEC + Spalart-Allmaras solver (axisymmetric body, planar fin section, rough-wall extension), flow-field viewer with streamlines, surface Cp and Cf, Cd vs Mach, CN and CP vs angle of attack, stability margins, 1-DOF apogee from the CFD drag curve, fin design sweeps with save-to-.ork, PDF report, and OpenFOAM case read/write (2D wedge of the built-in mesh, 3D snappyHexMesh case around a watertight outer mould line). 10 validation tests in `CfdTest`.
- ARC V2 CAD template (Onshape `ARC_V2_1`, STEP AP242) as the default 3D shape for the Design Solver and Weather-Driven Design previews, the Geometry Exporter and the Rocket Builder. A shared *ARC V2 CAD model* toggle (`mesh.source`) switches back to the generated mesh; the Geometry Exporter and Weather-Driven Design output groups carry their own checkbox, which covers the STL/OBJ for the main design and the margin fin sets.
- `OpenRocket/ARC_V2_template.ork` (PLA Basic, weighed 306 g) and `ARC_V2_template_aero.ork` (PLA Aero, weighed 180.6 g): CSWARCMOD1E edited to the CAD, per-part masses scaled from the CAD volumes to the weighed totals. Every engine's rocket-file row has an *ARC V2 template* menu for both, the preview panels have a print-material box, and Rocket Builder's New Rocket starts from the chosen one.
- The CAD is used only when the loaded rocket has the template airframe; otherwise the generated mesh is used and the preview says why. Fins follow the loaded fin set.
- `CadModelTest` (10 tests).
- CFD views: *3D Surface* tab (rotatable rocket coloured by surface Cp, using the ARC V2 CAD when it matches the loaded rocket), smooth per-pixel field shading with contour lines, zoom presets (whole rocket, nose, base and wake), plot hover readout, right-click PNG export and CSV copy on every plot, Pareto front on the fin-sweep scatter, and a surface-pressure page in the PDF report.
- CPU limit (status-bar *CPU* button, on/off): caps engine threads and the shared CFD pool at N cores; pins the process to chosen cores on Windows and Linux; *Efficiency cores only* on macOS; optional lower priority. Saved and re-applied at start-up (`CpuLimit`, `CpuLimitDialog`, 3 tests).
- Jobs run side by side. Every run (engines, exports, reports, CFD) gets its own row along the bottom of the window with a status, progress bar and count, elapsed time, ETA and its own Cancel; *Run at once* sets how many run together (the rest queue), *Cancel All* stops everything. While more than one job runs, each line a job prints to the log carries its number, for example `[#2]`.
- Full 3D finite-volume option in the CFD tab with the fins in the mesh: one-fin symmetric sector at 0°, half rocket at an angle of attack, fins as solid cells following their section, rough-wall log law on the fins, all CPU cores. New *Cross Section* view (body and fins in section, crossflow arrows), two-plane *Flow Field* (fin plane and plane between fins), 3D Surface coloured on body and fins, 3D series in the Cp, Cf, drag and CN plots, a cross-section page in the PDF report, and a cell/memory/time estimate before the run. `Mesh3D`, `Fv3Solver`, `Field3D`, `CrossSectionView`; 3 new tests.
- `ArcSim.bat` starts Java with `-XX:MaxRAMPercentage=70` so the 3D solver has room.
- Classic look for the whole app: Metal/Ocean theme (`Theme.java`) with dark instrument canvases for plots, previews and the log, replacing the old dark theme.
- Windows setup: `Install-Windows.bat` (Java 17+ check, optional Java 21 install via winget, Desktop and Start-menu shortcuts, `uninstall`), `ArcSim-Debug.bat`, `docs/WINDOWS.md`, and the Maven wrapper (`mvnw`, `mvnw.cmd`) so the project builds without a separate Maven install.

### Fixed
- Name lookups for motors with several thrust curves now use the curve made from certification data when OpenRocket's first curve gives no source. Affects 13 motors, among them the AeroTech F20W/L (first curve 60.6 Ns, NAR-data curve 51.7 Ns): MOD3B on the F20W-4 drops from 949 ft to 726 ft in calm air. Motor tables show every curve with its point count and source, and the run log names the curve used.
- Custom materials and imported motors no longer vanish when the app closes.
- OpenRocket's DEBUG logging no longer floods the console (new `logback.xml`, OpenRocket at WARN), which also speeds up long sweeps.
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
- Full Factorial Sweep summary CSV was written in the system code page (Windows-1252 on Windows); it is now always UTF-8.
- "Use Current Location" no longer tries to launch the macOS-only CoreLocationCLI on Windows and Linux.

## 1.2.0 (2026-11-08)

### Fixed
- Wind shear profile passed speed and direction to OpenRocket's `addWindLevel` in the wrong order (it takes altitude, speed, direction, stddev). Since commit aa3a38d (2026-07-30) every simulation that used the shear profile had an effective wind speed equal to the wind direction in radians (0 to 6.1 m/s), while the real wind speed only set a direction. Apogee therefore drifted with `windDir` (about 30 m between 0 and 350 degrees at 11 m/s) and barely responded to real wind speed. Results produced with the app after that commit are not valid and should be re-run: `Weather-Driven Design/..._20260802_173320`, `Weather-Driven Design/..._20260903_153133`, `Full Factorial/..._20260827_*`, and any solve made with the app after 2026-07-30.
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
