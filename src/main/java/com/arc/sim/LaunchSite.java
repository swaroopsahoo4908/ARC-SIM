package com.arc.sim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Where a rocket flies from. {@link #all} lists SPAAR (the default), MDRA's two fields, then every club on NAR's club finder by
 * state. A NAR club's position is the one the club lists, to about 1 km, which is usually not its launch field; its
 * height is the ground there.
 */
public class LaunchSite {

    /** What {@link #parse} reads: SPAAR_LANCASTER, MDRA_SOD_FARM, MDRA_HIGGS_FARM, NAR_464 or CUSTOM. */
    public final String id;
    public final String label;
    public final double latitudeDeg;
    public final double longitudeDeg;
    public final double altitudeM;

    private LaunchSite(String id, String label, double latitudeDeg, double longitudeDeg, double altitudeM) {
        this.id = id;
        this.label = label;
        this.latitudeDeg = latitudeDeg;
        this.longitudeDeg = longitudeDeg;
        this.altitudeM = altitudeM;
    }

    public static final LaunchSite SPAAR_LANCASTER = new LaunchSite("SPAAR_LANCASTER",
            "SPAAR Hambright Elementary / Lancaster, PA", 40.018500, -76.391953, 118.0
    );

    public static final LaunchSite MDRA_SOD_FARM = new LaunchSite("MDRA_SOD_FARM",
            "MDRA Central Sod Farm", 39.000443, -76.105813, 9.0
    );

    /** MDRA's winter field, at the position on mdrocketry.org. */
    public static final LaunchSite MDRA_HIGGS_FARM = new LaunchSite("MDRA_HIGGS_FARM",
            "MDRA Higgs Farm (winter field)", 39.078542, -75.876346, 18.0
    );

    public static final LaunchSite DEFAULT = SPAAR_LANCASTER;

    /** For tooltips next to a list of sites. */
    public static final String NAR_NOTE = "NAR clubs are placed at the position they list with NAR (to about 1 km), usually not "
            + "their launch field. For a particular field, pick Custom and enter its position and height.";

    private static final class Nar {
        static final Map<String, LaunchSite> BY_ID = read();

        private static Map<String, LaunchSite> read() {
            Map<String, LaunchSite> out = new LinkedHashMap<>();
            try (InputStream in = LaunchSite.class.getResourceAsStream("/sites/nar_clubs.csv")) {
                if (in == null) throw new IOException("not in the jar");
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String line; (line = r.readLine()) != null; ) {
                    if (line.startsWith("#") || line.startsWith("state|") || line.isBlank()) continue;
                    String[] f = line.split("\\|");
                    String id = "NAR_" + f[2];
                    out.put(id, new LaunchSite(id, f[0] + " - " + f[1] + ", " + f[3] + " (NAR " + f[2] + ")",
                            Double.parseDouble(f[4]), Double.parseDouble(f[5]), Double.parseDouble(f[6])));
                }
            } catch (IOException | RuntimeException e) {
                System.err.println("Could not read the NAR club list: " + e.getMessage());
            }
            return out;
        }
    }

    /** Every club on NAR's club finder but SPAAR (503), which is {@link #SPAAR_LANCASTER}: by state, then name. */
    public static List<LaunchSite> narClubs() {
        return new ArrayList<>(Nar.BY_ID.values());
    }

    /** SPAAR, MDRA's two fields, then the NAR clubs. */
    public static List<LaunchSite> all() {
        List<LaunchSite> l = new ArrayList<>();
        l.add(SPAAR_LANCASTER);
        l.add(MDRA_SOD_FARM);
        l.add(MDRA_HIGGS_FARM);
        l.addAll(Nar.BY_ID.values());
        return Collections.unmodifiableList(l);
    }

    public static LaunchSite custom(double latitudeDeg, double longitudeDeg, double altitudeM) {
        return custom("Custom site", latitudeDeg, longitudeDeg, altitudeM);
    }

    public static LaunchSite custom(String label, double latitudeDeg, double longitudeDeg, double altitudeM) {
        return new LaunchSite("CUSTOM", label, latitudeDeg, longitudeDeg, altitudeM);
    }

    public static LaunchSite parse(String spec) {
        String s = spec.trim();
        if (s.equalsIgnoreCase(MDRA_SOD_FARM.id)) return MDRA_SOD_FARM;
        if (s.equalsIgnoreCase(MDRA_HIGGS_FARM.id)) return MDRA_HIGGS_FARM;
        if (s.equalsIgnoreCase(SPAAR_LANCASTER.id) || s.equalsIgnoreCase("NAR_503")) return SPAAR_LANCASTER;
        LaunchSite nar = Nar.BY_ID.get(s.toUpperCase(java.util.Locale.ROOT));
        if (nar != null) return nar;
        if (s.toUpperCase(java.util.Locale.ROOT).startsWith("CUSTOM:")) {
            String[] parts = s.substring("CUSTOM:".length()).split("\\|");
            if (parts.length != 3) {
                throw new IllegalArgumentException("Custom site spec must be CUSTOM:lat|lon|altM, got: " + spec);
            }
            return custom(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2]));
        }
        throw new IllegalArgumentException("Unknown site: " + spec +
                " (expected SPAAR_LANCASTER, MDRA_SOD_FARM, MDRA_HIGGS_FARM, NAR_<section number>, or CUSTOM:lat|lon|altM)");
    }

    /** {@link #parse}, or the default for a saved site that is no longer known. */
    public static LaunchSite parseOrDefault(String spec) {
        try {
            return spec == null || spec.isBlank() ? DEFAULT : parse(spec);
        } catch (IllegalArgumentException e) {
            return DEFAULT;
        }
    }

    @Override
    public String toString() {
        return label;
    }
}
