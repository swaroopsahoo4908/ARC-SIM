package com.arc.sim.web;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Captures everything written to System.out and System.err (the engines report progress there) into a ring buffer the
 * browser polls by offset, while still passing it through to the original streams.
 */
public final class LogBuffer {

    private static final int CAPACITY = 2_000_000;
    private static final StringBuilder BUF = new StringBuilder();
    private static long dropped;
    private static boolean installed;

    private LogBuffer() {
    }

    public static synchronized void install() {
        if (installed) return;
        installed = true;
        System.setOut(tee(System.out));
        System.setErr(tee(System.err));
    }

    private static PrintStream tee(PrintStream original) {
        OutputStream os = new OutputStream() {
            private final java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream();

            @Override
            public synchronized void write(int b) {
                original.write(b);
                line.write(b);
                if (b == '\n') flushLine();
            }

            @Override
            public synchronized void write(byte[] b, int off, int len) {
                original.write(b, off, len);
                line.write(b, off, len);
                for (int i = off; i < off + len; i++) {
                    if (b[i] == '\n') {
                        flushLine();
                        break;
                    }
                }
            }

            @Override
            public synchronized void flush() {
                original.flush();
                flushLine();
            }

            private void flushLine() {
                if (line.size() == 0) return;
                append(line.toString(StandardCharsets.UTF_8));
                line.reset();
            }
        };
        return new PrintStream(os, true, StandardCharsets.UTF_8);
    }

    /** The web user whose work is printing on this thread (inherited by threads it starts); null for the host. */
    public static final InheritableThreadLocal<String> OWNER = new InheritableThreadLocal<>();

    /** Each web user's own log: only their jobs' and pages' output. */
    private static final java.util.Map<String, Own> OWN = new java.util.concurrent.ConcurrentHashMap<>();

    private static final class Own {
        final StringBuilder buf = new StringBuilder();
        long dropped;
    }

    /** Adds text to one user's log only (the host's log gets it through System.out). */
    public static void appendFor(String owner, String s) {
        if (owner == null || s == null || s.isEmpty()) return;
        Own o = OWN.computeIfAbsent(owner.toLowerCase(java.util.Locale.ROOT), k -> new Own());
        synchronized (o) {
            o.buf.append(s);
            if (o.buf.length() > 400_000) {
                int cut = o.buf.length() - 200_000;
                o.buf.delete(0, cut);
                o.dropped += cut;
            }
        }
    }

    public static long end(String owner) {
        Own o = OWN.get(owner.toLowerCase(java.util.Locale.ROOT));
        if (o == null) return 0;
        synchronized (o) {
            return o.dropped + o.buf.length();
        }
    }

    public static String since(String owner, long from) {
        Own o = OWN.get(owner.toLowerCase(java.util.Locale.ROOT));
        if (o == null) return "";
        synchronized (o) {
            long start = Math.max(from, o.dropped);
            int idx = (int) (start - o.dropped);
            return idx >= o.buf.length() ? "" : o.buf.substring(idx);
        }
    }

    public static synchronized void append(String s) {
        appendFor(OWNER.get(), s);
        BUF.append(s);
        if (BUF.length() > CAPACITY) {
            int cut = BUF.length() - CAPACITY / 2;
            BUF.delete(0, cut);
            dropped += cut;
        }
    }

    /** Total characters ever written. */
    public static synchronized long end() {
        return dropped + BUF.length();
    }

    /** Text written since absolute offset {@code from} (clamped to what is still buffered). */
    public static synchronized String since(long from) {
        long start = Math.max(from, dropped);
        int idx = (int) (start - dropped);
        if (idx >= BUF.length()) return "";
        return BUF.substring(idx);
    }
}
