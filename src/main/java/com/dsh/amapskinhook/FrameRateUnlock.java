package com.dsh.amapskinhook;

import android.os.Handler;
import android.os.Looper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;

/**
 * A-stage navigation frame-rate unlock.
 *
 * Design constraints (project red lines):
 *  - Installed once, from LocalAssets.install(), with the host ClassLoader.
 *  - Every hook callback early-returns unless FrameRateUnlock is enabled AND
 *    EntryCleaner.isNavigatingFast() is true. Non-navigation pages are never
 *    touched, so the NAV_OPT pacing guard is not counteracted.
 *  - Parameter rewriting only: no setResult(), no response-body rewrite, no
 *    original-chain helper patch. Hooks are installed once and never unhooked.
 *  - No anonymous classes. Two named nested classes (FpsHook, FpsTick) keep
 *    the classes2.dex whitelist deterministic.
 *  - Config comes from local_assets.json (frame_rate section) plus one UI
 *    switch mirrored into entry_switches.json by LuluUi.save().
 */
public final class FrameRateUnlock {

    private static final String TAG = "[AmapSkinLab] FRAME_RATE ";
    private static final String CTRL_CLASS = "com.autonavi.ae.gmap.AMapController";
    private static final String ENGINE_CLASS = "com.autonavi.jni.ae.gmap.GLMapEngine";

    private static final String[] SWITCH_PATHS = {
        "/sdcard/Android/data/com.autonavi.minimap/files/entry_switches.json",
        "/sdcard/Download/.amap_skin_entry_switches.json",
        "/sdcard/.amap_skin_entry_switches.json"
    };

    /**
     * class, method, fpsArgIndex (-1 = none), floorTag, boolArgIndex (-1 = none),
     * boolMode (1 force false, 2 force true).
     */
    private static final String[][] HOOKS = {
        {ENGINE_CLASS, "setRenderFps", "1", "60", "-1", "0"},
        {ENGINE_CLASS, "setViewRenderFps", "1", "60", "-1", "0"},
        {ENGINE_CLASS, "setMaxFps", "1", "60", "-1", "0"},
        {ENGINE_CLASS, "setMinFps", "1", "30", "-1", "0"},
        {ENGINE_CLASS, "setRenderFpsWithTimer", "1", "60", "2", "1"},
        {ENGINE_CLASS, "setFpsControllerEnable", "-1", "0", "1", "1"},
        {ENGINE_CLASS, "setInUserAction", "-1", "0", "0", "2"},
        {CTRL_CLASS, "setRenderFps", "1", "60", "-1", "0"},
        {CTRL_CLASS, "setRenderFpsOfDropFrame", "1", "60", "-1", "0"},
        {CTRL_CLASS, "setViewRenderFps", "1", "60", "-1", "0"},
        {CTRL_CLASS, "setRenderFpsWithTimer", "1", "60", "2", "1"},
        {CTRL_CLASS, "setFpsControllerEnable", "-1", "0", "1", "1"},
        {"com.autonavi.minimap.ajx3.modules.ModuleMap", "setRenderFps", "0", "60", "-1", "0"},
        {"com.autonavi.minimap.ajx3.modules.falcon.natives.AbstractModuleMap", "setRenderFps", "0", "60", "-1", "0"},
        {"com.autonavi.minimap.ajx3.modules.ModuleAmapCanvas", "setMapFps", "0", "60", "-1", "0"}
    };

    private static boolean sEnabled;
    private static boolean sUiEnabled = true;
    private static boolean sInstalled;
    private static int sTargetFps = 60;
    private static int sMinFps = 30;
    private static ClassLoader sHost;
    private static Handler sHandler;
    private static long sLastSwitchCheck;
    private static long sLastApplyLog;
    private static int sLogBudget;

    private FrameRateUnlock() {}

