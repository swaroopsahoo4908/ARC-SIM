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

    public static synchronized void append(String s) {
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
