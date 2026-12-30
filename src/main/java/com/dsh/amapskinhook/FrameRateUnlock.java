package com.dsh.amapskinhook;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;

/**
 * Navigation frame-rate unlock (A-stage setters + B-stage pacing driver).
 *
 * Design constraints (project red lines):
 *  - Installed once, from LocalAssets.install(), with the host ClassLoader.
 *  - Every hook callback early-returns unless FrameRateUnlock is enabled AND
 *    EntryCleaner.isNavigatingFast() is true. Non-navigation pages are never
 *    touched, so the NAV_OPT pacing guard is not counteracted.
 *  - Parameter rewriting / pacing calls only: no setResult(), no response-body
 *    rewrite, no original-chain helper patch. Hooks are installed once and
 *    never unhooked.
 *  - No anonymous classes. Named nested classes (FpsHook, FpsTick,
 *    SurfaceFpsHook, FpsPulse, FpsForce) keep classes2.dex deterministic.
 *  - Config comes from local_assets.json (frame_rate section) plus one UI
 *    switch mirrored into entry_switches.json by LuluUi.save().
 *
 * Why B-stage: raising only the Java FPS setters leaves the GL engine free to
 * fall back to 30 fps (min-fps floor, idle/touch timeout, Surface frame-rate
 * hints). During navigation the module now also mirrors the user's touch state
 * every 300 ms (resetRenderTimeInTouch) and requests one map frame every 16 ms
 * (requestMapRender/requestRender) on a dedicated background thread, matching
 * the behaviour of the reference frame-rate module while remaining strictly
 * navigation-only and switchable from the settings page.
 */
public final class FrameRateUnlock {

    private static final String TAG = "[AmapSkinLab] FRAME_RATE ";
    private static final String CTRL_CLASS = "com.autonavi.ae.gmap.AMapController";
    private static final String ENGINE_CLASS = "com.autonavi.jni.ae.gmap.GLMapEngine";
    private static final String SURFACE_CLASS = "android.view.Surface";
    private static final String VMAP_CLASS = "com.autonavi.jni.vmap.dsl.VMapSceneWrapper";
    private static final String MAPVIEW_CLASS = "com.autonavi.map.core.MapViewImpl";
    private static final String NEWMAPVIEW_CLASS = "com.autonavi.map.core.NewMapViewImpl";

    private static final String[] SWITCH_PATHS = {
        "/sdcard/Android/data/com.autonavi.minimap/files/entry_switches.json",
        "/sdcard/Download/.amap_skin_entry_switches.json",
        "/sdcard/.amap_skin_entry_switches.json"
    };