    /** Called from LocalAssets.install() right after EntryCleaner.install(host). */
    public static void install(ClassLoader host, String manifestText) {
        if (sInstalled) return;
        try {
            JSONObject fr = new JSONObject(manifestText).optJSONObject("frame_rate");
            if (fr == null || !fr.optBoolean("enabled", false)) {
                // Official builds omit the frame_rate section on purpose; only
                // a manifest carrying enabled=true turns this trial layer on.
                log(fr == null ? "disabled (no frame_rate section)"
                        : "disabled by manifest");
                return;
            }
            sTargetFps = clamp(fr.optInt("target_fps", 60), 30, 120);
            sMinFps = clamp(fr.optInt("min_fps", 30), 1, sTargetFps);
            if (!fr.optBoolean("nav_only", true)) {
                // A-stage is navigation-only by design; ignore the flag on
                // purpose so a mistyped manifest cannot unlock globally.
                log("nav_only forced true (A-stage)");
            }
            sHost = host;
            sEnabled = true;
            sInstalled = true;
            refreshUiSwitch();
            int ok = 0;
            for (int i = 0; i < HOOKS.length; i++) {
                String[] h = HOOKS[i];
                int floor = Integer.parseInt(h[3]);
                if (floor == 60) floor = sTargetFps;
                if (floor == 30) floor = sMinFps;
                FpsHook cb = new FpsHook(Integer.parseInt(h[2]), floor,
                        Integer.parseInt(h[4]), Integer.parseInt(h[5]));
                if (hookOne(host, h[0], h[1], cb)) ok++;
            }
            startTick();
            log("installed hooks=" + ok + "/" + HOOKS.length + " target=" + sTargetFps
                    + " min=" + sMinFps + " ui=" + sUiEnabled);
        } catch (Throwable t) {
            log("install failed " + t);
        }
    }

    /** Called from EntryCleaner.noteNaviRequest() so the lift is immediate. */
    public static void onNaviChanged() {
        if (!sEnabled || !sUiEnabled) return;
        try {
            applyNow();
        } catch (Throwable t) {
            log("onNaviChanged failed " + t);
        }
    }

    private static boolean hookOne(ClassLoader cl, String cls, String method, FpsHook cb) {
        try {
            Class<?> c = Class.forName(cls, false, cl);
            XposedBridge.hookAllMethods(c, method, cb);
            log("hook OK " + cls + "#" + method);
            return true;
        } catch (Throwable t) {
            if (sLogBudget < 20) {
                sLogBudget++;
                log("hook MISS " + cls + "#" + method + " " + t);
            }
            return false;
        }
    }

    private static void startTick() {
        try {
            sHandler = new Handler(Looper.getMainLooper());
            sHandler.postDelayed(new FpsTick(), 2000L);
        } catch (Throwable t) {
            log("tick start failed " + t);
        }
    }

