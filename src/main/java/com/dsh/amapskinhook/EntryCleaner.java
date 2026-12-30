package com.dsh.amapskinhook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.TextView;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Optional home entry pruning: 去除扫街榜 (kill_saojie) / 去除探索 (kill_explore).
 *
 * Driven by module SharedPreferences "amap_skin_lab", both default to true.
 *
 * Two channels, both on the OUTPUT side so the original
 * AmapSkinHook.forceOwned() red line is never touched:
 *   1. JSON pruning of home tool/card responses (高德扫街榜 tool item id=483,
 *      saojie_card / rankLanding schema, saojiebangceshi newIcon) on AJX
 *      notifyJs(args[3]) and AosResponse getResponseBodyString/Data.
 *   2. View-level hiding of the bottom "探索" tab item (TabItemLayoutV2),
 *      whose label comes from an encrypted AJX bundle and never appears in
 *      any DEX string or network response.
 *
 * This class never writes owned / price / rights fields.
 */
public final class EntryCleaner {

    private static final String PREF = "amap_skin_lab";
    private static final String AOS_CLASS =
            "com.amap.bundle.aosservice.response.AosResponse";
    private static final String AJX_CLASS =
            "com.autonavi.minimap.ajx3.modules.net.ModuleRequest";
    private static boolean sKillSaojie = true;
    private static boolean sKillExplore = true;
    private static boolean sKillSplashAlimama = true;
    private static boolean sKillPromoCards = true;
    private static boolean sKillToolsGrid = true;
    private static final String DEFAULT_SEARCH_HINT = "查找地点、公交、地铁";
    private static int sAlimamaLog;
    private static int sPromoLog;
    private static int sToolsHiddenLog;
    private static final List<WeakReference<View>> sToolsHidden =
            new ArrayList<WeakReference<View>>();
    private static boolean sLoaded;
    private static boolean sInstalled;
    private static long sLastRefresh;
    private static int sRefreshLogCount;
    private static int sSaojieRemoved;
    private static int sExploreHidden;
    private static int sTicks;
    private static Activity sLastActivity;
    private static Handler sMainHandler;
    private static WeakReference<View> sHiddenTab;
    private static final List<WeakReference<View>> sSaojieHidden =
            new ArrayList<WeakReference<View>>();
    private static final List<WeakReference<View>> sPlaceholderHidden =
            new ArrayList<WeakReference<View>>();
    private static int sSaojieHiddenLog;
    private static WeakReference<ViewGroup> sSaojieList;
    private static int sSaojieListHeight = -1;
    private static final List<CollapseEntry> sCollapseBackup =
            new ArrayList<CollapseEntry>();
    // Navigation performance guard: skip costly decor scans and home-feed JSON
    // walks while driving navigation is active, keeping frame pacing stable.
    // On 17.06 the navigation UI is an AJX page hosted inside SplashActivity and
    // the immersive service only runs for 沉浸导航, so neither Activity name nor
    // AMapImmerseNaviService can detect ordinary navigation. The AJX request
    // /ws/user/vassets/using/simple with {"queryScene":"navigation"} is emitted
    // exactly when navigation starts; that is the primary trigger.
    private static volatile long sNaviActiveUntil;
    private static volatile long sNavSceneAt;
    private static volatile boolean sNaviServiceActive;
    private static boolean sNaviOptLogged;
    private static long sNaviVisLogAt;
    private static int sSplashBlockLog;
    private static int sCarlogoReqLog;

    private static final class CollapseEntry {
        final WeakReference<View> view;
        final int height;
        final int lpHeight;
        final android.graphics.drawable.Drawable background;
        CollapseEntry(View v) {
            view = new WeakReference<View>(v);
            height = v.getHeight();
            lpHeight = v.getLayoutParams() == null ? -1 : v.getLayoutParams().height;
            background = v.getBackground();
        }
    }

    private EntryCleaner() {}