    /**
     * class, method, fpsArgIndex (-1 = none), floorTag, boolArgIndex (-1 = none),
     * boolMode (1 force false, 2 force true).
     *
     * Index notes (17.06):
     *  - GLMapEngine public instance setters: (engineId, fps)
     *  - GLMapEngine private static native setters: (nativePtr, engineId, fps)
     *  - AMapController public instance setters: (engineId, fps)
     *  - VMapSceneWrapper global: (fps); per-scene: (sceneKey, fps);
     *    native: (a, b, c, fps)
     *  - AJX setters / MapViewImpl: (fps)
     */
    private static final String[][] HOOKS = {
        {ENGINE_CLASS, "setRenderFps", "1", "60", "-1", "0"},
        {ENGINE_CLASS, "setViewRenderFps", "1", "60", "-1", "0"},
        {ENGINE_CLASS, "setMaxFps", "1", "60", "-1", "0"},
        {ENGINE_CLASS, "setMinFps", "1", "60", "-1", "0"},
        {ENGINE_CLASS, "setRenderFpsWithTimer", "1", "60", "2", "1"},
        {ENGINE_CLASS, "setFpsControllerEnable", "-1", "0", "1", "1"},
        {ENGINE_CLASS, "setInUserAction", "-1", "0", "0", "2"},
        {ENGINE_CLASS, "nativeSetRenderFps", "2", "60", "-1", "0"},
        {ENGINE_CLASS, "nativeSetViewRenderFps", "2", "60", "-1", "0"},
        {ENGINE_CLASS, "nativeSetMaxFps", "2", "60", "-1", "0"},
        {ENGINE_CLASS, "nativeSetMinFps", "2", "60", "-1", "0"},
        {ENGINE_CLASS, "nativeSetRenderFpsWithTimer", "2", "60", "3", "1"},
        {ENGINE_CLASS, "nativeSetFpsControllerEnable", "-1", "0", "2", "1"},
        {CTRL_CLASS, "setRenderFps", "1", "60", "-1", "0"},
        {CTRL_CLASS, "setRenderFpsOfDropFrame", "1", "60", "-1", "0"},
        {CTRL_CLASS, "setViewRenderFps", "1", "60", "-1", "0"},
        {CTRL_CLASS, "setRenderFpsWithTimer", "1", "60", "2", "1"},
        {CTRL_CLASS, "setFpsControllerEnable", "-1", "0", "1", "1"},
        {VMAP_CLASS, "setGlobalMaxRenderFPS", "0", "60", "-1", "0"},
        {VMAP_CLASS, "setMaxRenderFPS", "1", "60", "-1", "0"},
        {VMAP_CLASS, "setMinRenderFPS", "1", "60", "-1", "0"},
        {VMAP_CLASS, "nativeSetMaxRenderFPS", "3", "60", "-1", "0"},
        {VMAP_CLASS, "nativeSetMinRenderFPS", "3", "60", "-1", "0"},
        {MAPVIEW_CLASS, "setNormalRenderFps", "0", "60", "-1", "0"},
        {NEWMAPVIEW_CLASS, "setNormalRenderFps", "0", "60", "-1", "0"},
        {"com.autonavi.minimap.ajx3.modules.ModuleMap", "setRenderFps", "0", "60", "-1", "0"},
        {"com.autonavi.minimap.ajx3.modules.falcon.natives.AbstractModuleMap", "setRenderFps", "0", "60", "-1", "0"},
        {"com.autonavi.minimap.ajx3.modules.ModuleAmapCanvas", "setMapFps", "0", "60", "-1", "0"}
    };

    private static boolean sEnabled;
    private static boolean sUiEnabled = true;
    private static boolean sInstalled;
    private static int sTargetFps = 60;
    private static int sMinFps = 60;
    private static boolean sTouchKeep = true;
    private static boolean sForceRender = true;
    private static ClassLoader sHost;
    private static Handler sHandler;
    private static long sLastSwitchCheck;
    private static long sLastApplyLog;
    private static int sLogBudget;

    /** Resolved live controller/engine for the pacing pulses. */
    private static volatile Object sCtrlObj;
    private static volatile Object sEngObj;
    private static volatile int[] sEngineIds;
    private static volatile Method sMResetTouch;
    private static volatile Method sMResetTime;
    private static volatile Method sMReqMap;
    private static volatile Method sMReqRender;

    /** Dedicated background thread: never blocks the UI thread at 60 Hz. */
    private static volatile Handler sBgHandler;
    private static volatile boolean sPulseOn;
    private static volatile int sGeneration;
    private static volatile int sPulseCount;
    private static volatile int sForceCount;
    private static volatile long sLastPulseLog;

    private FrameRateUnlock() {}

