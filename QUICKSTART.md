# Arc-Sim Quickstart Guide

A plain-language walkthrough for getting Arc-Sim running and using it for the first time. For the technical details on how each engine works internally, see `README.md`.

## 1. Requirements

- A Java 17 (or newer) runtime. If you don't already have one, grab the free Eclipse Temurin build for your OS from [adoptium.net](https://adoptium.net) and install it first.

## 2. Installing

You should have a folder with at least these files in it:

| File | Purpose |
|---|---|
| `ArcSim.jar` | The application itself — everything's bundled inside, nothing else to install |
| `ArcSim.app` | The app for macOS: double-click it. Puts an icon in the menu bar; needs to stay next to `ArcSim.jar` |
| `ArcSim.command` | Opens `ArcSim.app` from Terminal |
| `ArcSim.bat` | Double-click launcher for Windows |
| `sweep_grid.properties` | Default configuration for Full Factorial Sweep |
| `QUICKSTART.md` | This guide |
| `README.md` | Technical/engineering documentation |

Copy the whole folder anywhere convenient — Desktop, Documents, an external drive, doesn't matter, nothing's hardcoded to one location. Just keep all the files above together in the same folder, since the launchers expect `ArcSim.jar` to sit right next to them. Arc-Sim only ever reads and writes files inside this folder (your `.ork` files, run output, and a hidden settings file, `.arc-sim-config.properties`, written next to `ArcSim.jar`). Nothing gets installed or written anywhere else on your machine, so feel free to move, copy, rename, or re-zip the whole folder — it keeps working wherever it lands.

