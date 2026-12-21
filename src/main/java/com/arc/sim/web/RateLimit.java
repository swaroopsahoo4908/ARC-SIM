package com.arc.sim.web;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rate limits for the public link, per visitor address (the Mac's own browser is never limited):
 * <ul>
 * <li>Requests: a token bucket of 300 that refills at 5 a second for signed-in visitors (the page polls about once a
 * second, so a normal tab never feels it), and of 40 refilling at 1 a second before sign-in, so the link can't be
 * hammered.</li>
 * <li>Job starts: at most {@link #STARTS_PER_HOUR} an hour per user, on top of the 3 queued or running at once, and no
 * new remote job while {@link #QUEUE_CAP} are already waiting.</li>
 * </ul>
 * Wrong passwords are throttled separately (5 per address per 15 min, 25 from everyone; see {@link Access}).
 */
final class RateLimit {

    static final int STARTS_PER_HOUR = 30;
    static final int QUEUE_CAP = 24;

    private static final class Bucket {
        double tokens;
        long at;
    }

    private static final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private static final Map<String, Deque<Long>> starts = new ConcurrentHashMap<>();
    private static volatile long sweptAt;

    private RateLimit() {
    }

    /** Takes one request from this address's bucket; returns seconds to wait, or 0 to go ahead. */
    static double request(String address, boolean signedIn) {
        double cap = signedIn ? 300 : 40, rate = signedIn ? 5 : 1;
        long now = System.nanoTime();
        sweep(now);
        Bucket b = buckets.computeIfAbsent((signedIn ? "u:" : "a:") + address, k -> {
            Bucket x = new Bucket();
            x.tokens = cap;
            x.at = now;
            return x;
        });
        synchronized (b) {
            b.tokens = Math.min(cap, b.tokens + (now - b.at) / 1e9 * rate);
            b.at = now;
            if (b.tokens >= 1) {
                b.tokens -= 1;
                return 0;
            }
            return (1 - b.tokens) / rate;
        }
    }

    /** Checks and records a job start by a web user; throws with the reason if it's over the limit. */
    static void jobStart(String owner) {
        if (owner == null) return;
        if (Jobs.queued() >= QUEUE_CAP) {
            throw new IllegalStateException("The queue is full (" + QUEUE_CAP + " jobs waiting). Try again in a few minutes.");
        }
        Deque<Long> d = starts.computeIfAbsent(owner.toLowerCase(java.util.Locale.ROOT), k -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        synchronized (d) {
            while (!d.isEmpty() && now - d.peekFirst() > 3_600_000L) d.pollFirst();
            if (d.size() >= STARTS_PER_HOUR) {
                long wait = (d.peekFirst() + 3_600_000L - now) / 60_000 + 1;
                throw new IllegalStateException("That's " + STARTS_PER_HOUR + " runs in the last hour, the limit for the shared link. "
                        + "The next one frees up in about " + wait + " min.");
            }
            d.addLast(now);
        }
    }

    private static void sweep(long now) {
        if (now - sweptAt < 60_000_000_000L) return;
        sweptAt = now;
        buckets.entrySet().removeIf(e -> now - e.getValue().at > 600_000_000_000L);
    }

    static void reset() {
        buckets.clear();
        starts.clear();
    }
}