    /** Called from LocalAssets.install() right after EntryCleaner.install(host). */
    public static void install(ClassLoader host, String manifestText) {
        if (sInstalled) return;
        try {
            JSONObject fr = new JSONObject(manifestText).optJSONObject("frame_rate");
            if (fr == null || !fr.optBoolean("enabled", false)) {
                log(fr == null ? "disabled (no frame_rate section)"
                        : "disabled by manifest");
                return;
            }
            sTargetFps = clamp(fr.optInt("target_fps", 60), 30, 120);
            sMinFps = clamp(fr.optInt("min_fps", sTargetFps), 1, sTargetFps);
            sTouchKeep = fr.optBoolean("touch_keep", true);
            sForceRender = fr.optBoolean("force_render", true);
            if (!fr.optBoolean("nav_only", true)) {
                log("nav_only forced true");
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
            // Surface frame-rate hint: only raised while navigating.
            try {
                Class<?> surface = Class.forName(SURFACE_CLASS);
                XposedBridge.hookAllMethods(surface, "setFrameRate", new SurfaceFpsHook());
                ok++;
                log("hook OK " + SURFACE_CLASS + "#setFrameRate");
            } catch (Throwable t) {
                log("hook MISS " + SURFACE_CLASS + "#setFrameRate " + t);
            }
            startTick();
            log("installed hooks=" + ok + "/" + (HOOKS.length + 1)
                    + " target=" + sTargetFps + " min=" + sMinFps
                    + " touch=" + sTouchKeep + " force=" + sForceRender
                    + " ui=" + sUiEnabled);
        } catch (Throwable t) {
            log("install failed " + t);
        }
    }

    /** Called from EntryCleaner.noteNaviChanged() so the lift is immediate. */
    public static void onNaviChanged() {
        if (!sEnabled || !sUiEnabled) return;
        try {
            applyNow();
            startPulses();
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
    private static synchronized int applyNow() {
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
        int[] ids = resolveIds(eng, ec);
        if (ids == null) return -1;
        sCtrlObj = c;
        sEngObj = eng;
        sEngineIds = ids;
        cacheMethods(c.getClass());
        int lockMin = sTargetFps;
        for (int i = 0; i < ids.length; i++) {
            Integer id = Integer.valueOf(ids[i]);
            call(eng, ec, "setFpsControllerEnable", id, Boolean.FALSE);
            call(eng, ec, "setMaxFps", id, Integer.valueOf(sTargetFps));
            call(eng, ec, "setMinFps", id, Integer.valueOf(lockMin));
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
                    + " min=" + call(eng, ec, "getMinFps", Integer.valueOf(e0))
                    + " render=" + call(eng, ec, "getRenderFps", Integer.valueOf(e0))
                    + " advise=" + call(eng, ec, "getAdviseFPS", Integer.valueOf(e0))
                    + " target=" + sTargetFps + " pulse=" + sPulseOn);
        }
        return ids.length;
    }

    private static int[] resolveIds(Object eng, Class<?> ec) {
        for (int i = 0; i < 4; i++) {
            Object o = call(eng, ec, "getEngineIDs", Integer.valueOf(i));
            if (o instanceof int[] && ((int[]) o).length > 0) return (int[]) o;
        }
        return null;
    }

    private static void cacheMethods(Class<?> cc) {
        if (sMResetTouch != null && sMReqMap != null) return;
        try {
            if (sMResetTouch == null) {
                sMResetTouch = cc.getMethod("resetRenderTimeInTouch", int.class);
            }
        } catch (Throwable ignored) {}
        try {
            if (sMResetTime == null) {
                sMResetTime = cc.getMethod("resetRenderTime", int.class);
            }
        } catch (Throwable ignored) {}
        try {
            if (sMReqMap == null) {
                sMReqMap = cc.getMethod("requestMapRender", int.class);
            }
        } catch (Throwable ignored) {}
        try {
            if (sMReqRender == null) {
                sMReqRender = cc.getMethod("requestRender", int.class);
            }
        } catch (Throwable ignored) {}
    }

    /** Start the background pacing pulses (idempotent). */
    private static synchronized void startPulses() {
        if (sPulseOn) return;
        if (!sEnabled || !sUiEnabled || !EntryCleaner.isNavigatingFast()) return;
        if (!sTouchKeep && !sForceRender) return;
        try {
            if (sBgHandler == null) {
                HandlerThread t = new HandlerThread("AmapFpsPulse");
                t.setDaemon(true);
                t.start();
                sBgHandler = new Handler(t.getLooper());
            }
            int gen = ++sGeneration;
            sPulseOn = true;
            sPulseCount = 0;
            sForceCount = 0;
            if (sTouchKeep) sBgHandler.post(new FpsPulse(gen));
            if (sForceRender) sBgHandler.post(new FpsForce(gen));
            log("pulse started touch=" + sTouchKeep + " force=" + sForceRender
                    + " target=" + sTargetFps);
        } catch (Throwable t) {
            sPulseOn = false;
            log("pulse start failed " + t);
        }
    }

    private static synchronized void stopPulses() {
        if (!sPulseOn && sGeneration == 0) return;
        sPulseOn = false;
        sGeneration++;
        try {
            if (sBgHandler != null) sBgHandler.removeCallbacksAndMessages(null);
        } catch (Throwable ignored) {}
    }

    private static boolean pulseActive(int gen) {
        if (!sPulseOn || gen != sGeneration) return false;
        if (!sEnabled || !sUiEnabled || !EntryCleaner.isNavigatingFast()) {
            sPulseOn = false;
            return false;
        }
        return true;
    }

    private static void invokeInt(Method m, Object target, int id) {
        if (m == null || target == null) return;
        try {
            m.invoke(target, Integer.valueOf(id));
        } catch (Throwable ignored) {
        }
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

    /**
     * android.view.Surface#setFrameRate(float, ...) hint. The host lowers the
     * surface hint to 30 Hz in navigation; raise only low values while
     * navigating, leave non-navigation and high-refresh hints untouched.
     */
    static final class SurfaceFpsHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
            if (!sEnabled || !sUiEnabled || !EntryCleaner.isNavigatingFast()) return;
            try {
                Object[] a = p.args;
                if (a == null || a.length < 1 || !(a[0] instanceof Float)) return;
                float v = ((Float) a[0]).floatValue();
                if (Float.isNaN(v) || v <= 0f || v >= sTargetFps) return;
                a[0] = Float.valueOf((float) sTargetFps);
                if (sLogBudget < 24) {
                    sLogBudget++;
                    log("clamp setFrameRate " + (int) v + "->" + sTargetFps);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** Named (non-anonymous) 2 s tick; owns navigation gating and pulses. */
    static final class FpsTick implements Runnable {
        @Override
        public void run() {
            try {
                if (sHandler != null) sHandler.postDelayed(this, 2000L);
                if (!sEnabled) return;
                refreshUiSwitch();
                if (!sUiEnabled || !EntryCleaner.isNavigatingFast()) {
                    stopPulses();
                    return;
                }
                applyNow();
                startPulses();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 300 ms touch keep-alive: tricks the GL engine into staying in active mode. */
    static final class FpsPulse implements Runnable {
        private final int gen;

        FpsPulse(int gen) {
            this.gen = gen;
        }

        @Override
        public void run() {
            try {
                if (!pulseActive(gen)) return;
                Object ctrl = sCtrlObj;
                int[] ids = sEngineIds;
                if (ctrl != null && ids != null) {
                    for (int i = 0; i < ids.length; i++) {
                        invokeInt(sMResetTouch, ctrl, ids[i]);
                        if ((sPulseCount & 3) == 0) invokeInt(sMResetTime, ctrl, ids[i]);
                    }
                    sPulseCount++;
                }
                if (sBgHandler != null) sBgHandler.postDelayed(this, 300L);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 16 ms frame request: keeps the map rendering at the target rate in navigation. */
    static final class FpsForce implements Runnable {
        private final int gen;

        FpsForce(int gen) {
            this.gen = gen;
        }

        @Override
        public void run() {
            try {
                if (!pulseActive(gen)) return;
                Object ctrl = sCtrlObj;
                int[] ids = sEngineIds;
                if (ctrl != null && ids != null) {
                    for (int i = 0; i < ids.length; i++) {
                        invokeInt(sMReqMap, ctrl, ids[i]);
                        invokeInt(sMReqRender, ctrl, ids[i]);
                    }
                    sForceCount++;
                }
                if (sBgHandler != null) sBgHandler.postDelayed(this, 16L);
            } catch (Throwable ignored) {
            }
        }
    }
}