    /** Install all optional pruning hooks once the host ClassLoader is ready. */
    public static synchronized void install(ClassLoader cl) {
        if (sInstalled || cl == null) return;
        boolean any = false;
        try {
            Class<?> req = XposedHelpers.findClass(AJX_CLASS, cl);
            XposedBridge.hookAllMethods(req, "fetch", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args == null || p.args.length < 2
                                || !(p.args[1] instanceof String)) return;
                        String options = (String) p.args[1];
                        String redirected = NativeStore.redirectDefaultVoiceUse(options);
                        if (redirected != null) {
                            p.args[1] = redirected;
                            options = redirected;
                        }
                        JSONObject opt = new JSONObject(options);
                        String url = opt.optString("url", "");
                        if (url.indexOf("alimama/splash_screen") >= 0 && killSplashAlimama()) {
                            p.setResult(null);
                            if (sAlimamaLog < 8) {
                                sAlimamaLog++;
                                note("SPLASH_ALIMAMA fetch blocked");
                            }
                            return;
                        }
                        if (url.indexOf("vassets/using/simple") >= 0
                                && options.indexOf("queryScene") >= 0
                                && options.indexOf("navigation") >= 0) {
                            noteNavScene();
                        }
                        noteNaviRequest(url);
                        NativeStore.noteUseResource(options);
                        if (url.indexOf("carLogo") >= 0) {
                            NativeStore.invalidateActiveLogo();
                        }
                        if (url.indexOf("carLogo") >= 0 && sCarlogoReqLog < 12) {
                            sCarlogoReqLog++;
                            String compact = url.length() > 110
                                    ? url.substring(Math.max(0, url.length() - 110)) : url;
                            note("CARLOGO_REQ " + compact + " optlen=" + options.length());
                        }
                        if (url.indexOf("digital/set") >= 0
                                || url.indexOf("carLogo/is_used") >= 0
                                || url.indexOf("piece/insuit") >= 0
                                || url.indexOf("skin/setup") >= 0) {
                            NativeStore.noteDenyWindow();
                        }
                        if (url.indexOf("/ws/user/theme/voice/resource/info") >= 0) {
                            String id = queryParam(url, "id");
                            String scene = queryParam(url, "query_scene");
                            boolean auto = isNavigatingFast()
                                    || System.currentTimeMillis() - sNavSceneAt < 15000L;
                            if (auto && "123".equals(id)) {
                                String pid = NativeStore.pinnedVoiceId();
                                if (pid.length() > 0) {
                                    String replaced = options.replace("id=123", "id=" + pid);
                                    if (!replaced.equals(options)) {
                                        p.args[1] = replaced;
                                        options = replaced;
                                        url = url.replace("id=123", "id=" + pid);
                                        id = pid;
                                        note("VOICE_INFO_REDIRECT 123 -> " + pid);
                                    }
                                }
                            }
                            if (id.length() > 0) {
                                NativeStore.noteVoiceInfoRequest(id, scene, auto);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(req, "notifyJs", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args != null && p.args.length == 8
                                && p.args[3] instanceof String) {
                            String raw = (String) p.args[3];
                            String fixed = patch(raw);
                            if (fixed != null) p.args[3] = fixed;
                        }
                    } catch (Throwable ignored) {}
                }
            });
            any = true;
        } catch (Throwable t) {
            note("ENTRY_CLEANER_AJX_ERROR " + t);
        }
        // Block 扫街榜 feed cards on their very first draw. AJX binds card
        // titles asynchronously, so geometry + AjxList2 direct-child ancestry
        // is used as the early predicate, with title matching as a fallback.
        try {
            Class<?> abs = XposedHelpers.findClass(
                    "com.autonavi.minimap.ajx3.widget.view.AjxAbsoluteLayout", cl);
            XposedBridge.hookAllMethods(abs, "onDraw", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (isNavigatingFast()) return;
                        View v = (View) p.thisObject;
                        if (isHiddenByUs(v)) {
                            p.setResult(null);
                            return;
                        }
                        if (!killSaojie() || !isHomeSubtree(v) || !inFeedList(v)) return;
                        if (!cardGeometry(v)) return;
                        String title = findSaojieCardTitle(v, 0);
                        hideSaojieView(v, title != null ? title : "prebind");
                        p.setResult(null);
                    } catch (Throwable ignored) {
                    }
                }
            });
            note("ENTRY_CLEANER card onDraw hook installed");
        } catch (Throwable t) {
            note("ENTRY_CLEANER_AJXABS_ERROR " + t);
        }
        try {
            Class<?> aos = XposedHelpers.findClass(AOS_CLASS, cl);
            XC_MethodHook hook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        if (r instanceof String) {
                            String fixed = patch((String) r);
                            if (fixed != null) p.setResult(fixed);
                        } else if (r instanceof byte[]) {
                            String s = new String((byte[]) r, "UTF-8");
                            String fixed = patch(s);
                            if (fixed != null) p.setResult(fixed.getBytes("UTF-8"));
                        }
                    } catch (Throwable ignored) {}
                }
            };
            XposedBridge.hookAllMethods(aos, "getResponseBodyString", hook);
            XposedBridge.hookAllMethods(aos, "getResponseBodyData", hook);
            any = true;
        } catch (Throwable t) {
            note("ENTRY_CLEANER_AOS_ERROR " + t);
        }
        try {
            Class<?> main = XposedHelpers.findClass(
                    "com.autonavi.map.activity.SplashActivity", cl);
            XposedBridge.hookAllMethods(main, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        sLastActivity = (Activity) p.thisObject;
                        if (sTicks < 5) note("ENTRY_CLEANER onResume " + sLastActivity.getClass().getName());
                        try { LuluUi.checkUpdateOnHostResume(sLastActivity); } catch (Throwable ignored) {}
                        postDecorSync(120);
                    } catch (Throwable ignored) {}
                }
            });
            any = true;
        } catch (Throwable ignored) {
            // Main Activity may not be loaded yet; ActivityThread fallback covers it.
        }
        installSplashHardening(cl);
        installPromoHooks(cl);
        installNaviStateHooks(cl);
        if (any) {
            sInstalled = true;
            sLastRefresh = 0;
            postDecorSync(200);
            note("ENTRY_CLEANER installed saojie=" + killSaojie()
                    + " explore=" + killExplore() + " splashHard=true naviOpt=true"
                    + " alimama=" + killSplashAlimama() + " promo=" + killPromoCards()
                    + " tools=" + killToolsGrid());
        }
    }

    /** Strict navigation page check: package-prefix or exact suffix only.
     *  A loose "contains navi" test and URL-only bootstrap signals both fire
     *  on the home startup traffic (config/voice/navi resources), which used
     *  to pause the home cleaning and leave 扫街榜/天气/探索 visible. */
    private static boolean isNaviActivity(Activity a) {
        if (a == null) return false;
        String n = a.getClass().getName();
        if (n.startsWith("com.autonavi.minimap.navi.")) return true;
        return n.endsWith("NaviActivity") || n.endsWith("NaviGuideActivity")
                || n.endsWith("NaviMapActivity") || n.endsWith("AMapNaviActivity");
    }

    /** Navigation start: using/simple is requested with queryScene=navigation
     *  the moment the route enters driving navigation. On 17.06 the navigation
     *  UI is an AJX page inside SplashActivity and the immersive service only
     *  runs for 沉浸导航, so Activity name / service hooks never fire. */
    private static void noteNavScene() {
        long now = System.currentTimeMillis();
        boolean fresh = now - sNavSceneAt > 5000L;
        sNavSceneAt = now;
        sNaviActiveUntil = now + 180000L;
        if (fresh) note("NAV_SCENE navigation window=180s");
        FrameRateUnlock.onNaviChanged();
    }

    /** Extend the navigation window on real navigation traffic only after it
     *  was opened by an explicit navigation start. */
    private static void noteNaviRequest(String url) {
        if (url == null) return;
        long now = System.currentTimeMillis();
        if (!sNaviServiceActive && now >= sNaviActiveUntil) return;
        String u = url.toLowerCase(java.util.Locale.ROOT);
        if (u.indexOf("/navi/") >= 0 || u.indexOf("/drivenavi") >= 0
                || u.indexOf("immersive_navi") >= 0
                || u.indexOf("immersennavi") >= 0 || u.indexOf("carnavi") >= 0
                || u.indexOf("/navigation") >= 0 || u.indexOf("navi/route") >= 0) {
            sNaviActiveUntil = Math.max(sNaviActiveUntil, now + 120000L);
        }
    }

    /** Fast navigation check (flags only, no reflection / view traversal). */
    public static boolean isNavigatingFast() {
        return sNaviServiceActive || System.currentTimeMillis() < sNaviActiveUntil;
    }

    /** Full navigation check including current Activity name. */
    public static boolean isNavigating() {
        if (isNavigatingFast()) return true;
        try {
            Activity a = sLastActivity != null ? sLastActivity : currentActivity();
            return isNaviActivity(a);
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Keep the navigation window honest: while the home subtree is hidden
     *  (navigation AJX page on top) extend it; once home is visible again and
     *  the start burst is over, end it so home cleaning resumes immediately. */
    private static void syncNaviWindow() {
        if (sNaviServiceActive) return;
        long now = System.currentTimeMillis();
        if (now >= sNaviActiveUntil) return;
        Activity a = sLastActivity != null ? sLastActivity : currentActivity();
        if (a == null) return;
        View home;
        boolean homeShown;
        try {
            home = findHomeRoot(a.getWindow().getDecorView());
            homeShown = home != null && home.isShown();
        } catch (Throwable t) {
            return;
        }
        if (now - sNaviVisLogAt > 5000L) {
            sNaviVisLogAt = now;
            note("NAV_VIS home=" + (home != null) + " shown=" + homeShown
                    + " left=" + ((sNaviActiveUntil - now) / 1000L) + "s");
        }
        if (homeShown && now - sNavSceneAt > 8000L) {
            sNaviActiveUntil = 0L;
            note("NAV_SCENE clear (home visible)");
        } else if (!homeShown) {
            sNaviActiveUntil = now + 180000L;
        }
    }

    /** Second-layer splash hardening: block the native splash service,
     *  container draw and alimama/ajx splash channels that can survive the
     *  original linkage-message patch on a cold start. */
    private static void installSplashHardening(ClassLoader cl) {
        XC_MethodHook voidBlock = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    p.setResult(null);
                    if (sSplashBlockLog < 16) {
                        sSplashBlockLog++;
                        note("SPLASH_HARD_BLOCK " + p.method.getName());
                    }
                } catch (Throwable ignored) {
                }
            }
        };
        XC_MethodHook falseBlock = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    p.setResult(Boolean.FALSE);
                    if (sSplashBlockLog < 16) {
                        sSplashBlockLog++;
                        note("SPLASH_HARD_BLOCK " + p.method.getName());
                    }
                } catch (Throwable ignored) {
                }
            }
        };
        XC_MethodHook emptyBlock = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    p.setResult("");
                } catch (Throwable ignored) {
                }
            }
        };
        XC_MethodHook containerBlock = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    View v = (View) p.thisObject;
                    if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
                    p.setResult(null);
                    if (sSplashBlockLog < 16) {
                        sSplashBlockLog++;
                        note("SPLASH_HARD_BLOCK container");
                    }
                } catch (Throwable ignored) {
                }
            }
        };
        String svc = "com.autonavi.minimap.impl.SplashScreenServiceImpl";
        hookSplashMethods(cl, svc, voidBlock,
                "tryShowSplashView", "showSplashMaskView", "fetchRealTime",
                "setSplashDrawable");
        hookSplashMethods(cl, svc, falseBlock,
                "addContinueLaunchMaskView", "isSplashShowing");
        hookSplashMethods(cl, svc, emptyBlock, "getLinkageMsg");
        hookSplashMethods(cl, "com.autonavi.minimap.component.SplashContainerView",
                containerBlock, "dispatchDraw", "doExistAnim");
        hookSplashMethods(cl, "com.autonavi.minimap.SplashViewManager",
                voidBlock, "startAd", "addAssistViewWithVideo");
        hookSplashMethods(cl, "com.autonavi.minimap.splashscreen.ajx.NativesModuleSplashScreen",
                voidBlock, "setSplashTransitionListener", "setSplashTransitionReady",
                "notifyLinkageMsgRenderComplete");
        try {
            Class<?> ah = XposedHelpers.findClass(
                    "com.autonavi.minimap.alimama.AlimamaRequestHolder", cl);
            XposedBridge.hookAllMethods(ah, "sendSplashScreen", new SplashAlimamaHook());
            note("SPLASH_ALIMAMA hook installed");
        } catch (Throwable t) {
            note("SPLASH_ALIMAMA hook miss " + t);
        }
        note("SPLASH_HARDEN installed");
    }

    /** Search hotword guard (kill_promo_cards): replace the preset hotword
     *  with the default search hint and block the preset-word request. */
    private static void installPromoHooks(ClassLoader cl) {
        try {
            Class<?> bar = XposedHelpers.findClass(
                    "com.autonavi.bundle.amaphome.components.searchbar.BaseSearchBar", cl);
            PromoHook promo = new PromoHook();
            String[] methods = {"setHotWordTxt", "setPreWordTextView", "requestPreSetWord"};
            int ok = 0;
            for (int i = 0; i < methods.length; i++) {
                try {
                    XposedBridge.hookAllMethods(bar, methods[i], promo);
                    ok++;
                } catch (Throwable ignored) {
                }
            }
            note("PROMO_CARDS hotword hooks=" + ok + "/" + methods.length);
        } catch (Throwable t) {
            note("PROMO_CARDS hotword hook miss " + t);
        }
    }

    private static void hookSplashMethods(ClassLoader cl, String name,
                                          XC_MethodHook hook, String... methods) {
        try {
            Class<?> c = XposedHelpers.findClass(name, cl);
            for (int i = 0; i < methods.length; i++) {
                try {
                    XposedBridge.hookAllMethods(c, methods[i], hook);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Track immersive navigation service lifetime to avoid main-thread work
     *  while the map is rendering navigation frames. */
    private static void installNaviStateHooks(ClassLoader cl) {
        try {
            Class<?> svc = XposedHelpers.findClass(
                    "com.autonavi.minimap.immersenavi.AMapImmerseNaviService", cl);
            XposedBridge.hookAllMethods(svc, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    sNaviServiceActive = true;
                    note("NAV_OPT active=true");
                }
            });
            XC_MethodHook stop = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (sNaviServiceActive) {
                        sNaviServiceActive = false;
                        sNaviActiveUntil = 0L;
                        note("NAV_OPT active=false");
                    }
                }
            };
            XposedBridge.hookAllMethods(svc, "onDestroy", stop);
            XposedBridge.hookAllMethods(svc, "onImmerseNaviDestroy", stop);
        } catch (Throwable ignored) {
            // Optional: fetch-based detection still covers navigation.
        }
    }

    /**
     * Refresh both switches from the MODULE's SharedPreferences (not the host's).
     * The original Config uses XSharedPreferences("com.dsh.amapskinhook",
     * "amap_skin_lab"); mirror that via reflection, with a direct XML read as
     * fallback. Throttled to 1 s so switches stay live without repeated IO.
     */
    private static void refresh() {
        long now = System.currentTimeMillis();
        if (sLoaded && now - sLastRefresh < 1000) return;
        sLastRefresh = now;
        // 1. Mirror file written by LuluUi into the host's external files dir.
        //    This is readable by the host process on every LSPosed build.
        String[] paths = {
            "/sdcard/Android/data/com.autonavi.minimap/files/entry_switches.json",
            "/sdcard/Download/.amap_skin_entry_switches.json",
            "/sdcard/.amap_skin_entry_switches.json"
        };
        for (int i = 0; i < paths.length; i++) {
            try {
                File sw = new File(paths[i]);
                if (!sw.exists()) continue;
                String text = readText(sw);
                boolean splash = readBool(text, "kill_splash", true);
                sKillSaojie = readBool(text, "kill_saojie", true);
                sKillExplore = readBool(text, "kill_explore", true);
                sKillSplashAlimama = readBool(text, "kill_splash_alimama", splash);
                sKillPromoCards = readBool(text, "kill_promo_cards", splash);
                sKillToolsGrid = readBool(text, "kill_tools_grid", splash);
                sLoaded = true;
                if (sRefreshLogCount < 3) {
                    sRefreshLogCount++;
                    note("ENTRY_CLEANER SWITCH_FILE " + i + " saojie=" + sKillSaojie
                            + " explore=" + sKillExplore + " alimama=" + sKillSplashAlimama
                            + " promo=" + sKillPromoCards + " tools=" + sKillToolsGrid);
                }
                return;
            } catch (Throwable ignored) {
            }
        }
        // 2. XSharedPreferences (original Config channel).
        try {
            Class<?> xsp = Class.forName("de.robv.android.xposed.XSharedPreferences");
            Object inst = xsp.getConstructor(String.class, String.class)
                    .newInstance("com.dsh.amapskinhook", PREF);
            try {
                Class<?> xh = Class.forName("de.robv.android.xposed.XposedHelpers");
                xh.getMethod("callMethod", Object.class, String.class, Object[].class)
                        .invoke(null, inst, "makeWorldReadable", new Object[0]);
            } catch (Throwable ignored) {
            }
            xsp.getMethod("reload").invoke(inst);
            Object all = xsp.getMethod("getAll").invoke(inst);
            if (all instanceof Map && !((Map<?, ?>) all).isEmpty()) {
                boolean splash = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_splash", true);
                sKillSaojie = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_saojie", true);
                sKillExplore = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_explore", true);
                sKillSplashAlimama = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_splash_alimama", splash);
                sKillPromoCards = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_promo_cards", splash);
                sKillToolsGrid = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_tools_grid", splash);
                sLoaded = true;
                return;
            }
        } catch (Throwable ignored) {
        }
        // 3. Direct module SP XML (when world-readable).
        try {
            File f = new File("/data/user/0/com.dsh.amapskinhook/shared_prefs/"
                    + PREF + ".xml");
            if (!f.exists()) return;
            String xml = readText(f);
            boolean splash = readBool(xml, "kill_splash", true);
            sKillSaojie = readBool(xml, "kill_saojie", true);
            sKillExplore = readBool(xml, "kill_explore", true);
            sKillSplashAlimama = readBool(xml, "kill_splash_alimama", splash);
            sKillPromoCards = readBool(xml, "kill_promo_cards", splash);
            sKillToolsGrid = readBool(xml, "kill_tools_grid", splash);
            sLoaded = true;
        } catch (Throwable ignored) {
        }
    }

    private static String readText(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        FileInputStream in = new FileInputStream(f);
        int off = 0;
        try {
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r <= 0) break;
                off += r;
            }
        } finally {
            in.close();
        }
        return new String(buf, 0, off, "UTF-8");
    }

    static boolean readBool(String text, String key, boolean dflt) {
        String needle = "name=\"" + key + "\"";
        int i = text.indexOf(needle);
        if (i >= 0) {
            int j = text.indexOf("value=\"", i);
            if (j < 0 || j > i + 120) return dflt;
            int e = text.indexOf('"', j + 7);
            return e >= 0 && "true".equals(text.substring(j + 7, e));
        }
        needle = "\"" + key + "\"";
        i = text.indexOf(needle);
        if (i < 0) return dflt;
        int j = text.indexOf(':', i + needle.length());
        if (j < 0 || j > i + 40) return dflt;
        int e = j + 1;
        while (e < text.length() && Character.isWhitespace(text.charAt(e))) e++;
        if (text.startsWith("true", e)) return true;
        if (text.startsWith("false", e)) return false;
        return dflt;
    }

    public static boolean killSaojie() {
        refresh();
        return sKillSaojie;
    }

    public static boolean killExplore() {
        refresh();
        return sKillExplore;
    }

    public static boolean killSplashAlimama() {
        refresh();
        return sKillSplashAlimama;
    }

    public static boolean killPromoCards() {
        refresh();
        return sKillPromoCards;
    }

    public static boolean killToolsGrid() {
        refresh();
        return sKillToolsGrid;
    }

    /** Quick gate before JSON parsing. */
    private static boolean interesting(String s) {
        if (s.indexOf("扫街") >= 0 || s.indexOf("saojie") >= 0
                || s.indexOf("Saojie") >= 0 || s.indexOf("rankLanding") >= 0
                || s.indexOf("探索") >= 0 || s.indexOf("home_explore") >= 0) {
            return true;
        }
        if (sKillPromoCards && (s.indexOf("cardList") >= 0 || s.indexOf("mapBizList") >= 0)
                && (s.indexOf("taxi") >= 0 || s.indexOf("Taxi") >= 0
                || s.indexOf("打车") >= 0)) {
            return true;
        }
        return sKillToolsGrid && s.indexOf("toolsRecommend") >= 0;
    }

    /** Returns a new body when changed, or null when unchanged. */
    public static String patch(String body) {
        try {
            if (isNavigatingFast()) return null;
            if (body == null || body.length() < 8) return null;
            char c0 = body.charAt(0);
            if (c0 != '{' && c0 != '[') return null;
            boolean saojie = killSaojie();
            boolean explore = killExplore();
            boolean promo = killPromoCards();
            boolean tools = killToolsGrid();
            if (!saojie && !explore && !promo && !tools) return null;
            if (!interesting(body)) return null;
            Object root = (c0 == '[') ? new JSONArray(body) : new JSONObject(body);
            int n = walk(root, saojie, explore, promo, tools);
            if (n == 0) return null;
            String out = root.toString();
            if (out.equals(body)) return null;
            if (saojie) sSaojieRemoved += n;
            if (sSaojieRemoved <= 12) note("ENTRY_CLEANER pruned n=" + n + " len=" + out.length());
            if ((promo || tools) && sPromoLog < 12) {
                sPromoLog++;
                note("PROMO_CARDS pruned n=" + n + " promo=" + promo + " tools=" + tools);
            }
            return out;
        } catch (Throwable t) {
            note("ENTRY_CLEANER_ERROR " + t);
            return null;
        }
    }

    private static int walk(Object o, boolean saojie, boolean explore,
                            boolean promo, boolean tools) {
        int n = 0;
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = a.length() - 1; i >= 0; i--) {
                Object item = a.opt(i);
                if (saojie && item instanceof JSONObject && isSaojieItem((JSONObject) item)) {
                    a.remove(i);
                    n++;
                    continue;
                }
                n += walk(item, saojie, explore, promo, tools);
            }
        } else if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = j.opt(k);
                if (saojie && "newIcon".equals(k) && v instanceof JSONObject
                        && isSaojieIcon((JSONObject) v)) {
                    it.remove();
                    n++;
                    continue;
                }
                if (promo && v instanceof JSONArray
                        && ("cardList".equals(k) || "mapBizList".equals(k))) {
                    n += pruneTaxiCards((JSONArray) v);
                }
                if (tools && "toolsRecommend".equals(k) && v instanceof JSONObject) {
                    n += pruneToolsGrid(v);
                }
                n += walk(v, saojie, explore, promo, tools);
            }
        }
        return n;
    }

    /** Feed card list pruning (kill_promo_cards): drop taxi promo cards. */
    private static int pruneTaxiCards(JSONArray a) {
        int n = 0;
        for (int i = a.length() - 1; i >= 0; i--) {
            Object item = a.opt(i);
            if (item instanceof JSONObject && isTaxiCard((JSONObject) item)) {
                a.remove(i);
                n++;
            }
        }
        return n;
    }

    private static final String[] CARD_NAME_KEYS = {
        "cardName", "card_name", "bizName", "biz_name",
        "dataKey", "data_key", "dataType", "data_type", "name", "cardClass"
    };

    private static boolean isTaxiCard(JSONObject j) {
        boolean cardLike = j.has("cardName") || j.has("card_name")
                || j.has("bizName") || j.has("biz_name")
                || j.has("dataKey") || j.has("data_key")
                || j.has("dataType") || j.has("data_type");
        if (!cardLike) return false;
        for (int i = 0; i < CARD_NAME_KEYS.length; i++) {
            String v = j.optString(CARD_NAME_KEYS[i], "");
            if (v.length() == 0) continue;
            String low = v.toLowerCase(java.util.Locale.ROOT);
            String norm = low.replace("_", "").replace("-", "").replace(" ", "");
            if (norm.indexOf("taxi") >= 0) return true;
            if (v.indexOf("打车") >= 0 || v.indexOf("出租车") >= 0) return true;
        }
        return false;
    }

    /** Home tool grid pruning (kill_tools_grid): only inside toolsRecommend. */
    private static int pruneToolsGrid(Object o) {
        int n = 0;
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = a.length() - 1; i >= 0; i--) {
                Object item = a.opt(i);
                if (item instanceof JSONObject && isGridToolItem((JSONObject) item)) {
                    a.remove(i);
                    n++;
                    continue;
                }
                n += pruneToolsGrid(item);
            }
        } else if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                n += pruneToolsGrid(j.opt(it.next()));
            }
        }
        return n;
    }

    private static boolean isGridToolItem(JSONObject j) {
        String name = j.optString("name", "").trim();
        if (name.length() == 0 || name.length() > 12) return false;
        boolean target = name.indexOf("更多工具") >= 0 || "更多".equals(name)
                || name.indexOf("扫街") >= 0
                || name.indexOf("秒送") >= 0
                || name.indexOf("订酒店") >= 0
                || name.indexOf("高德出行节") >= 0;
        if (!target) return false;
        return j.has("id") || j.has("schema") || j.has("red_dot_key")
                || j.has("icon") || j.has("iconUrl");
    }

    /** Home grid tool/card item for 高德扫街榜 (id=483, saojie_card, rankLanding). */
    private static boolean isSaojieItem(JSONObject j) {
        String name = j.optString("name", "");
        String schema = j.optString("schema", "");
        String redDot = j.optString("red_dot_key", "");
        if (name.indexOf("扫街榜") >= 0 || "saojiebangceshi".equals(name)) return true;
        if (schema.indexOf("saojie_card") >= 0
                || (schema.indexOf("rankLanding") >= 0 && schema.indexOf("扫街") >= 0)) {
            return true;
        }
        if ("home_entrance_tool_483".equals(redDot)) return true;
        return false;
    }

    private static boolean isSaojieIcon(JSONObject j) {
        String name = j.optString("name", "");
        String scheme = j.optString("scheme", "");
        return "saojiebangceshi".equals(name)
                || name.indexOf("扫街") >= 0
                || (scheme.indexOf("rankLanding") >= 0 && scheme.indexOf("扫街") >= 0);
    }

    /** Schedule a light periodic DecorView check (2 s) for the bottom 探索 tab. */
    private static void postDecorSync(long delay) {
        try {
            if (sMainHandler == null) sMainHandler = new Handler(Looper.getMainLooper());
            sMainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        sTicks++;
                        syncNaviWindow();
                        // Navigation renders at high frame rate: suspend all
                        // decor traversal and view scans until navigation ends.
                        if (isNavigating()) {
                            if (!sNaviOptLogged) {
                                sNaviOptLogged = true;
                                note("NAV_OPT pause decor sync src=" + (sNaviServiceActive
                                        ? "svc" : (isNaviActivity(sLastActivity)
                                        ? "act:" + sLastActivity.getClass().getName()
                                        : "url")));
                            }
                            postDecorSync(4000);
                            return;
                        }
                        if (sNaviOptLogged) {
                            sNaviOptLogged = false;
                            note("NAV_OPT resume decor sync");
                        }
                        // The cached Activity can go stale after an AJX page
                        // navigates away or recreates the home view. Prefer
                        // whichever live Activity currently hosts the home
                        // subtree so neither 扫街榜 nor the 探索 tab can
                        // reappear after returning from 我的 / 皮肤 / 会场.
                        if (!hasHomeDecor(sLastActivity)) {
                            Activity fresh = currentActivity();
                            if (hasHomeDecor(fresh)) sLastActivity = fresh;
                        }
                        if (sTicks == 1) {
                            note("ENTRY_CLEANER tick act=" + (sLastActivity == null
                                    ? "null" : sLastActivity.getClass().getName())
                                    + " explore=" + killExplore());
                            // First decor tick is the reliable cold-start signal:
                            // XposedBridge.hookAllMethods only looks at methods
                            // declared by SplashActivity itself, which does not
                            // override onResume. Only the main process has a
                            // live Activity, so the check runs exactly once.
                            Activity boot = sLastActivity != null
                                    ? sLastActivity : currentActivity();
                            if (boot != null) {
                                try { LuluUi.checkUpdateOnHostResume(boot); }
                                catch (Throwable ignored) {}
                            }
                        }
                        if (sLastActivity != null) {
                            syncExploreDecor(sLastActivity);
                            syncSaojieDecor(sLastActivity);
                        }
                    } catch (Throwable ignored) {
                    }
                    postDecorSync(sTicks < 20 ? 80 : 2000);
                }
            }, delay);
        } catch (Throwable ignored) {
        }
    }

    /** Hide or restore the bottom 探索 tab item without destroying its view. */
    private static void syncExploreDecor(Activity a) {
        try {
            if (!killExplore()) {
                if (sHiddenTab != null) {
                    View old = sHiddenTab.get();
                    sHiddenTab = null;
                    if (old != null) {
                        old.setVisibility(View.VISIBLE);
                        ViewParent p = old.getParent();
                        if (p instanceof View) ((View) p).requestLayout();
                        note("ENTRY_CLEANER explore tab restored");
                    }
                }
                return;
            }
            View decor = a.getWindow().getDecorView();
            if (sHiddenTab != null) {
                View old = sHiddenTab.get();
                // A stale WeakReference from a previous Activity/decor must
                // never suppress hiding the 探索 tab on the current home view.
                if (old == null || !isInViewTree(old, decor)) sHiddenTab = null;
            }
            if (sHiddenTab != null && sHiddenTab.get().getVisibility() == View.GONE) {
                return;
            }
            if (!isHomeFront(decor)) return;
            View label = findExploreLabelView(decor);
            if (label == null) return;
            ViewParent p = label.getParent();
            if (!(p instanceof View)) return;
            View item = (View) p;
            if (item.getWidth() >= decor.getWidth() * 3 / 4) return;
            if (item.getVisibility() != View.GONE) {
                item.setVisibility(View.GONE);
                sHiddenTab = new WeakReference<View>(item);
                ViewParent parent = item.getParent();
                if (parent instanceof View) ((View) parent).requestLayout();
                if (sExploreHidden < 8) {
                    sExploreHidden++;
                    note("ENTRY_CLEANER explore tab hidden class=" + item.getClass().getSimpleName());
                }
            }
        } catch (Throwable t) {
            note("ENTRY_CLEANER_DECOR_ERROR " + t);
        }
    }

    static String queryParam(String url, String key) {
        try {
            int q = url.indexOf('?');
            if (q < 0) return "";
            String[] parts = url.substring(q + 1).split("&");
            for (int i = 0; i < parts.length; i++) {
                int e = parts[i].indexOf('=');
                if (e > 0 && key.equals(parts[i].substring(0, e))) {
                    return parts[i].substring(e + 1);
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /* ---------------- 扫街榜 view-level hiding ---------------- */

    /**
     * All view-level home pruning must be confined to the home page subtree.
     * SplashActivity hosts every AJX page (personal centre, mall, skin detail,
     * comments, navigator, car logo); a global AjxList2/placeholder sweep hid
     * real content on those pages and made them flash then blank out.
     */
    private static boolean isHomeSubtree(View v) {
        ViewParent p = v == null ? null : v.getParent();
        for (int i = 0; i < 40 && p instanceof View; i++, p = p.getParent()) {
            String cn = ((View) p).getClass().getSimpleName();
            if ("QSScrollContainerV2".equals(cn)
                    || "NewQuickServiceView".equals(cn)
                    || "MapHomePageContentView".equals(cn)) {
                return true;
            }
        }
        return false;
    }

    /** Root of the home page (quick-service sheet + map widget column). */
    private static View findHomeRoot(View v) {
        if (v == null) return null;
        String cn = v.getClass().getSimpleName();
        if ("MapHomePageContentView".equals(cn)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findHomeRoot(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * True only when the home page is the topmost full-screen child of its
     * host container. Small overlays such as LiteTabBar (bottom navigation,
     * 246 px) sit above the home page permanently and must be ignored.
     */
    private static boolean isHomeFront(View decor) {
        View home = findHomeRoot(decor);
        if (home == null || !home.isShown()) return false;
        ViewParent p = home.getParent();
        if (!(p instanceof ViewGroup)) return true;
        ViewGroup g = (ViewGroup) p;
        int minH = decor.getHeight() * 50 / 100;
        for (int i = g.getChildCount() - 1; i >= 0; i--) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE || c.getWidth() <= 0
                    || c.getHeight() < minH) continue;
            View q = home;
            for (int k = 0; k < 12 && q != null; k++) {
                if (q == c) return true;
                ViewParent up = q.getParent();
                q = up instanceof View ? (View) up : null;
            }
            return false;
        }
        return false;
    }

    private static void syncSaojieDecor(Activity a) {
        try {
            boolean saojie = killSaojie();
            boolean tools = killToolsGrid();
            if (!saojie) restoreSaojie();
            if (!tools) restoreToolGrid();
            if (!saojie && !tools) return;
            View decor = a.getWindow().getDecorView();
            View home = findHomeRoot(decor);
            // Everything mutated below is strictly inside the home subtree.
            // A full-screen transparent overlay above the home page must not
            // disable pruning; isHomeFront() only guards the global 探索 tab.
            if (home == null || !home.isShown()) return;
            int w = decor.getWidth();
            int h = decor.getHeight();
            if (w <= 0 || h <= 0) return;
            if (saojie) {
                hideLottieWidget(home, home, w, h);
                scanSaojieCards(home, home, w, h);
                hideFeedPlaceholder(home);
                collapseSaojieList();
            }
            if (tools) scanToolGrid(home);
        } catch (Throwable t) {
            note("ENTRY_CLEANER_SAOJIE_ERROR " + t);
        }
    }

    /** View-side fallback for kill_tools_grid: hide only tool_box_item cells
     *  whose label is in the target list (更多工具/扫街/秒送/订酒店/出行节). */
    private static void scanToolGrid(View v) {
        try {
            if (v == null || isHiddenByUs(v)) return;
            if (isToolBoxItem(v)) {
                String label = collectText(v, 0);
                if (isGridToolLabel(label)) {
                    if (v.getVisibility() != View.GONE) {
                        v.setVisibility(View.GONE);
                        sToolsHidden.add(new WeakReference<View>(v));
                        if (sToolsHiddenLog < 12) {
                            sToolsHiddenLog++;
                            note("TOOLS_GRID hidden label=" + label);
                        }
                        ViewParent p = v.getParent();
                        if (p instanceof View) ((View) p).requestLayout();
                    }
                }
                return;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    scanToolGrid(g.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isToolBoxItem(View v) {
        try {
            int id = v.getId();
            if (id == View.NO_ID || v.getResources() == null) return false;
            String n = v.getResources().getResourceEntryName(id);
            return n != null && n.indexOf("tool_box_item") >= 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isGridToolLabel(String s) {
        if (s == null || s.length() == 0) return false;
        return s.indexOf("更多工具") >= 0 || "更多".equals(s)
                || s.indexOf("扫街") >= 0 || s.indexOf("秒送") >= 0
                || s.indexOf("订酒店") >= 0 || s.indexOf("高德出行节") >= 0;
    }

    private static String collectText(View v, int depth) {
        StringBuilder sb = new StringBuilder();
        collectTextInto(v, depth, sb);
        return sb.toString().trim();
    }

    private static void collectTextInto(View v, int depth, StringBuilder sb) {
        if (v == null || depth > 8 || sb.length() > 64) return;
        CharSequence cs = viewText(v);
        if (cs != null) sb.append(cs);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectTextInto(g.getChildAt(i), depth + 1, sb);
            }
        }
    }

    private static void restoreToolGrid() {
        if (sToolsHidden.isEmpty()) return;
        for (int i = sToolsHidden.size() - 1; i >= 0; i--) {
            View v = sToolsHidden.get(i).get();
            if (v != null && v.getVisibility() == View.GONE) v.setVisibility(View.VISIBLE);
        }
        sToolsHidden.clear();
        note("TOOLS_GRID restored");
    }

    /**
     * Before AJX binds the home feed, AjxList2 renders a full-width placeholder
     * (1200x908 at y=579) whose rounded card slots flash on launch. Only scan
     * the home subtree, and only hide direct AjxList2 children matching the
     * pre-bind placeholder geometry.
     */
    private static void hideFeedPlaceholder(View v) {
        if (!(v instanceof ViewGroup)) return;
        if ("AjxList2".equals(v.getClass().getSimpleName())
                || v.getClass().getSimpleName().endsWith("AjxList2")) {
            if (!isHomeSubtree(v)) return;
            if (v.getResources() == null) return;
            int rw = v.getResources().getDisplayMetrics().widthPixels;
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (isHiddenByUs(c) || c.getVisibility() == View.GONE) continue;
                if ("AjxAbsoluteLayout".equals(c.getClass().getSimpleName())
                        && c.getWidth() >= rw * 90 / 100
                        && c.getHeight() >= 500 && c.getTop() >= 500) {
                    c.setVisibility(View.GONE);
                    sPlaceholderHidden.add(new WeakReference<View>(c));
                    note("ENTRY_CLEANER feed placeholder hidden");
                }
            }
            return;
        }
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) hideFeedPlaceholder(g.getChildAt(i));
    }

    /**
     * AJX's PullToRefreshList (AjxList2) keeps the template's original height
     * (2294 px) after its cards are set GONE. Only shrink this list itself;
     * QSScrollContainerV2 and the home slide panel above it must keep their
     * original layout params so the native drag/snap gesture is untouched.
     */
    private static void collapseSaojieList() {
        ViewGroup list = sSaojieList == null ? null : sSaojieList.get();
        if (list == null || !isHomeSubtree(list)) return;
        int visibleBottom = 0;
        int hiddenCards = 0;
        for (int i = 0; i < list.getChildCount(); i++) {
            View c = list.getChildAt(i);
            if (isHiddenByUs(c)) {
                hiddenCards++;
                continue;
            }
            if (isPlaceholder(c)) continue;
            if (c.getVisibility() != View.GONE && c.getHeight() > 0
                    && c.getBottom() > visibleBottom) {
                visibleBottom = c.getBottom();
            }
        }
        if (hiddenCards == 0 || visibleBottom <= 0) return;
        collapseSlidePanel(list);
        int target = visibleBottom + 24;
        int cur = list.getHeight();
        if (cur <= target + 32) return;
        if (sSaojieListHeight < 0) sSaojieListHeight = cur;
        ViewGroup.LayoutParams lp = list.getLayoutParams();
        if (lp == null || lp.height == target) return;
        lp.height = target;
        list.setLayoutParams(lp);
        list.requestLayout();
        if (sSaojieHiddenLog < 10) {
            sSaojieHiddenLog++;
            note("ENTRY_CLEANER saojie list collapsed " + cur + " -> " + target
                    + " hidden=" + hiddenCards);
        }
    }

    /**
     * Clip only the white bottom-sheet backdrop (BottomFormPanelDrawable) to
     * its resting visible height. Never change the panel's layout params or
     * translation, so the native slide/snap gesture remains untouched.
     */
    private static void collapseSlidePanel(ViewGroup list) {
        ViewParent p = list.getParent();
        View panel = null;
        for (int i = 0; i < 24 && p instanceof View; i++, p = p.getParent()) {
            View pv = (View) p;
            if (pv.getBackground() != null
                    && "RoundRectRelativeLayout".equals(pv.getClass().getSimpleName())) {
                panel = pv;
                break;
            }
        }
        if (panel == null) return;
        CollapseEntry pe = null;
        for (int i = 0; i < sCollapseBackup.size(); i++) {
            if (sCollapseBackup.get(i).view.get() == panel) {
                pe = sCollapseBackup.get(i);
                break;
            }
        }
        if (pe == null) {
            pe = new CollapseEntry(panel);
            sCollapseBackup.add(pe);
        }
        if (pe.background == null || pe.height <= 0) return;
        if (panel.getBackground() instanceof android.graphics.drawable.ClipDrawable) return;
        int rootH = panel.getRootView().getHeight();
        // Resting visible sheet height is ~42% of the display (1131/2670).
        // A fixed ratio avoids depending on the panel's animation phase when
        // the first collapse pass runs during launch.
        int clipH = Math.max(400, Math.min(pe.height, rootH * 42 / 100));
        android.graphics.drawable.ClipDrawable clip =
                new android.graphics.drawable.ClipDrawable(pe.background,
                        android.view.Gravity.TOP,
                        android.graphics.drawable.ClipDrawable.VERTICAL);
        clip.setLevel(10000 * clipH / pe.height);
        panel.setBackground(clip);
    }

    /** Right-side floating badge (widget_lottie inside map_widget_container). */
    private static void hideLottieWidget(View v, View root, int rw, int rh) {
        try {
            if (v.getVisibility() == View.GONE && isHiddenByUs(v)) return;
            if (v instanceof ImageView && v.getId() != View.NO_ID) {
                String idName = "";
                try {
                    idName = v.getResources().getResourceEntryName(v.getId());
                } catch (Throwable ignored) {}
                if (idName != null && idName.indexOf("widget_lottie") >= 0) {
                    View target = smallAncestor(v, root, rw, rh);
                    if (target != null && target != v) {
                        // Only a full-bleed lottie is the 扫街榜 floating badge;
                        // the 图层入口 / 更多 buttons use inset icons inside
                        // the same top capsule and must stay visible.
                        int tw = target.getWidth();
                        int th = target.getHeight();
                        int iw = v.getWidth();
                        int ih = v.getHeight();
                        if (tw > 0 && th > 0 && iw * 100 >= tw * 93
                                && ih * 100 >= th * 93) {
                            hideSaojieView(target, "lottie-full");
                        }
                    }
                }
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    hideLottieWidget(g.getChildAt(i), root, rw, rh);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static View smallAncestor(View leaf, View root, int rw, int rh) {
        View cur = leaf;
        View best = null;
        for (int i = 0; i < 10; i++) {
            ViewParent p = cur.getParent();
            if (!(p instanceof ViewGroup) || p == root || p == null) break;
            ViewGroup pg = (ViewGroup) p;
            String cn = pg.getClass().getName();
            if (cn.indexOf("ListView") >= 0 || cn.indexOf("RecyclerView") >= 0
                    || pg instanceof android.widget.AbsListView) break;
            if (pg.getWidth() >= rw * 35 / 100 || pg.getHeight() >= rh * 3 / 10) break;
            cur = pg;
            // Only the small badge cell itself may be hidden - never the whole
            // right-side widget column (更多 + 图层 entries live next to it).
            if (cur.getWidth() <= rw / 5 && cur.getHeight() <= rh / 10) best = cur;
        }
        return best;
    }

    /**
     * 扫街榜 feed cards are AjxAbsoluteLayout roots (w ~= 546 on a 1200px
     * display, h ~= 690-843) whose AJX Html/Label text carries a rank title
     * ending in "榜" (热门游玩榜 / 大肉面榜 / 砂锅榜 / 拍照出片榜) or the fixed
     * nearby-shops header "发现附近好店". Their "扫街榜" badge is a baked image,
     * so JSON/text-layer checks alone miss them. Other feed cards (e.g.
     * "问问 AI，发掘更多好去处") do not match the title predicate.
     */
    private static void scanSaojieCards(View v, View root, int rw, int rh) {
        try {
            if (v == null || isHiddenByUs(v)) return;
            String cn = v.getClass().getName();
            if (cn.indexOf(".Ajx") >= 0 && cardGeometry(v)) {
                String title = findSaojieCardTitle(v, 0);
                if (title != null) hideSaojieView(v, title);
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    scanSaojieCards(g.getChildAt(i), root, rw, rh);
                }
            }
        } catch (Throwable ignored) {}
    }

    /** Home feed card geometry: 546 px wide on a 1200 px display, 690-843 tall. */
    private static boolean cardGeometry(View v) {
        android.content.res.Resources res = v.getResources();
        if (res == null) return false;
        android.util.DisplayMetrics dm = res.getDisplayMetrics();
        int rw = dm.widthPixels;
        int rh = dm.heightPixels;
        if (rw <= 0 || rh <= 0) return false;
        int w = v.getWidth();
        int h = v.getHeight();
        return w >= rw * 40 / 100 && w <= rw * 55 / 100
                && h >= 500 && h <= rh * 45 / 100;
    }

    /** Only direct children of the home AJX feed list (AjxList2). */
    private static boolean inFeedList(View v) {
        ViewParent p = v.getParent();
        if (!(p instanceof View)) return false;
        String cn = p.getClass().getSimpleName();
        return cn.endsWith("AjxList2") || "PullToRefreshList".equals(cn);
    }

    private static String findSaojieCardTitle(View v, int depth) {
        if (v == null || depth > 10) return null;
        CharSequence cs = viewText(v);
        if (cs != null) {
            String s = cs.toString().trim();
            if (isSaojieCardTitle(s)) return s;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                String found = findSaojieCardTitle(g.getChildAt(i), depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean isSaojieCardTitle(String s) {
        if (s == null || s.length() == 0 || s.length() > 24) return false;
        if (s.indexOf("扫街") >= 0 || s.indexOf("拍照出片") >= 0
                || "发现附近好店".equals(s)
                || (s.endsWith("榜") && s.indexOf("排行") < 0)) {
            return true;
        }
        // Home AI suggestion card ("问问 AI，发掘更多好去处") belongs to the
        // same feed block and must be removed together with 扫街榜 cards.
        if (s.indexOf("问问") >= 0
                && (s.indexOf("AI") >= 0 || s.indexOf("Ai") >= 0 || s.indexOf("ai") >= 0)) {
            return true;
        }
        // The home weather card took over the 扫街榜 feed slot; its large
        // temperature label ("3°") identifies it without touching any other card.
        return isWeatherTempText(s);
    }

    static boolean isWeatherTempText(String s) {
        if (s == null || s.length() < 2 || s.length() > 4
                || s.charAt(s.length() - 1) != '°') return false;
        for (int i = 0; i < s.length() - 1; i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    /** Text-tagged cards / grid entries: 拍照出片榜 / 高德扫街榜. */
    private static void scanSaojieText(View v, View root, int rw, int rh) {
        try {
            if (isHiddenByUs(v)) return;
            if (!(v instanceof ViewGroup)) {
                CharSequence cs = viewText(v);
                if (cs != null) {
                    String s = cs.toString();
                    if (s.indexOf("扫街") >= 0 || s.indexOf("拍照出片") >= 0) {
                        View target = cardAncestor(v, root, rw, rh);
                        if (target != null) {
                            hideSaojieView(target, s);
                            return;
                        }
                    }
                }
                return;
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                scanSaojieText(g.getChildAt(i), root, rw, rh);
            }
        } catch (Throwable ignored) {}
    }

    private static View cardAncestor(View leaf, View root, int rw, int rh) {
        View cur = leaf;
        for (int i = 0; i < 12; i++) {
            ViewParent p = cur.getParent();
            if (!(p instanceof ViewGroup) || p == root) break;
            ViewGroup pg = (ViewGroup) p;
            String cn = pg.getClass().getName();
            if (cn.indexOf("RecyclerView") >= 0
                    || pg instanceof android.widget.AbsListView) break;
            if (pg.getWidth() >= rw * 85 / 100 || pg.getHeight() >= rh * 6 / 10) break;
            cur = pg;
        }
        if (cur == leaf) return leaf;
        if (cur.getWidth() > rw * 8 / 10 || cur.getHeight() > rh * 7 / 10) return null;
        return cur;
    }

    private static CharSequence viewText(View v) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) return t;
        }
        CharSequence d = v.getContentDescription();
        if (d != null && d.length() > 0) return d;
        if (v instanceof TextView) return null;
        String cn = v.getClass().getName();
        if (cn.startsWith("android.widget.") || cn.startsWith("android.view.")) return null;
        try {
            Method m = v.getClass().getMethod("getText");
            Object r = m.invoke(v);
            if (r instanceof CharSequence && ((CharSequence) r).length() > 0) {
                return (CharSequence) r;
            }
        } catch (Throwable ignored) {}
        // AJX Html/Label views keep their rendered string in mText rather than
        // exposing getText() or accessibility text for every subclass.
        try {
            Class<?> c = v.getClass();
            for (int i = 0; i < 5 && c != null && c != Object.class; i++, c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField("mText");
                    f.setAccessible(true);
                    Object r = f.get(v);
                    if (r instanceof CharSequence && ((CharSequence) r).length() > 0) {
                        return (CharSequence) r;
                    }
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean isPlaceholder(View v) {
        for (int i = sPlaceholderHidden.size() - 1; i >= 0; i--) {
            WeakReference<View> r = sPlaceholderHidden.get(i);
            View x = r.get();
            if (x == null) {
                sPlaceholderHidden.remove(i);
            } else if (x == v) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHiddenByUs(View v) {
        for (int i = sSaojieHidden.size() - 1; i >= 0; i--) {
            WeakReference<View> r = sSaojieHidden.get(i);
            View x = r.get();
            if (x == null) {
                sSaojieHidden.remove(i);
            } else if (x == v) {
                return true;
            }
        }
        return false;
    }

    private static void hideSaojieView(View v, String why) {
        if (v == null || isHiddenByUs(v)) return;
        if (v.getVisibility() != View.GONE) {
            v.setVisibility(View.GONE);
            sSaojieHidden.add(new WeakReference<View>(v));
            if (sSaojieHiddenLog < 10) {
                sSaojieHiddenLog++;
                note("ENTRY_CLEANER saojie hidden class=" + v.getClass().getSimpleName()
                        + " w=" + v.getWidth() + " h=" + v.getHeight() + " why=" + why);
            }
            ViewParent pp = v.getParent();
            if (pp instanceof View) ((View) pp).requestLayout();
            ViewParent gp = v.getParent();
            if (gp instanceof ViewGroup
                    && ((ViewGroup) gp).getClass().getSimpleName().endsWith("AjxList2")) {
                sSaojieList = new WeakReference<ViewGroup>((ViewGroup) gp);
            }
        }
    }

    private static void restoreSaojie() {
        for (int i = sPlaceholderHidden.size() - 1; i >= 0; i--) {
            View p = sPlaceholderHidden.get(i).get();
            if (p != null && p.getVisibility() == View.GONE) p.setVisibility(View.VISIBLE);
        }
        sPlaceholderHidden.clear();
        if (sSaojieHidden.isEmpty()) return;
        for (int i = sSaojieHidden.size() - 1; i >= 0; i--) {
            View x = sSaojieHidden.get(i).get();
            if (x != null && x.getVisibility() == View.GONE) {
                x.setVisibility(View.VISIBLE);
            }
        }
        sSaojieHidden.clear();
        ViewGroup list = sSaojieList == null ? null : sSaojieList.get();
        if (list != null && sSaojieListHeight > 0) {
            ViewGroup.LayoutParams lp = list.getLayoutParams();
            if (lp != null) {
                lp.height = sSaojieListHeight;
                list.setLayoutParams(lp);
                list.requestLayout();
            }
        }
        for (int i = 0; i < sCollapseBackup.size(); i++) {
            CollapseEntry e = sCollapseBackup.get(i);
            View pv = e.view.get();
            if (pv != null && pv.getLayoutParams() != null) {
                pv.getLayoutParams().height = e.lpHeight;
                pv.setBackground(e.background);
                pv.requestLayout();
            }
        }
        sCollapseBackup.clear();
        sSaojieListHeight = -1;
        note("ENTRY_CLEANER saojie restored");
    }

    private static View findExploreLabelView(View v) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && "探索".equals(t.toString().trim())) return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findExploreLabelView(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasExploreLabel(View v) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && "探索".equals(t.toString().trim())) return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasExploreLabel(g.getChildAt(i))) return true;
            }
        }
        return false;
    }

    /** True when the Activity's decor currently hosts the home page subtree. */
    private static boolean hasHomeDecor(Activity a) {
        try {
            if (a == null || a.isFinishing() || a.getWindow() == null) return false;
            View decor = a.getWindow().getDecorView();
            return decor != null && findHomeRoot(decor) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isInViewTree(View v, View root) {
        ViewParent p = v == null ? null : v.getParent();
        for (int i = 0; i < 40 && p instanceof View; i++, p = p.getParent()) {
            if (p == root) return true;
        }
        return false;
    }

    /** Fallback: resolve the resumed Activity from ActivityThread.mActivities. */
    private static Activity currentActivity() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thr = at.getMethod("currentActivityThread").invoke(null);
            Field f = at.getDeclaredField("mActivities");
            f.setAccessible(true);
            Map<?, ?> acts = (Map<?, ?>) f.get(thr);
            if (acts == null) return null;
            for (Object rec : acts.values()) {
                Field af = rec.getClass().getDeclaredField("activity");
                af.setAccessible(true);
                Activity a = (Activity) af.get(rec);
                if (a != null && !a.isFinishing()) return a;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void note(String msg) {
        try {
            XposedBridge.log("AmapSkinLab: " + msg);
        } catch (Throwable ignored) {
        }
    }

    /** Alimama splash channel: block sendSplashScreen while enabled. */
    static final class SplashAlimamaHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam p) {
            try {
                if (!killSplashAlimama()) return;
                if (p.method instanceof Method
                        && ((Method) p.method).getReturnType() != Void.TYPE) {
                    return;
                }
                p.setResult(null);
                if (sAlimamaLog < 8) {
                    sAlimamaLog++;
                    note("SPLASH_ALIMAMA blocked sendSplashScreen");
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** Search bar hotword guard: replace hotword text with the default hint
     *  and short-circuit requestPreSetWord while kill_promo_cards is on. */
    static final class PromoHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam p) {
            try {
                if (!killPromoCards()) return;
                if (!(p.method instanceof Method)) return;
                Method m = (Method) p.method;
                String name = m.getName();
                if ("requestPreSetWord".equals(name)) {
                    if (m.getReturnType() == Void.TYPE) p.setResult(null);
                    if (sPromoLog < 8) {
                        sPromoLog++;
                        note("PROMO_CARDS blocked requestPreSetWord");
                    }
                    return;
                }
                if (p.args == null || p.args.length < 1 || !(p.args[0] instanceof String)) {
                    return;
                }
                String s = (String) p.args[0];
                if (s.length() > 0 && !DEFAULT_SEARCH_HINT.equals(s)) {
                    p.args[0] = DEFAULT_SEARCH_HINT;
                }
                hideHotWordIcons(p.thisObject);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void hideHotWordIcons(Object bar) {
        if (bar == null) return;
        try {
            Class<?> c = bar.getClass();
            for (int i = 0; i < 6 && c != null && c != Object.class; i++, c = c.getSuperclass()) {
                Field[] fs = c.getDeclaredFields();
                for (int k = 0; k < fs.length; k++) {
                    String n = fs[k].getName();
                    if (!"mHotWordIconImg".equals(n) && !"mRightHotWordIconImg".equals(n)) {
                        continue;
                    }
                    try {
                        fs[k].setAccessible(true);
                        Object o = fs[k].get(bar);
                        if (o instanceof View && ((View) o).getVisibility() != View.GONE) {
                            ((View) o).setVisibility(View.GONE);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
