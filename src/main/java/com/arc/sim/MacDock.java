package com.arc.sim;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;

import java.util.function.Consumer;

/**
 * Shows or hides Arc-Sim's Dock icon while it runs. Java has a switch for this ({@code apple.awt.UIElement}), but it
 * goes through a private Apple class that current systems no longer have; without it Java turns itself into an ordinary
 * app with a Dock icon, whatever the switch or the app bundle say (NSApplicationAWT.m, registerWithProcessManager). So
 * this asks macOS itself, once Java's windowing is up: {@code [NSApp setActivationPolicy:]}.
 */
final class MacDock {

    /** NSApplicationActivationPolicyRegular: Dock icon and menu bar. Accessory: neither, but windows still work. */
    private static final long REGULAR = 0, ACCESSORY = 1;

    private static volatile boolean hidden;

    private MacDock() {
    }

    /** Whether the Dock icon is hidden now. */
    static boolean hidden() {
        return hidden;
    }

    /**
     * Runs beside the caller, because it waits for the thread macOS draws on. Java makes itself an ordinary app at some
     * point while it starts, so this looks again for a few seconds and repeats itself if that came later.
     *
     * @param log  told what came of it
     * @param then run on the event thread once it is done; changing it sends the window to the back
     */
    static void show(boolean icon, Consumer<String> log, Runnable then) {
        if (CpuLimit.os() != CpuLimit.Os.MAC || java.awt.GraphicsEnvironment.isHeadless()) return;
        long want = icon ? REGULAR : ACCESSORY;
        Thread t = new Thread(() -> {
            try {
                boolean changed = false;
                for (int i = 0; i < 12; i++) {
                    if (policy() != want) {
                        set(want);
                        changed = true;
                    }
                    if (i == 0) {
                        hidden = policy() == ACCESSORY;
                        if (changed) javax.swing.SwingUtilities.invokeLater(then);
                    }
                    Thread.sleep(400);
                }
                hidden = policy() == ACCESSORY;
                if (hidden == icon) log.accept("macOS wouldn't " + (icon ? "show" : "hide") + " the Dock icon (policy " + policy() + ").\n");
                else if (changed) log.accept(icon ? "Dock icon shown.\n" : "Dock icon hidden; Arc-Sim is in the menu bar.\n");
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Exception | LinkageError e) {
                log.accept("Couldn't change the Dock icon: " + e + "\n");
            }
        }, "Dock icon");
        t.setDaemon(true);
        t.start();
    }

    // ---- Objective-C, by hand: every call is objc_msgSend(object, selector, arguments) ----

    private static Function c(String name) {
        return NativeLibrary.getInstance("/usr/lib/libobjc.A.dylib").getFunction(name);
    }

    private static Pointer type(String name) {
        return c("objc_getClass").invokePointer(new Object[]{name});
    }

    private static Pointer selector(String name) {
        return c("sel_registerName").invokePointer(new Object[]{name});
    }

    private static Pointer send(Pointer to, String selector, Object... more) {
        return c("objc_msgSend").invokePointer(arguments(to, selector, more));
    }

    private static Object[] arguments(Pointer to, String selector, Object... more) {
        Object[] a = new Object[more.length + 2];
        a[0] = to;
        a[1] = selector(selector);
        System.arraycopy(more, 0, a, 2, more.length);
        return a;
    }

    private static Pointer app() {
        return send(type("NSApplication"), "sharedApplication");
    }

    private static long policy() {
        return c("objc_msgSend").invokeLong(arguments(app(), "activationPolicy"));
    }

    /** AppKit wants this on its own main thread, so the call is packed into an NSInvocation and sent there. */
    private static void set(long policy) {
        Pointer pool = send(send(type("NSAutoreleasePool"), "alloc"), "init");
        try {
            Pointer app = app(), what = selector("setActivationPolicy:");
            Pointer call = send(type("NSInvocation"), "invocationWithMethodSignature:", send(app, "methodSignatureForSelector:", what));
            send(call, "setTarget:", app);
            send(call, "setSelector:", what);
            try (Memory value = new Memory(8)) {
                value.setLong(0, policy);
                send(call, "setArgument:atIndex:", value, 2L);
            }
            send(call, "performSelectorOnMainThread:withObject:waitUntilDone:", selector("invoke"), Pointer.NULL, 1);
        } finally {
            send(pool, "drain");
        }
    }
}
