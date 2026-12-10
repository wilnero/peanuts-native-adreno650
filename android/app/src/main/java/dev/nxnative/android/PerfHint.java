package dev.nxnative.android;
// PEANUTS: new file. A notice while the game runs when it stays below its frame rate for a while, with what is holding it back and, where the launcher can change it
// at once, a button that does: Console mode Handheld for a game the GPU holds back in Docked (ScreenMode, Native.graphicsModeSet, as the in-game panel's Console mode row).
// Measured on a Moto G100 (2026-12-09): Super Mario Odyssey docked 40 fps at GPU 17-18 ms, handheld 60 fps at 11.5 ms; Tears of the Kingdom docked 26 fps at 33 ms, handheld
// 30 at 24 ms. A game the CPU side holds back on a driver without placed maps (the readiness check's memory.placedUsable=0) gets a notice only: the driver applies at the next
// start (Breath of the Wild, TurnipZ 0.5.0: the replay +10 ms a frame, 24 fps against 30 on Turnip v32). GameActivity calls tick() from fpsTick while the game runs.

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.function.Supplier;

final class PerfHint {
    private static final long GRACE_MS = 45_000;   // loading, shader preparation and the menus right after the start are not judged
    private static final int NEED_S = 20;          // seconds below the rate, nearly in a row, before a notice
    private static final long SHOW_MS = 30_000;    // a notice goes away by itself
    private static final String OFF_GPU = "perf_hint_off_gpu", OFF_CPU = "perf_hint_off_cpu";   // Prefs.gameKey: "Don't ask again" for this game

    private final GameActivity a;
    private final FrameLayout root;
    private final String id;
    private final Supplier<String> facts;   // the readiness check's Vulkan facts (GameActivity.probeFacts), null when it did not run
    private final float[] r = new float[6];
    private long firstMs, lastEval;
    private int gpuS, cpuS;
    private boolean shownGpu, shownCpu;
    private View banner;

    PerfHint(GameActivity a, FrameLayout root, String id, Supplier<String> facts) { this.a = a; this.root = root; this.id = id; this.facts = facts; }

    /** Every fpsTick while the game runs (500 ms); judges once a second */
    void tick() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastEval < 1000) return;
        lastEval = now;
        if (!Native.fps(r) || r[0] < 5 || r[5] < 0) return;   // stale, a load, or no GPU timestamps
        if (firstMs == 0) firstMs = now;
        if (now - firstMs < GRACE_MS || banner != null) return;
        float fps = r[0], gpu = r[5];
        int cap = cap();
        float want = cap > 0 ? Math.min(cap, 60) : fps > 31 ? 60 : 30;   // the cap, else the step the game is nearest above: 60 or 30
        boolean slow = fps < 0.9f * want, gpuBound = gpu > 0.88f * 1000f / want;
        if (slow && gpuBound) { gpuS++; cpuS = Math.max(0, cpuS - 2); }
        else if (slow) { cpuS++; gpuS = Math.max(0, gpuS - 2); }
        else { gpuS = Math.max(0, gpuS - 2); cpuS = Math.max(0, cpuS - 2); }
        if (gpuS >= NEED_S && !shownGpu && handheldHelps()) { shownGpu = true; showGpu(fps, gpu, want); }
        else if (cpuS >= NEED_S && !shownCpu && slowDriver()) { shownCpu = true; showCpu(fps, want); }
    }

    private int cap() {
        try { String[] f = Native.fpsCapStatus().split(" "); return Integer.parseInt(f[0]); } catch (RuntimeException e) { return 0; }
    }

    private boolean handheldHelps() {
        return ScreenMode.fixed(id) == null && ScreenMode.mode(a, id) == 0 && !Prefs.of(a).getBoolean(Prefs.gameKey(OFF_GPU, id), false);
    }

    private boolean slowDriver() {
        String f = facts.get();
        return f != null && f.contains("memory.placedUsable=0") && !Prefs.of(a).getBoolean(Prefs.gameKey(OFF_CPU, id), false);
    }

    private void showGpu(float fps, float gpu, float want) {
        String msg = String.format(Locale.ROOT, "The GPU holds this game back: %.0f of %.0f fps, %.1f ms of GPU a frame (%.1f fit). "
                + "Handheld draws fewer pixels (Super Mario Odyssey on a Moto G100: 40 to 60 fps). It changes now and is kept for this game "
                + "(also in the in-game panel, Console mode).", fps, want, gpu, 1000f / want);
        Native.note(String.format(Locale.ROOT, "perf hint: GPU-bound in Docked, %.1f fps of %.0f, GPU %.1f ms a frame: Handheld offered", fps, want, gpu));
        show(msg, "Switch to Handheld", () -> {
            ScreenMode.set(a, id, 1);
            boolean live = Native.graphicsModeSet(-1, 0);
            Native.note("perf hint: Handheld chosen" + (live ? ", changed now" : ", from the next start"));
            Toast.makeText(a, live ? "Handheld: on now, kept for this game" : "Handheld: from the next start, kept for this game", Toast.LENGTH_LONG).show();
        }, OFF_GPU);
    }

    private void showCpu(float fps, float want) {
        String msg = String.format(Locale.ROOT, "The CPU side holds this game back (%.0f of %.0f fps), and this GPU driver has no placed memory maps, "
                + "which costs Peanuts CPU time on every frame (Breath of the Wild on a Moto G100: 24 fps with TurnipZ, 30 with Turnip v32). "
                + "Another driver may run it faster: Game settings, GPU driver (from the next start).", fps, want);
        Native.note(String.format(Locale.ROOT, "perf hint: CPU-bound at %.1f fps of %.0f on a driver without placed maps: another driver suggested", fps, want));
        show(msg, null, null, OFF_CPU);
    }

    private void show(String msg, String applyLabel, Runnable apply, String offKey) {
        float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Math.round(12 * dp);
        box.setPadding(p, p, p, Math.round(6 * dp));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE0202020); bg.setCornerRadius(10 * dp);
        box.setBackground(bg);
        TextView t = new TextView(a);
        t.setText(msg); t.setTextColor(Color.WHITE); t.setTextSize(13);
        box.addView(t);
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.END);
        if (apply != null) row.addView(button(applyLabel, () -> { hide(); apply.run(); }));
        row.addView(button(apply != null ? "Not now" : "OK", this::hide));
        row.addView(button("Don't ask again", () -> { Prefs.of(a).edit().putBoolean(Prefs.gameKey(offKey, id), true).apply(); hide(); }));
        box.addView(row);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.min(Math.round(520 * dp), root.getWidth() > 0 ? root.getWidth() * 9 / 10 : Math.round(520 * dp)),
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Math.round(12 * dp);
        banner = box;
        root.addView(box, lp);   // above the touch controls: its buttons take the touches on it, the game keeps the rest and every key
        root.postDelayed(() -> { if (banner == box) hide(); }, SHOW_MS);
    }

    private Button button(String label, Runnable run) {
        Button b = new Button(a, null, android.R.attr.borderlessButtonStyle);
        b.setText(label); b.setTextColor(0xFF8AB4F8); b.setAllCaps(false);
        b.setFocusable(false);   // a controller's keys stay with the game
        b.setOnClickListener(v -> run.run());
        return b;
    }

    private void hide() {
        if (banner != null) root.removeView(banner);
        banner = null;
        gpuS = cpuS = 0;
    }
}
