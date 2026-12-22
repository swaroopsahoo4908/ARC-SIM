# OpenRocket Design Files — CSWARCMOD Series

*`.ork` design iterations for the CSWARC'27 (2026-27 ARC) competition entry, plus this folder's
`arc-sim` output subfolders.*

---

## Active files (this folder)

| File | Notes |
|---|---|
| `CSWARCMOD1A.ork` | Initial 2026-27 design baseline |
| `CSWARCMOD1B.ork` | Iteration 1B |
| `CSWARCMOD1C.ork` | Iteration 1C |
| `CSWARCMOD1D.ork` | Iteration 1D |
| `CSWARCMOD1E.ork` | *Current canonical design* — target apogee ≈ 243.84 m |

## arc-sim output subfolders

Each of `arc-sim`'s engines and tools writes into its own subfolder here, right next to the `.ork`
inputs, using `AppConfig`'s working-folder default. Every run gets a timestamp baked into its name,
so nothing here ever gets clobbered by a later run.

| Subfolder | Written by | Contents |
|---|---|---|
| `Full Factorial/` | Full Factorial Sweep | `<rocket>_fullfactorial_<timestamp>.parquet` + companion `_summary.csv` |
| `OpenRocket Solves/` | Design Solver, run standalone | `<rocket>_solved_<timestamp>.ork` |
| `CAD Files/` | Geometry Exporter | One `<rocket>_geometry_<timestamp>/` folder per run, each with `.stl` + `.obj` |
| `Weather-Driven Design/` | Weather-Driven Design | One `<rocket>_weatherdesign_<timestamp>/` folder per run, each with its own solved `.ork`, main CAD `.stl`/`.obj`, a local-conditions `.xlsx`, and 4 margin fin-set `.stl`/`.obj` pairs |
| `Rocket Builder/` | Rocket Builder | New from-scratch `.ork` designs, saved wherever/whenever you choose to "Save As" -- filenames aren't auto-timestamped since it's an editor, not a batch tool, so name them yourself (this folder is just the default starting point the first time you save a never-before-saved rocket in a session). |

Note: a Design Solver run launched directly from the Design Solver tab lands in `OpenRocket Solves/`; a
solve run as *step 1* of a Weather-Driven Design pipeline instead lands inside that run's own
`Weather-Driven Design/<rocket>_weatherdesign_<timestamp>/` folder alongside the rest of that pipeline's output
— check both if you're hunting for a particular solved design.

### Latest standalone solve (`OpenRocket Solves/`)

`CSWARCMOD1E_solved_20260720_220917.ork` is the most recent standalone Design Solver run. Files with the
`_solved_YYYYMMDD_HHMMSS` suffix are timestamped solver outputs; sort by timestamp for the current
best.

### Latest Weather-Driven Design pipeline run

`Weather-Driven Design/CSWARCMOD1E_weatherdesign_20260727_131209/` is the most recent end-to-end weather-driven
run, with its own solved `.ork`, CAD, local-conditions sweep, and margin fin sets.

> Always open the latest solved `.ork` in OpenRocket 23.09+ to verify the stability margin
> (calibers) is still in a safe range (1-2 cal) after any solver run. The solver trims fin sweep
> as a last-resort lever, which can move CP.

---

*See `../README.md` and `../QUICKSTART.md` for how to run each engine.*
