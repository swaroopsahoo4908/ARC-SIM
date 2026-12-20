package com.arc.sim;

public class Main {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            printUsage();
            return;
        }
        String mode = args[0];
        String[] rest = java.util.Arrays.copyOfRange(args, 1, args.length);
        switch (mode) {
            case "fullsweep":
                FullFactorialSweep.main(rest);
                break;
            case "design":
                DesignSolver.main(rest);
                break;
            case "password": {
                // Sets the browser-mode access password without echoing it; blank clears it.
                java.io.Console con = System.console();
                String pw;
                if (con != null) {
                    char[] a1 = con.readPassword("New Arc-Sim password (blank to remove): ");
                    char[] a2 = a1.length == 0 ? a1 : con.readPassword("Again: ");
                    if (!java.util.Arrays.equals(a1, a2)) {
                        System.err.println("The two entries differ; nothing changed.");
                        System.exit(1);
                    }
                    pw = new String(a1);
                } else {
                    pw = new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).readLine();
                }
                com.arc.sim.web.WebServer.setPassword(pw);
                System.out.println(pw == null || pw.isBlank() ? "Password removed." : "Password set. Visitors on a shared or public link now sign in with it.");
                break;
            }
            case "web":
                com.arc.sim.web.WebServer.main(rest);
                break;
            case "server":
                com.arc.sim.web.WebServer.server(rest);
                break;
            case "admin-password": {
                // Server mode: the host's password for /admin. Read without echo; ARCSIM_ADMIN_PASSWORD for scripts.
                String pw = System.getenv("ARCSIM_ADMIN_PASSWORD");
                java.io.Console con = System.console();
                if (pw == null && con != null) {
                    char[] a1 = con.readPassword("Admin password (10+ characters, blank to remove): ");
                    char[] a2 = a1.length == 0 ? a1 : con.readPassword("Again: ");
                    if (!java.util.Arrays.equals(a1, a2)) {
                        System.err.println("The two entries differ; nothing changed.");
                        System.exit(1);
                    }
                    pw = new String(a1);
                } else if (pw == null) {
                    pw = new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).readLine();
                }
                com.arc.sim.web.WebServer.setAdminPassword(pw);
                System.out.println(pw == null || pw.isBlank() ? "Admin password removed." : "Admin password set. Sign in at <your address>/admin.");
                break;
            }
            case "worker-token": {
                // On the server: a new token for workers (the old one stops working). Shown once; only a hash is kept.
                String token = com.arc.sim.web.Workers.newToken();
                System.out.println("Worker token (shown once; running this again replaces it):");
                System.out.println("  " + token);
                System.out.println("On the Mac: Arc-Sim > Hosting > Help the server. Elsewhere: java -jar ArcSim.jar worker --server <address> --token-file <file>");
                break;
            }
            case "worker": {
                String server = null, token = System.getenv("ARCSIM_WORKER_TOKEN"), name = null, takes = "heavy";
                int slots = 1, cores = 0;
                boolean burst = false;
                for (int i = 0; i < rest.length; i++) {
                    switch (rest[i]) {
                        case "--server" -> server = rest[++i];
                        case "--token" -> token = rest[++i];
                        case "--token-file" -> token = java.nio.file.Files.readString(java.nio.file.Path.of(rest[++i])).trim();
                        case "--name" -> name = rest[++i];
                        case "--takes" -> takes = rest[++i];
                        case "--slots" -> slots = Integer.parseInt(rest[++i]);
                        case "--cores" -> cores = Integer.parseInt(rest[++i]);
                        case "--burst" -> {
                            burst = true;
                            takes = "all";
                        }
                        default -> {
                            System.err.println("Unknown option " + rest[i]);
                            printUsage();
                            System.exit(2);
                        }
                    }
                }
                if (server == null || token == null || token.isBlank()) {
                    System.err.println("worker needs --server <address> and --token <token> (or --token-file, or ARCSIM_WORKER_TOKEN).");
                    System.exit(2);
                }
                CpuLimit.setWebCores(cores > 0 ? Math.min(cores, CpuLimit.TOTAL) : CpuLimit.TOTAL);
                com.arc.sim.web.WorkerClient w = new com.arc.sim.web.WorkerClient(server, token, name, takes, burst, slots);
                Runtime.getRuntime().addShutdownHook(new Thread(w::stop));
                w.start();
                Thread.currentThread().join();
                break;
            }
            case "motors":
                com.arc.sim.lib.MotorLibrary.Query q = new com.arc.sim.lib.MotorLibrary.Query();
                q.text = rest.length > 0 ? String.join(" ", rest) : "";
                for (info.openrocket.core.motor.ThrustCurveMotor m : com.arc.sim.lib.MotorLibrary.search(q)) {
                    System.out.printf("%-12s %-18s %-4s %5.1f mm %8.2f Ns  delays %-14s %3d pts%s  %s%n", m.getManufacturer().getSimpleName(),
                            m.getDesignation(), com.arc.sim.lib.MotorLibrary.impulseClass(m.getTotalImpulseEstimate()),
                            m.getDiameter() * 1000, m.getTotalImpulseEstimate(), java.util.Arrays.toString(m.getStandardDelays()),
                            m.getSampleSize(), com.arc.sim.lib.MotorLibrary.isCertCurve(m) ? ", cert data" : "", com.arc.sim.lib.MotorLibrary.key(m));
                }
                System.out.println(com.arc.sim.lib.MotorLibrary.motorCount() + " motors in the library.");
                break;
            case "motorsync":
                com.arc.sim.lib.MotorLibrary.SyncResult r = com.arc.sim.lib.MotorLibrary.syncFromThrustCurve(
                        (msg, d, t) -> System.out.println(msg + " (" + d + "/" + t + ")"), java.util.Arrays.asList(rest).contains("--cert"));
                System.out.printf("Listed %d, already had %d, added %d, errors %d%n", r.listed, r.skippedKnown, r.added, r.errors.size());
                break;
            case "prepare":
                if (rest.length < 2) {
                    printUsage();
                    break;
                }
                com.arc.sim.lib.RocketOptions o = com.arc.sim.lib.RocketOptions.fromJson(
                        com.arc.sim.lib.Json.obj(com.arc.sim.lib.Json.parse(rest[1])));
                StringBuilder sb = new StringBuilder();
                java.io.File out = o.prepare(new java.io.File(rest[0]), rest.length > 2 ? new java.io.File(rest[2]) : null, sb);
                System.out.print(sb);
                System.out.println(out.getAbsolutePath());
                break;
            default:
                printUsage();
        }
    }

    private static void printUsage() {
        System.out.println("Usage:");
        System.out.println("  Engine 1 (TRUE full-factorial sweep, every combination, rocket held fixed):");
        System.out.println("    java -jar arc-sim.jar fullsweep <input.ork> <sweep_grid.properties> [outputDir] [--force] [--resume=N]");
        System.out.println();
        System.out.println("  Engine 2 (solve ballast mass, fin height and parachute spill-hole radius for one fixed atmosphere;");
        System.out.println("            fin sweep is held at its original value):");
        System.out.println("    java -jar arc-sim.jar design <input.ork> <targetApogeeM> <targetTimeMinS> <targetTimeMaxS> \\");
        System.out.println("        <site> <windAvgMs> <windStdDevMs> <turbulencePct> <windDirDeg> <tempC> <pressureMbar>");
        System.out.println();
        System.out.println("  Browser mode (every engine, the builder, library and data viewer in a web page on this computer):");
        System.out.println("    java -jar arc-sim.jar password                         set or remove the browser-mode access password");
        System.out.println("    java -jar arc-sim.jar web [port] [--no-browser] [--share | --keyed] [--new-key] [--ngrok | --funnel]");
        System.out.println("                                                           --ngrok / --funnel: fixed public https address (ngrok dev domain / Tailscale)");
        System.out.println("                                                           --share lets other computers in with a keyed link;\n"
                + "                                                           --keyed needs the key but stays on 127.0.0.1 (for your own tunnel)");
        System.out.println("           [--public [--allow EMAILS] [--tunnel NAME --hostname HOST]]  public https link via cloudflared");
        System.out.println();
        System.out.println("  Server (the web app on a machine of its own, behind a tunnel; no window, no trusted local browser):");
        System.out.println("    java -jar arc-sim.jar server [port] [--bind-all] [--address https://arcsim.example.org]");
        System.out.println("    java -jar arc-sim.jar admin-password                   the host's password for <address>/admin");
        System.out.println("    data folder: -Darcsim.home=/srv/arcsim or ARCSIM_HOME (default: next to the jar)");
        System.out.println("    java -jar arc-sim.jar worker-token                     make the token computers use to help this server");
        System.out.println();
        System.out.println("  Worker (lend this computer's cores to a server; connects out, no open port needed):");
        System.out.println("    java -jar arc-sim.jar worker --server https://arcsim.example.org --token-file token.txt");
        System.out.println("        [--name NAME] [--cores N] [--slots N] [--takes heavy|all] [--burst]");
        System.out.println("        heavy (default): Engine 2, Engine 3, CFD finite volume. --burst: takes anything (an extra");
        System.out.println("        machine the server starts when its queue backs up). Token also from ARCSIM_WORKER_TOKEN.");
        System.out.println();
        System.out.println("  Motor library:");
        System.out.println("    java -jar arc-sim.jar motors [search text]             list matching motors");
        System.out.println("    java -jar arc-sim.jar motorsync [--cert]               download missing ThrustCurve.org motors into motors/;");
        System.out.println("                                                           --cert also fetches certification curves for motors already present");
        System.out.println();
        System.out.println("  Rocket options (writes a modified copy, e.g. another motor or payload, for any engine):");
        System.out.println("    java -jar arc-sim.jar prepare <input.ork> '{\"motor\":\"F42T\",\"delayS\":4,\"payload\":\"arc2027-eggs-max\"}' [outDir]");
        System.out.println("    keys: motor, delayS, payload, parachute, cord, cordLengthM, ballastG, printProfile, printReplacesOverrides");
        System.out.println();
        System.out.println("  Engine 3 (weather-driven design) and the Geometry Exporter run in the desktop app or browser mode.");
        System.out.println();
        System.out.println("  site = MDRA_SOD_FARM | SPAAR_LANCASTER");
        System.out.println();
        System.out.println("  outputDir is optional -- defaults to the input .ork's own folder.");
        System.out.println("  All output filenames/foldernames are auto-generated as <orkName>_<simType>_<timestamp>");
        System.out.println("  so repeated runs never overwrite a previous result. Engine 1 writes .parquet (not");
        System.out.println("  .xlsx) plus a companion _summary.csv; both are readable in this toolkit's GUI");
        System.out.println("  \"Data Viewer\" tab (also opens plain .xlsx/.csv).");
    }
}