    /** One-shot UI switch read, throttled to 1 s, host-readable path only. */
    private static void refreshUiSwitch() {
        long now = System.currentTimeMillis();
        if (now - sLastSwitchCheck < 1000L) return;
        sLastSwitchCheck = now;
        for (int i = 0; i < SWITCH_PATHS.length; i++) {
            try {
                File f = new File(SWITCH_PATHS[i]);
                if (!f.exists()) continue;
                String text = readAll(f);
                if (text == null) continue;
                sUiEnabled = new JSONObject(text).optBoolean("frame_rate_unlock", true);
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Reflectively push the fps floor onto the live GLMapEngine.
     * 17.06: AMapController.getInstance().getGLMapEngine().getEngineIDs(i)
     * @return number of engine ids updated, or -1 when the engine is not ready.
     */
    private static int applyNow() {
        ClassLoader cl = sHost;
        if (cl == null || !EntryCleaner.isNavigatingFast()) return -1;
        Class<?> ctrl;
        try {
            ctrl = Class.forName(CTRL_CLASS, false, cl);
        } catch (Throwable t) {
            return -1;
        }
        Object c = call(null, ctrl, "getInstance");
        if (c == null) return -1;
        Object eng = call(c, c.getClass(), "getGLMapEngine");
        if (eng == null) return -1;
        Class<?> ec = eng.getClass();
        int[] ids = null;
        for (int i = 0; i < 4 && ids == null; i++) {
            Object o = call(eng, ec, "getEngineIDs", Integer.valueOf(i));
            if (o instanceof int[] && ((int[]) o).length > 0) ids = (int[]) o;
        }
        if (ids == null) return -1;
        for (int i = 0; i < ids.length; i++) {
            Integer id = Integer.valueOf(ids[i]);
            call(eng, ec, "setFpsControllerEnable", id, Boolean.FALSE);
            call(eng, ec, "setMaxFps", id, Integer.valueOf(sTargetFps));
            call(eng, ec, "setMinFps", id, Integer.valueOf(sMinFps));
            call(eng, ec, "setRenderFps", id, Integer.valueOf(sTargetFps));
            call(eng, ec, "setViewRenderFps", id, Integer.valueOf(sTargetFps));
            call(eng, ec, "setRenderFpsWithTimer", id, Integer.valueOf(sTargetFps),
                    Boolean.FALSE);
            call(eng, ec, "setInUserAction", Boolean.TRUE);
        }
        long now = System.currentTimeMillis();
        if (now - sLastApplyLog > 10000L) {
            sLastApplyLog = now;
            int e0 = ids[0];
            log("applied engines=" + ids.length + " id0=" + e0
                    + " max=" + call(eng, ec, "getMaxFps", Integer.valueOf(e0))
                    + " render=" + call(eng, ec, "getRenderFps", Integer.valueOf(e0))
                    + " advise=" + call(eng, ec, "getAdviseFPS", Integer.valueOf(e0))
                    + " target=" + sTargetFps);
        }
        return ids.length;
    }

    /** Minimal reflective invoker; keeps this class free of XposedHelpers calls. */
    private static Object call(Object target, Class<?> type, String name, Object... args) {
        Object[] out = new Object[1];
        if (invokeMatching(target, type.getMethods(), name, args, out)) return out[0];
        if (invokeMatching(target, type.getDeclaredMethods(), name, args, out)) return out[0];
        return null;
    }

    private static boolean invokeMatching(Object target, Method[] ms, String name,
                                          Object[] args, Object[] out) {
        for (int i = 0; i < ms.length; i++) {
            Method m = ms[i];
            if (!m.getName().equals(name) || m.getParameterTypes().length != args.length) {
                continue;
            }
            try {
                m.setAccessible(true);
                out[0] = m.invoke(target, args);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static String readAll(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), "UTF-8");
            } finally {
                in.close();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** All logging is best-effort: android.jar stubs throw RuntimeException("Stub!"). */
    private static void log(String s) {
        try {
            XposedBridge.log(TAG + s);
        } catch (Throwable ignored) {
        }
    }

    /** Named (non-anonymous) XC_MethodHook: targeted int clamp and/or boolean force. */
    static final class FpsHook extends XC_MethodHook {
        private final int intIdx;
        private final int floor;
        private final int boolIdx;
        private final int boolMode;

        FpsHook(int intIdx, int floor, int boolIdx, int boolMode) {
            this.intIdx = intIdx;
            this.floor = floor;
            this.boolIdx = boolIdx;
            this.boolMode = boolMode;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
            if (!sEnabled || !sUiEnabled || !EntryCleaner.isNavigatingFast()) return;
            try {
                Object[] a = p.args;
                if (a == null) return;
                if (intIdx >= 0 && floor > 0 && intIdx < a.length
                        && a[intIdx] instanceof Integer) {
                    int v = ((Integer) a[intIdx]).intValue();
                    if (v > 0 && v < floor) {
                        a[intIdx] = Integer.valueOf(floor);
                        if (sLogBudget < 24) {
                            sLogBudget++;
                            log("clamp " + (p.method == null ? "?"
                                    : p.method.getName()) + "[" + intIdx + "] "
                                    + v + "->" + floor);
                        }
                    }
                }
                if (boolIdx >= 0 && boolIdx < a.length && a[boolIdx] instanceof Boolean) {
                    boolean b = ((Boolean) a[boolIdx]).booleanValue();
                    if (boolMode == 1 && b) a[boolIdx] = Boolean.FALSE;
                    if (boolMode == 2 && !b) a[boolIdx] = Boolean.TRUE;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** Named (non-anonymous) 2 s tick; early-returns outside navigation. */
    static final class FpsTick implements Runnable {
        @Override
        public void run() {
            try {
                if (sHandler != null) sHandler.postDelayed(this, 2000L);
                if (!sEnabled) return;
                refreshUiSwitch();
                if (!sUiEnabled || !EntryCleaner.isNavigatingFast()) return;
                applyNow();
            } catch (Throwable ignored) {
            }
        }
    }
}