*macOS*: double-click `ArcSim.app` (or `ArcSim.command` if you'd rather see a Terminal window). Neither one is code-signed or notarized — that requires a paid Apple Developer account — so the first time you open either, macOS will refuse and call it "unidentified developer." Right-click it and choose *Open* once, confirm, and after that it opens normally with a plain double-click from then on.

*Windows*: double-click `ArcSim.bat`.

If either launcher complains that Java wasn't found or is too old, go install/update it from [adoptium.net](https://adoptium.net) — grab the "JRE" or "JDK" build for your OS, version 17 or newer — and try again.

## 3. First-run setup

The first time Arc-Sim starts, a one-time setup window pops up with a single optional field:

- *Weather API key (optional)*: only needed if you want to use Weather-Driven Design or the "Use Current Location" button, both of which pull live weather data. Get a free key at [weatherapi.com](https://www.weatherapi.com) if you want it. You can skip this for now and add it later (Section 6, Settings).

Click *Get Started*. This only happens once.

Every file dialog in the app (open `.ork`, grid config, output folders, Data Viewer) starts in the same folder as `ArcSim.jar`/`ArcSim.command` on each launch, then follows you to wherever you browse next for the rest of that session. There's no separate working-folder setting to configure or accidentally get out of sync with where you actually keep the app.

## 4. The three engines (plus Geometry Exporter, Rocket Builder, Component Library, Data Viewer, CFD and Fin Lab)

Arc-Sim opens with one tab per engine, plus six utility tabs: Geometry Exporter, Rocket Builder, Component Library, Data Viewer, CFD and Fin Lab. Each engine tab has its own form, a *Run* button, a progress bar, and a live log at the bottom of the window.

1. *Full Factorial Sweep*: point it at a `.ork` rocket file and it exhaustively tests every combination of wind, temperature, pressure, launch angle, and launch site in a grid, producing a full results table (`.parquet` plus a `.csv` summary). Each swept parameter gets its own row in the tab — *range1* to *range2* at *step count*, editable right in the GUI, no need to hand-edit a config file. A *Grid preset* dropdown (Quick/Standard/Fine) fills in all seven rows at once as a starting point. Sites use the same picker as the Design Solver and Weather-Driven Design (check any combination of the two presets and/or Custom lat/lon/alt, with a "Use Current Location" button) — every checked site gets swept as its own axis. The safety cap and thread count still live in `sweep_grid.properties` (click "Edit sites/safety cap..."); "Load ranges from file" / "Save ranges to file" sync the on-screen ranges and sites with that file if you want to reuse a grid later. Worth clicking *Preview combination count & time estimate* first — it times a few real simulations on your machine, so the estimate reflects your hardware. If a run gets cancelled or fails partway through, the *Resume from index* field auto-fills with a safe restart point, so clicking *Run* again picks up where it left off instead of starting over (this writes a second output file covering just the remainder; every row has a `grid_index` column so the two files can be merged). Once a run finishes, *Generate PDF Report* turns it into a short, shareable summary — run stats plus any conditions that met both targets.
2. *Design Solver*: give it a target apogee and flight-time window plus one fixed set of conditions, and it solves for ballast weight, fin height, and parachute spill-hole size to hit those targets, saving a new `.ork` file with the solved design and a `_parts` folder next to it with every part (nose, tubes, transition, one fin, ...) as its own STL and OBJ, ready to slice.
3. *Weather-Driven Design*: pulls live current or forecast weather for a launch site (set a future date/hour and click *Fetch Forecast* to plan ahead of a launch day, within your weatherapi.com plan's forecast window) and runs an end-to-end pipeline against it in one click — solve, export, sensitivity check, spare fin sets, solved in parallel. Needs the weather API key from setup. *Generate PDF Report* is available once a run finishes.

Each engine also has a *Rocket options* group for trying a different motor, delay, payload, parachute, shock cord, ballast or print profile without editing the `.ork`. The engine runs a modified copy from `OpenRocket/Prepared/` and logs what it changed. The *ARC designs* menu next to the rocket file opens any of the team's MOD1E to MOD3C rockets.

And the utility tabs (not simulation engines — no target/atmosphere inputs, no Run button):

- *Component Library*: motors (search, thrust curves, import, ThrustCurve.org sync), filaments and print profiles with a density calculator, materials, parachutes, shock cords, payload presets and the ARC designs. Your own entries are saved in `arc-sim-library.json`.
- *Geometry Exporter*: exports a 3D-printable/CAD-importable mesh (STL/OBJ) of your rocket's outer shape, plus each part on its own in a `parts` subfolder (untick *Each part separately* to skip that), for a quick physical mockup or CAD sanity check. The preview here (and on Weather-Driven Design's tab) shows just the outer shape, fins, and any rail buttons/lugs — internal mass callouts (ballast, altimeter, recovery hardware, etc.) are left off to keep it readable; open the same rocket in Rocket Builder if you want to see those labeled.
- *Rocket Builder*: a from-scratch `.ork` editor. Add, remove, and reposition components (nose cones, body tubes, transitions, fin sets, parachutes, mass components, and more), edit their geometry and materials, assign a motor to a motor mount from the bundled thrust-curve database, and save the result as a new `.ork` file — all without leaving Arc-Sim.
  - *Stability readout*: a live caliber margin shows above the preview as you build, color-coded (unstable/marginal/stable/overstable), along with the CG, CP, and mass it's computed from.
  - *Undo/redo*: every edit — geometry, material, position, motor assignment, adding or removing a component — can be undone and redone, via the toolbar buttons or Ctrl+Z / Ctrl+Y.
  - *Custom materials*: click the "+" next to any material dropdown to define one by name and density — it's saved and available in every material dropdown from then on.
  - *Custom motors*: in the motor picker (click "Select Motor..." on any motor mount), either *Create Custom Motor...* (hand-enter designation, diameter, length, burn time, total impulse, masses, and delays — builds an idealized thrust curve matching your numbers exactly) or *Import Motor File (.eng/.rse)...* to load a real thrust-curve file. Both show up in a "Custom / Imported Motors" table in the picker alongside the bundled database. Imported files are copied into the `motors/` folder and load at every start. Hand-defined motors only last for the current session, so re-define one before reopening a rocket that uses it.
  - *Catalog parts*: parachute and shock cord editors have a *From catalog* row (real products with published masses), printed parts have a *3D print* row that picks the density from a print profile, and the *Library* menu applies a print profile to every printed part or swaps the payload.
  - The first time you save a brand-new rocket, "Save As" defaults into `OpenRocket/Rocket Builder/` next to the app, matching the other tools' output folders.
  - Everything you build here — including small appendages like rail buttons and launch lugs, which also show up in the preview and the CAD export now — feeds straight into every other engine's physics with no extra steps, since Arc-Sim runs the same real OpenRocket component tree and simulation engine everywhere.

- *CFD*: aerodynamics of the loaded rocket. Click *ARC V2* (or browse to any `.ork`), set the airspeed, and:
  - *Run Fast Analysis* (a few seconds): drag breakdown, Cd vs Mach, normal force and centre of pressure vs angle of attack, stability margins, and an apogee estimate from the CFD drag curve beside OpenRocket's own.
  - *Run Finite Volume* (several minutes; *Cancel* stops it): a full flow solution around the body plus the fin section. The *Flow Field* tab shows speed, pressure or eddy viscosity with streamlines (wheel to zoom, drag to pan, double-click to reset); *Convergence* shows the residuals. It also writes an OpenFOAM case folder you can open in OpenFOAM if you have it.
  - *Model: Full 3D, fins in the mesh* (hours): the same *Run Finite Volume* button solves the whole rocket with the fins in the flow. Leave *3D angle of attack* at 0 for drag (it solves one fin's slice and mirrors it); set it to a few degrees for normal force and centre of pressure. The line under the box shows the cell count, memory and expected time before you start. *Cross Section* then shows a slice across the rocket with the fins.
  - *Fin Sweep*: set ranges for root chord, tip chord, span and sweep, pick a target apogee and a stability band, and it ranks every combination. Select a row and *Save Selected Design as .ork* to keep it.
  - *Generate PDF Report* bundles the numbers and figures. Output goes in `OpenRocket/CFD/` next to the rocket file.
  - *Live Launch* (the second sub-tab under CFD): pick the rocket, set the wind and atmosphere, and click *Simulate Launch*. It flies the rocket in OpenRocket, then solves the flow around it every quarter second, at every event, and more often wherever the airspeed changes quickly, up to and including the parachute and landing (183 frames for a 35 s flight; about 23 minutes on 2 cores, and much less on a laptop with more, since the rocket and the parachute solve on separate threads). Raise *Frame every* to 1 s for a quick look. Press *Play*, or drag the timeline, to watch the flow change through the flight. Leave *Follow the solver while it runs* on to watch frames as they finish. *Flight View* shows the same CFD heatmap as the *Rocket* tab's flow-field viewer, wrapped around the rocket (or the parachute) at its real flight angle. It changes continuously as the launch plays. Pick the quantity in the box above it, and use the mouse wheel to zoom in. *Results* puts the CFD drag next to OpenRocket's, and shows the flight re-flown with the CFD drag: apogee, descent rate, flight time and the parachute's opening load.
- *Ask* tab (the first one): say what you want the way you'd text it, like `gimme 3c at higgs on 01/03 with the f15-4` or `how windy is it saturday`, and press Enter. Keep going with `what about the 20` or `same but in petg`. Run something in any tab, then ask `what does the cfd run tell us` or `interpret all my results`, and she says what it means and what to do about it. It answers rocket questions too, and you can just talk: `so are we cooked?`, `how do we fix it`, `you sure?`. With Voicebox installed it reads the answers aloud (tick *Talk*); the Voicebox app can stay closed. She keeps talking while a job runs (`how long left`, `cancel that`). *Clear chat* empties the window. `What can you do?` lists everything.
- *Wind Tunnel* tab: the WYVERN bench tunnel, simulated. Drag the slider to turn the fin, or *Run Sweep*, *Speed Test* or *Test All 20 Fins*. *Add Log* puts a real balance CSV beside the prediction.
- *Fin Lab* tab: one control fin turning about its hinge, the simulation side of the WYVERN fin study.
  - Pick *2D section* (minutes) or *3D fin on a wall* (the triangular fin itself; tens of minutes on the medium mesh, hours on the fine one). The line under *Mesh* shows the cell count, memory and an estimated time.
  - Choose the section, hinge, airspeed and flow model: *Laminar*, *Turbulent* (Spalart-Allmaras), or *Transitional* (SA-BCM; set the tunnel's turbulence intensity).
  - *Run Static Sweep* gives normal force, drag and hinge moment against deflection, next to the panel method (2D) or the vortex lattice (3D). Tick *All four sections* to run them side by side.
  - *Run Active Motion* drives the fin with a sine, a servo step or a doublet and plots the response against Theodorsen/Wagner theory.
  - *Flow Field* has a slider and *Play*. In 3D, pick the chordwise slice, the crossflow slice (streamwise vorticity shows the leading-edge and tip vortices) or the fin's surface pressure. *Spanwise (3D)* shows the loading along the span.
  - *Static Polar CSV* and *Active Motion CSV* save the numbers to `OpenRocket/FinLab/`.

To keep Arc-Sim from taking the whole CPU, click *CPU* in the bottom-left status bar and tick *Limit how much CPU Arc-Sim uses*. Pick how many cores; on a Mac you can also tick *Efficiency cores only*, which keeps runs off the performance cores. Untick it to give Arc-Sim the whole machine again.

Runs don't block each other. Click *Run* on another tab (or another CFD analysis) while one is going and it gets its own row at the bottom of the window with a progress bar, elapsed time, ETA and Cancel. *Run at once* (bottom left) sets how many go together; extra jobs wait as *Queued* and start when a slot frees up. Finished rows clear after a few seconds; a failed one stays until you click *Dismiss*. Heavy jobs already use several cores each, so two big runs at once each take roughly twice as long.

Every run writes its output into a clearly named subfolder/file (there's always a timestamp baked into the filename), so re-running never clobbers a previous result. Every field you fill in — rocket file paths, targets, output folders, etc. — is remembered per-tab between launches, so you're not re-browsing to the same files every session.

## 5. A typical first session

1. Open the *Full Factorial Sweep* tab.
2. Browse to your `.ork` rocket file.
3. Adjust any of the seven range rows (wind avg, wind std dev, turbulence, wind direction, temp, pressure, rod angle) if the defaults don't fit your case — each is *min* to *max* at *step count*. Wind std dev and wind direction default to a single value on purpose: the wind model ignores the first and the second changes apogee by under 0.05 m. Gust strength is set by turbulence.
4. Click *Preview combination count & time estimate* and read the printed estimate in the log.
5. If that estimate is longer than you want to wait, lower a step count or narrow a range, then preview again.
6. Click *Run Full Factorial Sweep*. Watch progress in the log and the live leaderboard of best-matching conditions found so far.
7. When it finishes, open the *Data Viewer* tab to browse the results — type in the filter box to search any column, sort by clicking a column header, rows meeting both your targets get highlighted automatically. Or open the output `.parquet`/`.csv` files directly in any Parquet-aware tool (pandas, DuckDB, etc.) or a text editor for the CSV summary. Or just click *Generate PDF Report* back on the Full Factorial Sweep tab for a one-page summary you can hand off as-is.

## 6. Browser mode

*File > Open Browser Mode* (or `java -jar ArcSim.jar --web`) opens the same app in your web browser at `http://127.0.0.1:8765`. It looks and works like the window: same menus, tabs, forms, Log and job list, including CFD and Fin Lab. On its own it only accepts connections from this computer. To let teammates in, use *File > Share Browser Mode on Network...* (or `java -jar ArcSim.jar web --share`) and send them one of the links it shows; each link carries an access key. On the same Wi-Fi that's all it takes; from anywhere with the same address every time, make a free ngrok account, run `brew install ngrok` and `ngrok config add-authtoken <token>` once, then use *File > Public Fixed Address...*; visitors sign in with a password you pick (Tailscale Funnel works the same way if you prefer it). For a one-off link, *File > Share Publicly with Cloudflare...* gives a temporary https address (README > Browser mode covers using your own domain and an email allow-list). Close the terminal or the desktop app to stop it.

To host the web version without thinking about it, use the *Hosting* tab in the app: *Start Hosting* runs the ngrok address from the app itself, and an Arc-Sim icon appears in the menu bar to stop it, change how many CPU cores visitors may use, and kick people. Closing the window keeps hosting from the menu bar; *Open Arc-Sim in the background at login* starts it with no window. Visitors pick a user ID when they sign in and each gets their own folder, rockets and jobs. Live Launch and the finite-volume CFD solvers aren't offered to visitors because they run for hours, and Full Factorial Sweep isn't on the website at all (it stays in the app). ngrok's free plan allows 1 GB of data a month; for no cap, pick *Through: Cloudflare* and press *Set Up Cloudflare...* (it needs a domain on Cloudflare, and a free one from domain.digitalplat.org works; README > Hosting from the app has the steps).

To host full time, leave the Mac at home plugged in with Arc-Sim in the menu bar: *Through: Both* keeps the arcsim.dpdns.org address and an ngrok one up together, and *File > Set Admin Password...* lets you manage hosting from any computer at `<address>/admin`.

## 7. At the field

Open the site on your phone: it shows *Launch Day*. Pick the rocket and motor, type its weighed mass, tap *Here (use GPS)* and *Pull weather here*, then *Check this flight*. It tells you how much ballast to add or take out for 800 ft, the ARC score to expect (+/-), where it will land, and a go / no-go list.

After a flight, open *Flight Logs*, pick the rocket, motor and weighed mass, that day's weather and your altimeter's CSV, and press *Fit Drag + Parachute*. Saving it calibrates the rocket for every engine and for Launch Day.

## 8. Settings

Want to add or change the weather API key later? Use *File > Preferences* at any time — no restart needed.

*Help > About Arc-Sim* shows the installed version. *Help > Open Quickstart Guide* reopens this document.

## 9. Troubleshooting

- *Launcher does nothing / "unidentified developer" warning (Mac)*: right-click `ArcSim.app` (or `ArcSim.command`) and choose *Open* once to approve it, per Section 2. Neither is code-signed.
- *"No Java runtime was found"*: install Java 17+ from [adoptium.net](https://adoptium.net).
- *A run refuses to start, citing a "safety cap"*: your grid config would produce more combinations than the configured safety limit. Either coarsen the grid (see Section 5, step 5), raise `maxCombosSafety` in the config file, or check *Force* in the Full Factorial Sweep tab if you're sure you want to go ahead anyway.
- *Weather features are greyed out or fail*: add a weather API key via *File > Preferences* (Section 3).
- *"Use Current Location" resolved to a city that's clearly not where you are*: this is expected if the on-device location tool isn't available (see the app's console/log output for exactly why — usually a missing `CoreLocationCLI` install on Mac) and it fell back to IP-based geolocation, which is only city/metro-level accurate at best, sometimes off by a hundred-plus kilometers depending on your ISP. Use Custom lat/lon instead if you need real precision, or confirm against a handheld GPS reading.
- *The Terminal window doesn't minimize itself on launch (Mac)*: `ArcSim.command` tries to minimize its own Terminal window automatically once it's confirmed Java is present. If macOS prompts for permission for Terminal to control Terminal, allow it (System Settings > Privacy & Security > Automation); otherwise it's harmless to ignore, and you can just minimize the window yourself — it doesn't affect the app.
- *Anything else*: the log panel at the bottom of the window is the first place to look. Errors should print there in plain language, not just a raw stack trace.
