package dev.peanuts.perf;

import android.content.Context;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * CPU boost through Qualcomm's perf HAL (android.util.BoostFramework, in QPerformance.jar on the boot class path of Qualcomm phones), for phones without ADPF hint
 * sessions. On the Moto G100 (Android 12, Snapdragon 870) `dumpsys performance_hint` says "HAL Support: false", so dm/gfx/vk_android/vka_perf.c has no session and the
 * replay thread, pinned alone on the prime core by Use fast cores, ran it at 844-1632 MHz of 3187 (Breath of the Wild, 2026-12-08: 31-33 ms of replay CPU a frame).
 *
 * <p>A timed perf lock asks for the prime cluster's minimum clock at its top (0xFFF: the HAL takes the highest step; the thermal caps still win). Each {@link #renew}
 * takes a new lock of {@link #LOCK_MS} and lets the previous one go, so a crash or a kill leaves nothing behind once the last lock runs out.
 *
 * <p>Found by reflection, as the class is not in the SDK: on a phone without it, or one whose hidden-API policy refuses it, {@link #renew} says why once and does
 * nothing after. Not thread-safe: the game screen's UI thread only.
 */
public final class CpuBoost {
    /** How long one lock holds: renewed every {@link #RENEW_MS}, so it overlaps the next one */
    public static final int LOCK_MS = 3000;
    public static final long RENEW_MS = 2000;
    // mp-ctl v3 opcodes: 0x4080 minimum frequency, logical cluster in bits 8-11 (0 big / gold, 1 little / silver, 2 prime / gold+), core 0; the value is in MHz
    private static final int MIN_FREQ_PRIME = 0x40800200;
    private static final int FREQ_TOP = 0xFFF;

    private Object boost;
    private Method acquire, releaseHandle;
    private boolean failed;
    private int handle = -1;
    private int renewals;

    /** The reason the boost is unavailable, or null when it works (or has not been tried yet) */
    private String why;

    /**
     * Takes a new lock and lets the previous one go. Returns a line for the log when something is worth saying (the first lock, a failure), else null
     */
    public String renew(Context c, java.util.function.UnaryOperator<String> exempt) {
        if (failed) return null;
        if (boost == null && !find(c, exempt)) { failed = true; return "[RED] CPU boost: unavailable (" + why + ")"; }
        int h;
        try {
            h = (Integer) acquire.invoke(boost, LOCK_MS, new int[] {MIN_FREQ_PRIME, FREQ_TOP});
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException e) {
            failed = true;
            return "[RED] CPU boost: perfLockAcquire failed (" + cause(e) + ")";
        }
        int old = handle;
        handle = h;
        if (old > 0 && old != h) release(old);
        if (h <= 0) { failed = true; handle = -1; return "[RED] CPU boost: the perf HAL refused the lock (handle " + h + ")"; }
        return renewals++ == 0 ? "CPU boost: prime cluster's minimum clock at its top (perf lock " + h + ", " + LOCK_MS + " ms, renewed every " + RENEW_MS
                + " ms); prime clock now " + clocks() : null;
    }

    /** Lets the current lock go (the game stopped, or the setting is off) */
    public void stop() {
        if (handle > 0) release(handle);
        handle = -1;
        renewals = 0;
    }

    /** Whether a lock is held now */
    public boolean held() { return handle > 0; }

    /** The prime cluster's minimum / current / top clock in MHz, read from cpufreq (the last policy: the one with the highest top clock on a Snapdragon 8xx) */
    public static String clocks() {
        File[] ps = new File("/sys/devices/system/cpu/cpufreq").listFiles((d, n) -> n.startsWith("policy"));
        if (ps == null || ps.length == 0) return "unknown";
        File top = null; long topKHz = -1;
        for (File p : ps) { long k = readLong(new File(p, "cpuinfo_max_freq")); if (k > topKHz) { topKHz = k; top = p; } }
        if (top == null) return "unknown";
        return top.getName() + " min " + mhz(readLong(new File(top, "scaling_min_freq"))) + " / now " + mhz(readLong(new File(top, "scaling_cur_freq")))
                + " / cap " + mhz(readLong(new File(top, "scaling_max_freq"))) + " of " + mhz(topKHz) + " MHz";
    }

    // The hidden-API exemption the class needs (its constructors are hidden from apps on Android 12): taken once, before the reflection; its failure is only noted, as a
    // phone whose policy lets the class through needs none
    private String exemptWhy;
    private boolean find(Context c, java.util.function.UnaryOperator<String> exempt) {
        if (exempt != null && exemptWhy == null) { String w = exempt.apply("Landroid/util/BoostFramework;"); exemptWhy = w == null ? "" : w; }
        try {
            Class<?> k = Class.forName("android.util.BoostFramework");
            Object b = null;
            try { Constructor<?> ctx = k.getConstructor(Context.class); b = ctx.newInstance(c.getApplicationContext()); }
            catch (NoSuchMethodException e) { b = k.getConstructor().newInstance(); }
            acquire = k.getMethod("perfLockAcquire", int.class, int[].class);
            releaseHandle = k.getMethod("perfLockReleaseHandler", int.class);
            boost = b;
            return true;
        } catch (ClassNotFoundException e) {
            why = "no android.util.BoostFramework: not a Qualcomm framework";
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            why = cause(e) + (exemptWhy != null && !exemptWhy.isEmpty() ? "; hidden-API exemption: " + exemptWhy : "");
        }
        return false;
    }

    private void release(int h) {
        try { releaseHandle.invoke(boost, h); } catch (IllegalAccessException | InvocationTargetException | RuntimeException ignored) {}
    }

    private static String cause(Throwable e) {
        Throwable t = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
        return t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
    }

    private static long readLong(File f) {
        try { return Long.parseLong(new String(Files.readAllBytes(f.toPath()), StandardCharsets.US_ASCII).trim()); }
        catch (Exception e) { return -1; }
    }

    private static String mhz(long kHz) { return kHz > 0 ? String.valueOf(kHz / 1000) : "?"; }
}
