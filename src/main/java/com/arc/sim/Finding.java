package com.arc.sim;

import com.arc.sim.lib.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What one simulation result means, in words: the verdict, the reasons, what to do about it and how far to trust it.
 * {@link Interpret} writes these as the runs finish, and Skye reads them out ("what does the CFD run tell us").
 */
public final class Finding {

    /** What made it: setup, hours, sweep, solver, weather, cfd, finsweep, launch, finlab, tunnel, loads, stability, atmosphere, log. */
    public final String kind;
    /** "Setup Finder, CSWARCMOD3C_CAD". */
    public final String what;
    public String verdict = "", next = "", doubt = "";
    /** Most telling first. */
    public final List<String> points = new ArrayList<>();
    /** good, okay or bad; for how she takes it. */
    public String mood = "okay";
    public long at = System.currentTimeMillis();

    public Finding(String kind, String what) {
        this.kind = kind;
        this.what = what.replaceFirst("(?i)\\.ork\\b", "").replaceAll("__.*$", "");
    }

    Finding say(String mood, String verdict) {
        this.mood = mood;
        this.verdict = verdict;
        return this;
    }

    Finding point(String text) {
        if (text != null && !text.isEmpty()) points.add(text);
        return this;
    }

    /** Everything, to read. */
    String text() {
        StringBuilder b = new StringBuilder(what).append(" (").append(age()).append(")\n").append(verdict);
        for (String p : points) b.append("\n- ").append(p);
        if (!next.isEmpty()) b.append("\nNext: ").append(next);
        if (!doubt.isEmpty()) b.append("\nHow far to trust it: ").append(doubt);
        return b.toString();
    }

    /** The short version, to hear. */
    String spoken() {
        return verdict + (points.isEmpty() ? "" : " " + points.get(0)) + (next.isEmpty() ? "" : " " + next);
    }

    private String age() {
        long min = Math.max(0, (System.currentTimeMillis() - at) / 60_000);
        return min < 2 ? "just now" : min < 60 ? min + " minutes ago" : min < 48 * 60 ? (min < 120 ? "an hour ago" : min / 60 + " hours ago") : min / 1440 + " days ago";
    }

    Map<String, Object> toJson() {
        return Json.map("kind", kind, "what", what, "verdict", verdict, "next", next, "doubt", doubt, "points", new ArrayList<Object>(points), "mood", mood, "at", (double) at);
    }

    static Finding fromJson(Map<String, Object> m) {
        Finding f = new Finding(Json.str(m, "kind", ""), Json.str(m, "what", ""));
        f.verdict = Json.str(m, "verdict", "");
        f.next = Json.str(m, "next", "");
        f.doubt = Json.str(m, "doubt", "");
        f.mood = Json.str(m, "mood", "okay");
        f.at = (long) Json.num(m, "at", 0);
        for (Object p : Json.arr(m.get("points"))) f.points.add(String.valueOf(p));
        return f;
    }
}
