package com.dsh.amapskinhook;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** JVM tests for the A-stage navigation-only fps clamp. */
public final class FrameRateUnlockTest {

    private static int checks;

    private static void ok(boolean b, String label) {
        checks++;
        if (!b) throw new AssertionError("FAIL: " + label);
    }

    private static void setBool(Class<?> c, String name, boolean v) throws Exception {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        f.setBoolean(null, v);
    }

    private static boolean getBool(Class<?> c, String name) throws Exception {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.getBoolean(null);
    }

    private static XC_MethodHook.MethodHookParam args(Object... a) {
        XC_MethodHook.MethodHookParam p = new XC_MethodHook.MethodHookParam();
        p.args = a;
        return p;
    }

    public static void main(String[] a) throws Throwable {
        // Disabled manifest must not enable the layer or register any hook.
        XposedBridge.clearHooks();
        setBool(FrameRateUnlock.class, "sEnabled", false);
        setBool(FrameRateUnlock.class, "sInstalled", false);
        FrameRateUnlock.install(FrameRateUnlockTest.class.getClassLoader(),
                "{\"version\":3,\"frame_rate\":{\"enabled\":false}}");
        ok(!getBool(FrameRateUnlock.class, "sEnabled"), "disabled manifest keeps layer off");
        ok(XposedBridge.getHooks().isEmpty(), "disabled manifest registers no hook");

        // Enabled manifest: target/min floors from the manifest.
        setBool(FrameRateUnlock.class, "sInstalled", false);
        FrameRateUnlock.install(FrameRateUnlockTest.class.getClassLoader(),
                "{\"version\":3,\"frame_rate\":{\"enabled\":true,"
                        + "\"target_fps\":90,\"min_fps\":45,\"nav_only\":false}}");
        ok(getBool(FrameRateUnlock.class, "sEnabled"), "enabled manifest turns layer on");
        ok(getBool(FrameRateUnlock.class, "sEglGuard"),
                "egl guard defaults on when manifest omits egl_guard");
        Field tf = FrameRateUnlock.class.getDeclaredField("sTargetFps");
        tf.setAccessible(true);
        Field mf = FrameRateUnlock.class.getDeclaredField("sMinFps");
        mf.setAccessible(true);
        ok(tf.getInt(null) == 90, "target_fps read from manifest");
        ok(mf.getInt(null) == 45, "min_fps read from manifest");

        // Reset to a deterministic state for the callback tests.
        setBool(FrameRateUnlock.class, "sEnabled", true);
        setBool(FrameRateUnlock.class, "sUiEnabled", true);
        setBool(EntryCleaner.class, "sNaviServiceActive", false);
        Field until = EntryCleaner.class.getDeclaredField("sNaviActiveUntil");
        until.setAccessible(true);
        until.setLong(null, 0L);

        // fps hook targets only the fps argument (index 1); engineId at index 0
        // must never be clamped.
        FrameRateUnlock.FpsHook fps = new FrameRateUnlock.FpsHook(1, 60, -1, 0);

        // Non-navigation: no parameter is rewritten (NAV_OPT stays intact).
        XC_MethodHook.MethodHookParam p1 = args(Integer.valueOf(3), Integer.valueOf(24),
                Integer.valueOf(90));
        fps.beforeHookedMethod(p1);
        ok(Integer.valueOf(3).equals(p1.args[0]), "non-navi leaves engineId untouched");
        ok(Integer.valueOf(24).equals(p1.args[1]), "non-navi leaves low fps untouched");
        ok(Integer.valueOf(90).equals(p1.args[2]), "non-navi leaves high int untouched");

        // Navigation: clamp only index 1 when positive and below the floor.
        setBool(EntryCleaner.class, "sNaviServiceActive", true);
        XC_MethodHook.MethodHookParam p2 = args(Integer.valueOf(3), Integer.valueOf(10),
                Integer.valueOf(90), Boolean.TRUE, "abc");
        fps.beforeHookedMethod(p2);
        ok(Integer.valueOf(3).equals(p2.args[0]), "engineId arg0 is never clamped");
        ok(Integer.valueOf(60).equals(p2.args[1]), "navi clamps fps arg1 to floor");
        ok(Integer.valueOf(90).equals(p2.args[2]), "navi keeps higher int");
        ok(Boolean.TRUE.equals(p2.args[3]), "int mode does not touch booleans");
        ok("abc".equals(p2.args[4]), "int mode does not touch strings");
        XC_MethodHook.MethodHookParam p2b = args(Integer.valueOf(3), Integer.valueOf(0));
        fps.beforeHookedMethod(p2b);
        ok(Integer.valueOf(0).equals(p2b.args[1]), "navi keeps zero (special value)");

        // Boolean force modes target the configured argument only.
        FrameRateUnlock.FpsHook off = new FrameRateUnlock.FpsHook(-1, 0, 1, 1);
        XC_MethodHook.MethodHookParam p3 = args(Integer.valueOf(3), Boolean.TRUE);
        off.beforeHookedMethod(p3);
        ok(Integer.valueOf(3).equals(p3.args[0]), "force-false leaves engineId alone");
        ok(Boolean.FALSE.equals(p3.args[1]), "force-false flips bool arg1");

        FrameRateUnlock.FpsHook on = new FrameRateUnlock.FpsHook(-1, 0, 0, 2);
        XC_MethodHook.MethodHookParam p4 = args(Boolean.FALSE, Boolean.TRUE);
        on.beforeHookedMethod(p4);
        ok(Boolean.TRUE.equals(p4.args[0]), "force-true flips false (userAction)");
        ok(Boolean.TRUE.equals(p4.args[1]), "force-true leaves other arg");

        // UI switch is a hard gate even with navigation active.
        setBool(FrameRateUnlock.class, "sUiEnabled", false);
        XC_MethodHook.MethodHookParam p5 = args(Integer.valueOf(24));
        fps.beforeHookedMethod(p5);
        ok(Integer.valueOf(24).equals(p5.args[0]), "UI switch off blocks rewrite");
        setBool(FrameRateUnlock.class, "sUiEnabled", true);

        // layer off is a hard gate too.
        setBool(FrameRateUnlock.class, "sEnabled", false);
        XC_MethodHook.MethodHookParam p6 = args(Integer.valueOf(24));
        fps.beforeHookedMethod(p6);
        ok(Integer.valueOf(24).equals(p6.args[0]), "layer off blocks rewrite");
        setBool(FrameRateUnlock.class, "sEnabled", true);

        // nav_only cannot be turned off by the manifest: outside navigation
        // the callback must remain inert.
        setBool(EntryCleaner.class, "sNaviServiceActive", false);
        XC_MethodHook.MethodHookParam p7 = args(Integer.valueOf(24));
        fps.beforeHookedMethod(p7);
        ok(Integer.valueOf(24).equals(p7.args[0]), "nav_only enforced regardless of manifest");

        // Tick must never throw on the JVM stubs.
        new FrameRateUnlock.FpsTick().run();
        FrameRateUnlock.onNaviChanged();
        ok(true, "tick and onNaviChanged are exception-safe");

        // Manifest can still explicitly turn the EGL guard off.
        setBool(FrameRateUnlock.class, "sInstalled", false);
        FrameRateUnlock.install(FrameRateUnlockTest.class.getClassLoader(),
                "{\"version\":3,\"frame_rate\":{\"enabled\":true,"
                        + "\"target_fps\":90,\"min_fps\":45,\"egl_guard\":false}}");
        ok(!getBool(FrameRateUnlock.class, "sEglGuard"),
                "manifest egl_guard=false switches EGL guard off");
        ok(getBool(FrameRateUnlock.class, "sEnabled"),
                "manifest egl_guard=false keeps the fps layer enabled");

        // ---- EGL guard (fps_egl_guard): independent switch gates all three hooks ----
        setBool(FrameRateUnlock.class, "sEnabled", true);
        setBool(FrameRateUnlock.class, "sUiEnabled", true);
        setBool(EntryCleaner.class, "sNaviServiceActive", true);
        setBool(FrameRateUnlock.class, "sEglGuard", false);
        Method mAdv = FakeEgl.class.getDeclaredMethod("getAdviseFPS", int.class);
        XC_MethodHook.MethodHookParam pa = new XC_MethodHook.MethodHookParam();
        pa.method = mAdv;
        pa.args = new Object[]{Integer.valueOf(1)};
        new FrameRateUnlock.AdviseFpsHook().beforeHookedMethod(pa);
        ok(!pa.returnEarly && pa.getResult() == null,
                "egl guard off leaves getAdviseFPS untouched");
        setBool(FrameRateUnlock.class, "sEglGuard", true);
        new FrameRateUnlock.AdviseFpsHook().beforeHookedMethod(pa);
        ok(pa.returnEarly && Integer.valueOf(90).equals(pa.getResult()),
                "egl guard on forces getAdviseFPS to target_fps");

        Method mDrop = FakeEgl.class.getDeclaredMethod("OnEGLAutoDropFrame",
                int.class, int.class, boolean.class);
        XC_MethodHook.MethodHookParam pd = new XC_MethodHook.MethodHookParam();
        pd.method = mDrop;
        pd.args = new Object[]{Integer.valueOf(1), Integer.valueOf(2), Boolean.TRUE};
        new FrameRateUnlock.DropFrameGuardHook().beforeHookedMethod(pd);
        ok(pd.returnEarly, "egl guard on swallows OnEGLAutoDropFrame");

        // Wrong signature overload must never be touched.
        Method mWrong = FakeEgl.class.getDeclaredMethod("getAdviseFPS", int.class, int.class);
        XC_MethodHook.MethodHookParam pw = new XC_MethodHook.MethodHookParam();
        pw.method = mWrong;
        pw.args = new Object[]{Integer.valueOf(1), Integer.valueOf(2)};
        new FrameRateUnlock.AdviseFpsHook().beforeHookedMethod(pw);
        ok(!pw.returnEarly, "advise hook ignores non-matching overload");

        // Non-navigation keeps all EGL hooks inert even when switch is on.
        setBool(EntryCleaner.class, "sNaviServiceActive", false);
        XC_MethodHook.MethodHookParam pn = new XC_MethodHook.MethodHookParam();
        pn.method = mAdv;
        pn.args = new Object[]{Integer.valueOf(1)};
        new FrameRateUnlock.AdviseFpsHook().beforeHookedMethod(pn);
        ok(!pn.returnEarly, "egl guard respects navigation gate");

        // Pacer hook must be exception-safe on the JVM stubs.
        new FrameRateUnlock.RenderPacerHook().beforeHookedMethod(
                new XC_MethodHook.MethodHookParam());
        ok(true, "render pacer hook is exception-safe");

        System.out.println("ALL FRAME RATE TESTS PASSED (" + checks + " checks)");
    }

    static final class FakeEgl {
        public int getAdviseFPS(int id) { return 30; }
        public int getAdviseFPS(int id, int x) { return 30; }
        public void OnEGLAutoDropFrame(int a, int b, boolean c) {}
        public void OnEGLRenderFrame(int a, int b) {}
    }
}
