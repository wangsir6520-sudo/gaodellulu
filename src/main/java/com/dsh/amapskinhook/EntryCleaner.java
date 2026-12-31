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
    private static boolean sKillToolRent = true;
    private static boolean sKillToolTrain = true;
    private static boolean sKillToolScenic = true;
    private static boolean sKillToolShop = true;
    private static boolean sKillToolTravel = true;
    private static boolean sKillTabVoice = true;
    private static boolean sKillTabTaxi = true;
    private static boolean sKillTalentCards = true;
    private static boolean sKillGuessCards = true;
    private static boolean sKillBlankSpace = true;
    private static boolean sKillActivityCards = true;
    private static boolean sKillMineOrders = true;
    private static boolean sKillMineLulu = true;
    private static boolean sFixHomeSearch = true;
    private static boolean sHomeDragLogged;
    private static boolean sHomeLiveClip;
    private static int sHomeFixLog;
    private static int sHomeStatePinLog;
    private static Object sPanelPinned;
    private static WeakReference<View> sHomeDockView;
    private static WeakReference<View> sHomeClipBgView;
    private static android.graphics.drawable.Drawable sHomeClipBgOrig;
    private static final List<WeakReference<View>> sHomeRowHidden =
            new ArrayList<WeakReference<View>>();
    private static final List<WeakReference<View>> sHomeClipped =
            new ArrayList<WeakReference<View>>();
    private static final java.util.WeakHashMap<View, Float> sHomeShift =
            new java.util.WeakHashMap<View, Float>();
    private static int sFeedListLog;
    // Perf guards (2.0.12-beta): structural signature + idle backoff and
    // per-list throttles keep steady-state main-thread cost near zero.
    private static int sSigNodes, sSigKids, sSigVis;
    private static long sLastStructSig = -1L;
    private static int sAgileLeft;
    private static long sLastMineScanAt, sLastMineReflowAt, sLastCompactAt;
    private static WeakReference<View> sLastMineList, sLastMineReflowList, sLastCompactList;
    private static final String DEFAULT_SEARCH_HINT = "查找地点、公交、地铁";
    private static int sAlimamaLog;
    private static int sPromoLog;
    private static int sToolsHiddenLog;
    private static final StringBuilder sPruneNames = new StringBuilder();
    private static final List<WeakReference<View>> sToolsHidden =
            new ArrayList<WeakReference<View>>();
    private static final java.util.WeakHashMap<View, int[]> sToolSlots =
            new java.util.WeakHashMap<View, int[]>();
    private static final java.util.WeakHashMap<View, String> sToolHiddenText =
            new java.util.WeakHashMap<View, String>();
    private static final java.util.WeakHashMap<View, WeakReference<View>> sToolHiddenLabel =
            new java.util.WeakHashMap<View, WeakReference<View>>();
    private static final List<WeakReference<View>> sFeedHidden =
            new ArrayList<WeakReference<View>>();
    private static final java.util.WeakHashMap<View, Integer> sFeedHeight =
            new java.util.WeakHashMap<View, Integer>();
    private static final java.util.WeakHashMap<ViewGroup, Integer> sFeedListH =
            new java.util.WeakHashMap<ViewGroup, Integer>();
    private static final java.util.Map<String, WeakReference<View>> sHiddenTabs =
            new java.util.HashMap<String, WeakReference<View>>();
    private static int sFeedHiddenLog;
    private static WeakReference<View> sBlankPanel;
    private static android.graphics.drawable.Drawable sBlankPanelBg;
    private static int sTabHiddenLog;
    private static boolean sLoaded;
    private static boolean sInstalled;
    private static long sLastRefresh;
    private static int sRefreshLogCount;
    private static int sSaojieRemoved;
    private static int sTicks;
    private static Activity sLastActivity;
    private static final List<WeakReference<Activity>> sSeenActs =
            new ArrayList<WeakReference<Activity>>();
    private static int sResumeLog;
    private static Handler sMainHandler;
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
        // Block 扫街榜 feed cards before their first draw. AjxAbsoluteLayout
        // skips draw()/onDraw() on the ViewGroup willNotDraw fast path, so
        // onLayout is the last hook before the card is painted. Geometry +
        // home-subtree identifies the cards the moment layout assigns their
        // final size, and setting GONE there keeps the frame from ever
        // containing them (no flash on cold start).
        try {
            Class<?> abs = XposedHelpers.findClass(
                    "com.autonavi.minimap.ajx3.widget.view.AjxAbsoluteLayout", cl);
            XposedBridge.hookAllMethods(abs, "onLayout", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (isNavigatingFast()) return;
                        View v = (View) p.thisObject;
                        if (cardGeometry(v) && killSaojie() && isHomeSubtree(v)) {
                            String title = findSaojieCardTitle(v, 0);
                            hideSaojieView(v, title != null ? title : "prebind-layout");
                            p.setResult(null);
                            return;
                        }
                        if (isHomeSubtree(v)) return;
                        boolean cards = killGuessCards() || killTalentCards()
                                || killActivityCards() || killMineOrders() || killMineLuluPromo();
                        if (!cards) return;
                        ViewGroup mine = ajxListAncestor(v);
                        if (mine == null) return;
                        long now = android.os.SystemClock.uptimeMillis();
                        WeakReference<View> lr = sLastMineList;
                        if (!(lr != null && lr.get() == mine
                                && now - sLastMineScanAt < 400)) {
                            sLastMineScanAt = now;
                            sLastMineList = new WeakReference<>(mine);
                            scanPromoList(mine);
                        }
                        if (isFeedHidden(v)) p.setResult(null);
                    } catch (Throwable ignored) {
                    }
                }
            });
            note("ENTRY_CLEANER card onLayout hook installed");
        } catch (Throwable t) {
            note("ENTRY_CLEANER_AJXABS_ERROR " + t);
        }
        try {
            Class<?> listCls = XposedHelpers.findClass(
                    "com.autonavi.minimap.ajx3.widget.view.list.AjxList2", cl);
            XposedBridge.hookAllMethods(listCls, "onLayout", new AjxList2LayoutHook());
            note("ENTRY_CLEANER AjxList2 onLayout hook installed");
        } catch (Throwable t) {
            note("ENTRY_CLEANER AjxList2 hook miss " + t);
        }
        try {
            Class<?> sl = XposedHelpers.findClass(
                    "com.autonavi.bundle.uitemplate.container.internal.SlidableLayout", cl);
            XposedBridge.hookAllMethods(sl, "onInterceptTouchEvent", new HomeTouchBlockHook());
            XposedBridge.hookAllMethods(sl, "onTouchEvent", new HomeTouchBlockHook());
            Object pinned = null;
            try {
                Class<?> ps = XposedHelpers.findClass(
                        "com.autonavi.bundle.uitemplate.container.internal.SlidableLayout$PanelState", cl);
                pinned = ps.getMethod("valueOf", String.class).invoke(null, "ANCHORED");
            } catch (Throwable ignored) {
            }
            if (pinned != null) {
                sPanelPinned = pinned;
                XposedBridge.hookAllMethods(sl, "setPanelState", new HomeStatePinHook());
            }
            note("HOME_FIX slidable hooks installed anchored=" + (pinned != null));
        } catch (Throwable t) {
            note("HOME_FIX slidable hook miss " + t);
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
                        pokeDecorSync();
                    } catch (Throwable ignored) {}
                }
            });
            any = true;
        } catch (Throwable ignored) {
            // Main Activity may not be loaded yet; ActivityThread fallback covers it.
        }
        try {
            Class<?> instCls = Class.forName("android.app.Instrumentation");
            XposedBridge.hookAllMethods(instCls, "callActivityOnResume", new ResumeHook());
            note("ENTRY_CLEANER resume hook installed");
        } catch (Throwable t) {
            note("ENTRY_CLEANER resume hook miss " + t);
        }
        installSplashHardening(cl);
        installPromoHooks(cl);
        try {
            XposedBridge.hookAllMethods(View.class, "setVisibility", new ViewVisibilityHook());
            note("TOOLS_GRID visibility guard installed");
        } catch (Throwable t) {
            note("TOOLS_GRID visibility guard miss " + t);
        }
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
        try {
            Class<?> label = XposedHelpers.findClass(
                    "com.autonavi.bundle.amaphome.lite.quickservice.toolbox.Label", cl);
            XposedBridge.hookAllMethods(label, "setText", new ToolLabelHook());
            note("TOOLS_GRID label hook installed");
        } catch (Throwable t) {
            note("TOOLS_GRID label hook miss " + t);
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
                sKillToolRent = readBool(text, "kill_tool_rent", true);
                sKillToolTrain = readBool(text, "kill_tool_train", true);
                sKillToolScenic = readBool(text, "kill_tool_scenic", true);
                sKillToolShop = readBool(text, "kill_tool_shop", true);
                sKillToolTravel = readBool(text, "kill_tool_travel", true);
                sKillTabVoice = readBool(text, "kill_tab_voice", true);
                sKillTabTaxi = readBool(text, "kill_tab_taxi", true);
                sKillTalentCards = readBool(text, "kill_talent_cards", true);
                sKillGuessCards = readBool(text, "kill_feed", true);
                sKillBlankSpace = readBool(text, "kill_blank_space", true);
                sKillActivityCards = readBool(text, "kill_activity_cards", true);
                sKillMineOrders = readBool(text, "kill_mine_orders", true);
                sKillMineLulu = readBool(text, "kill_mine_lulu_promo", true);
                sFixHomeSearch = readBool(text, "fix_home_search", true);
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
                sKillToolRent = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_tool_rent", true);
                sKillToolTrain = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_tool_train", true);
                sKillToolScenic = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_tool_scenic", true);
                sKillToolShop = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_tool_shop", true);
                sKillToolTravel = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_tool_travel", true);
                sKillTabVoice = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_tab_voice", true);
                sKillTabTaxi = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_tab_taxi", true);
                sKillTalentCards = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_talent_cards", true);
                sKillGuessCards = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_feed", true);
                sKillBlankSpace = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_blank_space", true);
                sKillActivityCards = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_activity_cards", true);
                sKillMineOrders = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_mine_orders", true);
                sKillMineLulu = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "kill_mine_lulu_promo", true);
                sFixHomeSearch = (Boolean) xsp.getMethod("getBoolean", String.class, boolean.class)
                        .invoke(inst, "fix_home_search", true);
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
            sKillToolRent = readBool(xml, "kill_tool_rent", true);
            sKillToolTrain = readBool(xml, "kill_tool_train", true);
            sKillToolScenic = readBool(xml, "kill_tool_scenic", true);
            sKillToolShop = readBool(xml, "kill_tool_shop", true);
            sKillToolTravel = readBool(xml, "kill_tool_travel", true);
            sKillTabVoice = readBool(xml, "kill_tab_voice", true);
            sKillTabTaxi = readBool(xml, "kill_tab_taxi", true);
            sKillTalentCards = readBool(xml, "kill_talent_cards", true);
            sKillGuessCards = readBool(xml, "kill_feed", true);
            sKillBlankSpace = readBool(xml, "kill_blank_space", true);
            sKillActivityCards = readBool(xml, "kill_activity_cards", true);
            sKillMineOrders = readBool(xml, "kill_mine_orders", true);
            sKillMineLulu = readBool(xml, "kill_mine_lulu_promo", true);
            sFixHomeSearch = readBool(xml, "fix_home_search", true);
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

    public static boolean killToolRent() {
        refresh();
        return sKillToolRent;
    }

    public static boolean killToolTrain() {
        refresh();
        return sKillToolTrain;
    }

    public static boolean killToolScenic() {
        refresh();
        return sKillToolScenic;
    }

    public static boolean killToolShop() {
        refresh();
        return sKillToolShop;
    }

    public static boolean killToolTravel() {
        refresh();
        return sKillToolTravel;
    }

    /** True when any tool-grid filter (promo set or a single tool) is enabled. */
    public static boolean anyToolFilter() {
        refresh();
        return sKillToolsGrid || sKillToolRent || sKillToolTrain
                || sKillToolScenic || sKillToolShop || sKillToolTravel;
    }

    public static boolean killTabVoice() {
        refresh();
        return sKillTabVoice;
    }

    public static boolean killTabTaxi() {
        refresh();
        return sKillTabTaxi;
    }

    public static boolean killTalentCards() {
        refresh();
        return sKillTalentCards;
    }

    public static boolean killGuessCards() {
        refresh();
        return sKillGuessCards;
    }

    public static boolean killBlankSpace() {
        refresh();
        return sKillBlankSpace;
    }

    public static boolean killActivityCards() {
        refresh();
        return sKillActivityCards;
    }

    public static boolean killMineOrders() {
        refresh();
        return sKillMineOrders;
    }

    public static boolean killMineLuluPromo() {
        refresh();
        return sKillMineLulu;
    }

    public static boolean fixHomeSearch() {
        refresh();
        return sFixHomeSearch;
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
        if (anyToolFilter() && s.indexOf("toolsRecommend") >= 0) return true;
        if (sKillGuessCards && s.indexOf("猜你喜欢") >= 0) return true;
        if (sKillTalentCards && (s.indexOf("达人任务") >= 0
                || s.indexOf("去达人") >= 0 || s.indexOf("达人中心") >= 0)) {
            return true;
        }
        return false;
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
            boolean tools = anyToolFilter();
            boolean guess = killGuessCards();
            boolean talent = killTalentCards();
            if (!saojie && !explore && !promo && !tools && !guess && !talent) return null;
            if (!interesting(body)) return null;
            Object root = (c0 == '[') ? new JSONArray(body) : new JSONObject(body);
            int n = walk(root, saojie, explore, promo, tools, guess, talent);
            if (n == 0) return null;
            String out = root.toString();
            if (out.equals(body)) return null;
            if (saojie) sSaojieRemoved += n;
            if (sSaojieRemoved <= 12) note("ENTRY_CLEANER pruned n=" + n + " len=" + out.length());
            if ((promo || tools || guess || talent) && sPromoLog < 12) {
                sPromoLog++;
                note("PROMO_CARDS pruned n=" + n + " promo=" + promo + " tools=" + tools
                        + " guess=" + guess + " talent=" + talent
                        + " removed=" + sPruneNames);
            }
            sPruneNames.setLength(0);
            return out;
        } catch (Throwable t) {
            note("ENTRY_CLEANER_ERROR " + t);
            return null;
        }
    }

    private static int walk(Object o, boolean saojie, boolean explore,
                            boolean promo, boolean tools, boolean guess, boolean talent) {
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
                if ((guess || talent) && item instanceof JSONObject
                        && isPromoCardItem((JSONObject) item, guess, talent)) {
                    if (sPruneNames.length() < 200) {
                        sPruneNames.append("F:").append(((JSONObject) item)
                                .optString("name", "card")).append(' ');
                    }
                    a.remove(i);
                    n++;
                    continue;
                }
                n += walk(item, saojie, explore, promo, tools, guess, talent);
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
                n += walk(v, saojie, explore, promo, tools, guess, talent);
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
                Object nm = ((JSONObject) item).opt("cardName");
                if (nm == null) nm = ((JSONObject) item).opt("name");
                if (sPruneNames.length() < 200) sPruneNames.append("C:").append(nm).append(' ');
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

    /** Feed promo card object: 猜你喜欢 / 达人任务 cards. Card-shaped only so a
     *  big nested page payload containing the word is never dropped whole. */
    private static boolean isPromoCardItem(JSONObject j, boolean guess, boolean talent) {
        if (!(j.has("cardName") || j.has("card_name") || j.has("bizName")
                || j.has("biz_name") || j.has("dataKey") || j.has("data_key")
                || j.has("dataType") || j.has("data_type") || j.has("cardId")
                || j.has("card_id") || j.has("schema") || j.has("template"))) {
            return false;
        }
        if (j.has("lineList") || j.has("dataList") || j.has("children")) return false;
        String all = j.toString();
        if (all.length() > 6000) return false;
        if (guess && all.indexOf("猜你喜欢") >= 0) return true;
        if (talent && (all.indexOf("达人任务") >= 0 || all.indexOf("去达人") >= 0
                || all.indexOf("达人中心") >= 0)) return true;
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
                    Object nm = ((JSONObject) item).opt("name");
                    if (sPruneNames.length() < 200) sPruneNames.append("T:").append(nm).append(' ');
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
        boolean target = (killToolsGrid() && (name.indexOf("更多工具") >= 0
                || "更多".equals(name)
                || name.indexOf("扫街") >= 0
                || name.indexOf("秒送") >= 0
                || name.indexOf("订酒店") >= 0
                || name.indexOf("高德出行节") >= 0
                || name.indexOf("超划算") >= 0 || name.indexOf("代驾") >= 0))
                || (killToolRent() && name.indexOf("租车") >= 0)
                || (killToolTrain() && name.indexOf("火车票") >= 0)
                || (killToolScenic() && name.indexOf("景点游玩") >= 0)
                || (killToolShop() && name.indexOf("我的店铺") >= 0)
                || (killToolTravel() && name.indexOf("旅游度假") >= 0);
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
            sMainHandler.postDelayed(sDecorTick, delay);
        } catch (Throwable ignored) {
        }
    }

    /** One-shot decor sync without spawning another self-perpetuating loop:
     *  resume hooks used to call postDecorSync(120), which forked a second
     *  scan chain every resume and doubled the steady-state main-thread
     *  cost. Poking instead re-arms the fast cadence and runs one sync. */
    private static void pokeDecorSync() {
        try {
            sAgileLeft = 6;
            if (sMainHandler == null) sMainHandler = new Handler(Looper.getMainLooper());
            sMainHandler.postDelayed(new PokeTick(), 120);
        } catch (Throwable ignored) {
        }
    }

    private static final class PokeTick implements Runnable {
        @Override
        public void run() {
            try {
                if (isNavigating()) return;
                if (sLastActivity != null) {
                    syncExploreDecor(sLastActivity);
                    syncSaojieDecor(sLastActivity);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** Cheap structural signature of the whole decor tree: node count,
     *  summed child counts and visibility bits. Detects any structural
     *  change (new feed card, loaded AJX children, our own hides) at a
     *  fraction of the full scan cost, which lets idle home pages back
     *  the deep scans off from 2 s to 8 s. */
    private static void structSig(View v) {
        if (v == null) return;
        sSigNodes++;
        sSigVis += v.getVisibility();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            sSigKids += n;
            for (int i = 0; i < n; i++) structSig(g.getChildAt(i));
        }
    }

    private static final class DecorTick implements Runnable {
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
                if (!hasHomeDecor(sLastActivity) || !isHomeShown(sLastActivity)) {
                    Activity fresh = pickHomeActivity();
                    if (fresh != null && fresh != sLastActivity && hasHomeDecor(fresh)) {
                        sLastActivity = fresh;
                        note("ENTRY_CLEANER act switch -> " + fresh.getClass().getName());
                    }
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
                long sig = 0;
                if (sLastActivity != null) {
                    View dv = sLastActivity.getWindow() != null
                            ? sLastActivity.getWindow().getDecorView() : null;
                    if (dv != null) {
                        sSigNodes = 0;
                        sSigKids = 0;
                        sSigVis = 0;
                        structSig(dv);
                        sig = (sSigNodes * 1000003L) ^ (sSigKids * 31L) ^ sSigVis;
                        if (sig != sLastStructSig) {
                            sLastStructSig = sig;
                            sAgileLeft = 6;
                        }
                    }
                }
                boolean full = sTicks < 20 || sAgileLeft > 0;
                if (full) {
                    if (sAgileLeft > 0) sAgileLeft--;
                    if (sLastActivity != null) {
                        syncExploreDecor(sLastActivity);
                        syncSaojieDecor(sLastActivity);
                    }
                }
                postDecorSync(sTicks < 20 ? 80 : (full ? 2000 : 8000));
            } catch (Throwable ignored) {
            }
        }
    }

    private static final Runnable sDecorTick = new DecorTick();

    /** Hide or restore the bottom 探索 tab item without destroying its view. */
    private static final String[][] TAB_TARGETS = {
        {"explore", "探索"},
        {"tab_voice", "长按说话"},
        {"tab_taxi", "打车"}
    };

    private static boolean tabTargetOn(String key) {
        if ("explore".equals(key)) return killExplore();
        if ("tab_voice".equals(key)) return killTabVoice();
        if ("tab_taxi".equals(key)) return killTabTaxi();
        return false;
    }

    /** Hide/restore bottom navigation tabs (探索 / 长按说话 / 打车). */
    private static void syncExploreDecor(Activity a) {
        try {
            View decor = a.getWindow().getDecorView();
            if (decor == null) return;
            boolean anyOn = killExplore() || killTabVoice() || killTabTaxi();
            if (!anyOn) {
                restoreAllTabs();
                return;
            }
            if (!isHomeFront(decor)) return;
            for (int i = 0; i < TAB_TARGETS.length; i++) {
                String key = TAB_TARGETS[i][0];
                String text = TAB_TARGETS[i][1];
                if (!tabTargetOn(key)) {
                    restoreTab(key);
                    continue;
                }
                WeakReference<View> ref = sHiddenTabs.get(key);
                View item = ref == null ? null : ref.get();
                if (item != null && isInViewTree(item, decor)
                        && item.getVisibility() == View.GONE) {
                    continue;
                }
                View label = findTabLabel(decor, a, text);
                if (label == null) continue;
                View tab = tabItemOf(label, decor);
                if (tab == null) continue;
                if (tab.getVisibility() != View.GONE) {
                    tab.setVisibility(View.GONE);
                    sHiddenTabs.put(key, new WeakReference<View>(tab));
                    if (sTabHiddenLog < 12) {
                        sTabHiddenLog++;
                        note("ENTRY_CLEANER tab hidden " + text + " cls="
                                + tab.getClass().getSimpleName());
                    }
                    ViewParent parent = tab.getParent();
                    if (parent instanceof View) ((View) parent).requestLayout();
                }
            }
        } catch (Throwable t) {
            note("ENTRY_CLEANER_DECOR_ERROR " + t);
        }
    }

    private static void restoreAllTabs() {
        if (sHiddenTabs.isEmpty()) return;
        java.util.List<String> keys = new ArrayList<String>(sHiddenTabs.keySet());
        for (int i = 0; i < keys.size(); i++) restoreTab(keys.get(i));
    }

    private static void restoreTab(String key) {
        WeakReference<View> r = sHiddenTabs.remove(key);
        View old = r == null ? null : r.get();
        if (old != null && old.getVisibility() == View.GONE) {
            old.setVisibility(View.VISIBLE);
            ViewParent p = old.getParent();
            if (p instanceof View) ((View) p).requestLayout();
        }
    }

    private static View findTabLabel(View v, Activity a, String text) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && text.equals(t.toString().trim())
                    && isBottomTabLabel((TextView) v, a)) {
                return v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findTabLabel(g.getChildAt(i), a, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** A bottom-bar tab label: resource id tab_name_v2 or inside LiteTabBar. */
    private static boolean isBottomTabLabel(TextView t, Activity a) {
        try {
            int id = t.getId();
            if (id != View.NO_ID && a != null) {
                String nm = a.getResources().getResourceEntryName(id);
                if ("tab_name_v2".equals(nm)) return true;
            }
        } catch (Throwable ignored) {
        }
        ViewParent p = t.getParent();
        for (int i = 0; i < 8 && p instanceof View; i++, p = ((View) p).getParent()) {
            String cn = ((View) p).getClass().getName();
            if (cn.indexOf("LiteTabBar") >= 0 || cn.indexOf("TabItemLayoutV2") >= 0) {
                return true;
            }
        }
        return false;
    }

    /** Climb from the tab label to the tab item (small container inside bar). */
    private static View tabItemOf(View label, View decor) {
        View cur = label;
        ViewParent p = label.getParent();
        int maxW = decor.getWidth() * 3 / 4;
        for (int i = 0; i < 8 && p instanceof View; i++) {
            View pv = (View) p;
            if (pv == decor) break;
            String cn = pv.getClass().getName();
            if (cn.indexOf("LiteTabBar") >= 0) break;
            if (pv.getWidth() > 0 && pv.getHeight() > 0) {
                if (pv.getWidth() > maxW) break;
                cur = pv;
            }
            p = pv.getParent();
        }
        return cur == label ? null : cur;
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
            boolean tools = anyToolFilter();
            boolean cards = killGuessCards() || killTalentCards() || killActivityCards()
                    || killMineOrders() || killMineLuluPromo();
            boolean fixHome = fixHomeSearch();
            if (!fixHome) restoreHomeCompact();
            if (!saojie) restoreSaojie();
            if (tools) restoreUnfilteredTools();
            else restoreToolGrid();
            if (!cards) restoreFeedCards();
            if (!saojie && !tools && !cards && !fixHome) return;
            View decor = a.getWindow().getDecorView();
            // AJX home grid label hook handles new items; this traversal is
            // the periodic safety net over the current and other live decors.
            if (tools) {
                scanToolGrid(decor);
                if (killBlankSpace()) reflowToolGrid();
                for (int i = 0; i < sSeenActs.size(); i++) {
                    Activity other = sSeenActs.get(i).get();
                    if (other == null || other == a || other.isFinishing()
                            || other.getWindow() == null) continue;
                    View od = other.getWindow().getDecorView();
                    if (od != null && od != decor) scanToolGrid(od);
                }
            }
            if (cards) {
                scanPromoList(decor);
                if (killBlankSpace()) {
                    reflowPromoList(decor);
                    shrinkPromoList(decor);
                } else {
                    restoreFeedListHeights();
                }
            }
            View home = findHomeRoot(decor);
            // Everything mutated below is strictly inside the home subtree.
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
            if (cards) scanPromoCards(home, home, w, h);
            if (fixHome) {
                applyHomeCompact(home);
            } else {
                restoreHomeCompact();
                if (killBlankSpace()) {
                    collapseBlankPanel(home);
                } else {
                    restoreBlankPanel();
                }
            }
        } catch (Throwable t) {
            note("ENTRY_CLEANER_SAOJIE_ERROR " + t);
        }
    }
    /** View-side fallback for kill_tools_grid. The grid is the native
     *  ToolboxPanelV3: every cell is a clickable DtLinearLayout holding a
     *  custom-drawn Label (mText only, no resource id). Match the label text
     *  and hide the enclosing cell; the primary path is ToolLabelHook on
     *  Label#setText, this traversal is the periodic safety net. */
    private static void scanToolGrid(View v) {
        try {
            if (v == null || isHiddenByUs(v)) return;
            if (isToolboxLabel(v)) {
                hideToolCell(v, collectText(v, 0));
                return;
            }
            if (isAjxToolLabel(v)) {
                hideAjxToolCell(v, collectText(v, 0));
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

    static void hideToolCell(View label, String text) {
        try {
            if (label == null || !isHideToolLabel(text)) return;
            if (!underToolboxPanel(label)) return;
            View cell = toolCell(label);
            if (cell == null) return;
            if (cell.getVisibility() == View.GONE && isToolHidden(cell)) return;
            cell.setVisibility(View.GONE);
            cell.setClickable(false);
            cell.setEnabled(false);
            cell.setAlpha(0f);
            if (label.getVisibility() != View.GONE) label.setVisibility(View.GONE);
            rememberToolHidden(cell);
            sToolHiddenText.put(cell, text);
            sToolHiddenLabel.put(cell, new WeakReference<View>(label));
            if (sToolsHiddenLog < 16) {
                sToolsHiddenLog++;
                note("TOOLS_GRID hidden label=" + text);
            }
            ViewParent p = cell.getParent();
            if (p instanceof View) ((View) p).requestLayout();
        } catch (Throwable ignored) {
        }
    }




    /** Log every shown view intersecting the 更多工具 text rect (996..1150, 2070..2150). */



    /** Capture the root view of every window added in this process. The host
     *  draws the home page inside SplashActivity's window, whose Activity
     *  instance is absent from ActivityThread.mActivities. */



    private static boolean underToolboxPanel(View v) {
        ViewParent p = v.getParent();
        for (int i = 0; i < 8 && p instanceof View; i++) {
            String cn = p.getClass().getName();
            if (cn.indexOf("ToolboxPanelV3") >= 0) return true;
            p = ((View) p).getParent();
        }
        return false;
    }

    private static boolean isToolboxLabel(View v) {
        String cn = v.getClass().getName();
        return cn.endsWith(".toolbox.Label") || cn.indexOf(".toolbox.Label") >= 0;
    }

    private static boolean isAjxToolLabel(View v) {
        return "com.autonavi.minimap.ajx3.widget.view.Label".equals(v.getClass().getName());
    }

    /** The visible home tool grid is AJX DOM: each cell is an ajx3 Container
     *  (contentDescription = label text, ~180x168) wrapping an ajx3 Label. */
    private static View ajxToolCell(View label, String text) {
        int rw = 1200, rh = 2670;
        try {
            android.util.DisplayMetrics dm = label.getResources().getDisplayMetrics();
            if (dm.widthPixels > 0) rw = dm.widthPixels;
            if (dm.heightPixels > 0) rh = dm.heightPixels;
        } catch (Throwable ignored) {}
        int maxW = rw * 22 / 100;
        int maxH = rh * 10 / 100;
        View cell = null;
        View cur = label;
        ViewParent p = label.getParent();
        for (int i = 0; i < 6 && p instanceof View; i++) {
            View pv = (View) p;
            int w = pv.getWidth();
            int h = pv.getHeight();
            if (w <= 0 || h <= 0 || w > maxW || h > maxH) break;
            if (pv.getClass().getName().indexOf("AjxAbsoluteLayout") >= 0) break;
            cell = pv;
            cur = pv;
            p = cur.getParent();
        }
        if (cell != null) return cell;
        cur = label;
        p = label.getParent();
        for (int i = 0; i < 5 && p instanceof View; i++) {
            View pv = (View) p;
            int w = pv.getWidth();
            int h = pv.getHeight();
            if (w <= 0 || h <= 0 || w > maxW || h > maxH) break;
            CharSequence cd = pv.getContentDescription();
            if (cd != null && cd.length() > 0) {
                String cds = cd.toString();
                if (cds.indexOf(text) >= 0 || text.indexOf(cds) >= 0) return pv;
            }
            cur = pv;
            p = cur.getParent();
        }
        return null;
    }
    static void hideAjxToolCell(View label, String text) {
        try {
            if (label == null || !isHideToolLabel(text)) return;
            if (!isHomeSubtree(label)) return;
            View cell = ajxToolCell(label, text);
            if (cell == null) return;
            if (cell.getVisibility() == View.GONE && isToolHidden(cell)) {
                if (label.getVisibility() != View.GONE) label.setVisibility(View.GONE);
                return;
            }
            if (cell.getVisibility() != View.GONE || cell.getWidth() > 0) {
                sToolSlots.put(cell, new int[]{cell.getLeft(), cell.getTop(),
                        cell.getWidth(), cell.getHeight()});
            }
            cell.setVisibility(View.GONE);
            cell.setClickable(false);
            cell.setEnabled(false);
            if (label.getVisibility() != View.GONE) label.setVisibility(View.GONE);
            rememberToolHidden(cell);
            sToolHiddenText.put(cell, text);
            sToolHiddenLabel.put(cell, new WeakReference<View>(label));
            if (sToolsHiddenLog < 16) {
                sToolsHiddenLog++;
                note("TOOLS_GRID hidden ajx label=" + text);
            }
            ViewParent p = cell.getParent();
            if (p instanceof View) ((View) p).requestLayout();
        } catch (Throwable ignored) {
        }
    }
    /** Climb from the drawn Label to its clickable cell (width <= 360px,
     *  height <= 420px) so only one grid cell is hidden. */
    private static View toolCell(View label) {
        View cur = label;
        ViewParent p = cur.getParent();
        for (int i = 0; i < 4 && p instanceof View; i++) {
            View pv = (View) p;
            if (pv.getWidth() > 360 || pv.getHeight() > 420) break;
            if (pv.isClickable()) return pv;
            cur = pv;
            p = cur.getParent();
        }
        return cur == label ? null : cur;
    }

    private static boolean isGridToolLabel(String s) {
        if (s == null || s.length() == 0 || s.length() > 10) return false;
        return s.indexOf("更多工具") >= 0 || "更多".equals(s)
                || s.indexOf("扫街") >= 0 || s.indexOf("秒送") >= 0
                || s.indexOf("订酒店") >= 0 || s.indexOf("高德出行节") >= 0
                || s.indexOf("超划算") >= 0 || s.indexOf("代驾") >= 0;
    }

    /** Combined tool-grid filter for the promo set plus the five individual
     *  home tools (租车 / 火车票机票 / 景点游玩 / 我的店铺 / 旅游度假). */
    static boolean isHideToolLabel(String s) {
        if (s == null || s.length() == 0 || s.length() > 10) return false;
        if (killToolsGrid() && isGridToolLabel(s)) return true;
        if (killToolRent() && s.indexOf("租车") >= 0) return true;
        if (killToolTrain() && s.indexOf("火车票") >= 0) return true;
        if (killToolScenic() && s.indexOf("景点游玩") >= 0) return true;
        if (killToolShop() && s.indexOf("我的店铺") >= 0) return true;
        if (killToolTravel() && s.indexOf("旅游度假") >= 0) return true;
        return false;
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

    private static String collectTextDeep(View v, int depth, StringBuilder sb) {
        try {
            if (v == null || depth > 24 || sb.length() > 1500) return sb.toString();
            CharSequence cs = viewText(v);
            if (cs != null) sb.append(cs).append('|');
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    collectTextDeep(g.getChildAt(i), depth + 1, sb);
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static void restoreToolGrid() {
        if (sToolsHidden.isEmpty()) return;
        List<View> copy = new ArrayList<View>();
        for (int i = sToolsHidden.size() - 1; i >= 0; i--) {
            View v = sToolsHidden.get(i).get();
            if (v != null) copy.add(v);
        }
        sToolsHidden.clear();
        sToolSlots.clear();
        sToolHiddenText.clear();
        sToolHiddenLabel.clear();
        for (int i = 0; i < copy.size(); i++) {
            View v = copy.get(i);
            v.setVisibility(View.VISIBLE);
            v.setAlpha(1f);
            v.setEnabled(true);
            v.setClickable(true);
            v.setTranslationX(0f);
            v.setTranslationY(0f);
        }
        note("TOOLS_GRID restored");
    }

    /** Restore cells whose individual tool switch was turned off again. */
    private static void restoreUnfilteredTools() {
        if (sToolsHidden.isEmpty()) return;
        boolean changed = false;
        for (int i = sToolsHidden.size() - 1; i >= 0; i--) {
            View cell = sToolsHidden.get(i).get();
            if (cell == null) {
                sToolsHidden.remove(i);
                continue;
            }
            String text = sToolHiddenText.get(cell);
            if (text == null || isHideToolLabel(text)) continue;
            sToolsHidden.remove(i);
            sToolSlots.remove(cell);
            sToolHiddenText.remove(cell);
            WeakReference<View> lr = sToolHiddenLabel.remove(cell);
            cell.setVisibility(View.VISIBLE);
            cell.setAlpha(1f);
            cell.setClickable(true);
            cell.setEnabled(true);
            cell.setTranslationX(0f);
            cell.setTranslationY(0f);
            View lab = lr == null ? null : lr.get();
            if (lab != null && lab.getVisibility() == View.GONE) {
                lab.setVisibility(View.VISIBLE);
            }
            changed = true;
            note("TOOLS_GRID restored label=" + text);
        }
        if (changed) {
            View first = sToolsHidden.isEmpty() ? null : sToolsHidden.get(0).get();
            if (first != null && first.getParent() instanceof View) {
                ((View) first.getParent()).requestLayout();
            }
        }
    }

    private static void rememberToolHidden(View cell) {
        for (int i = 0; i < sToolsHidden.size(); i++) {
            if (sToolsHidden.get(i).get() == cell) return;
        }
        sToolsHidden.add(new WeakReference<View>(cell));
    }

    private static boolean isToolHidden(View v) {
        for (int i = 0; i < sToolsHidden.size(); i++) {
            if (sToolsHidden.get(i).get() == v) return true;
        }
        return false;
    }

    /** Fill the gaps left by hidden cells: visible grid cells slide to the
     *  earliest slots in row-major order (translation only; layouts stay). */
    private static void reflowToolGrid() {
        try {
            if (sToolsHidden.isEmpty()) return;
            List<ViewGroup> done = new ArrayList<ViewGroup>();
            for (int i = 0; i < sToolsHidden.size(); i++) {
                View hidden = sToolsHidden.get(i).get();
                if (hidden == null) continue;
                ViewParent p = hidden.getParent();
                for (int lvl = 0; lvl < 3 && p instanceof ViewGroup; lvl++) {
                    ViewGroup g = (ViewGroup) p;
                    if (g.getChildCount() >= 3) {
                        if (!done.contains(g)) {
                            done.add(g);
                            reflowContainer(g);
                        }
                        break;
                    }
                    p = g.getParent();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void reflowContainer(ViewGroup g) {
        int n = g.getChildCount();
        if (n < 3) return;
        List<View> slots = new ArrayList<View>();
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            if (c.getWidth() > 0 && c.getHeight() > 0) slots.add(c);
        }
        if (slots.size() < 3) return;
        for (int i = 1; i < slots.size(); i++) {
            View v = slots.get(i);
            int vt = slotTop(v), vl = slotLeft(v);
            int j = i - 1;
            while (j >= 0) {
                View w = slots.get(j);
                int wt = slotTop(w), wl = slotLeft(w);
                if (wt < vt || (wt == vt && wl <= vl)) break;
                slots.set(j + 1, w);
                j--;
            }
            slots.set(j + 1, v);
        }
        List<View> vis = new ArrayList<View>();
        for (int i = 0; i < slots.size(); i++) {
            View c = slots.get(i);
            if (c.getVisibility() != View.GONE) vis.add(c);
        }
        if (vis.size() == slots.size()) {
            for (int i = 0; i < vis.size(); i++) {
                View c = vis.get(i);
                if (c.getTranslationX() != 0f) c.setTranslationX(0f);
                if (c.getTranslationY() != 0f) c.setTranslationY(0f);
            }
            return;
        }
        for (int i = 0; i < vis.size(); i++) {
            View c = vis.get(i);
            View slot = slots.get(i);
            c.setTranslationX(slotLeft(slot) - slotLeft(c));
            c.setTranslationY(slotTop(slot) - slotTop(c));
        }
    }

    private static int slotLeft(View v) {
        int[] sl = sToolSlots.get(v);
        return sl != null ? sl[0] : v.getLeft();
    }

    private static int slotTop(View v) {
        int[] sl = sToolSlots.get(v);
        return sl != null ? sl[1] : v.getTop();
    }

    /** Keep hidden grid cells hidden when the host flips them back to VISIBLE. */
    static final class ViewVisibilityHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            try {
                if (sToolsHidden.isEmpty()) return;
                if (!(p.thisObject instanceof View)) return;
                View v = (View) p.thisObject;
                if (v.getVisibility() == View.GONE) return;
                for (int i = 0; i < sToolsHidden.size(); i++) {
                    if (sToolsHidden.get(i).get() == v) {
                        v.setVisibility(View.GONE);
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }


    /** Close the gap left by hidden feed cards: following list children slide
     *  up by the recorded height of each hidden block. Translation only. */
    private static void reflowPromoList(View v) {
        try {
            if (v == null) return;
            if (v.getClass().getSimpleName().indexOf("AjxList2") >= 0
                    && v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                boolean anyHidden = false;
                for (int i = 0; i < g.getChildCount(); i++) {
                    if (isFeedHidden(g.getChildAt(i))) {
                        anyHidden = true;
                        break;
                    }
                }
                if (!anyHidden) return;
                int shift = 0;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (isFeedHidden(c) || c.getVisibility() == View.GONE) {
                        Integer h = sFeedHeight.get(c);
                        shift += (h != null ? h.intValue() : c.getHeight());
                        if (c.getTranslationY() != 0f) c.setTranslationY(0f);
                    } else {
                        float target = -shift;
                        if (c.getTranslationY() != target) c.setTranslationY(target);
                    }
                }
                return;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    reflowPromoList(g.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Walk any AjxList2 container (home feed, 我的 page, ...) and hide the
     *  direct card block whose text is 猜你喜欢 / 达人任务. */
    private static void scanPromoList(View v) {
        try {
            if (v == null) return;
            String cn = v.getClass().getSimpleName();
            if (cn.indexOf("AjxList2") >= 0 && v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                boolean mineList = isMineList(g);
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (c == null || c.getVisibility() == View.GONE || isFeedHidden(c)) {
                        continue;
                    }
                    String t = collectTextDeep(c, 0, new StringBuilder());
                    if (t.length() == 0 || t.length() > 1500) {
                        // 我的页局面广告卡（水豚噜噜全景地图 首发上线）文字由
                        // AJX 图片/自定义绘制呈现，取不到文本：按整宽横幅几何
                        // + 可点击子容器识别。
                        if (mineList && t.length() == 0 && killMineLuluPromo()
                                && c.getWidth() >= g.getWidth() * 9 / 10
                                && c.getHeight() >= 250 && c.getHeight() <= 460
                                && hasClickableDeep(c, 0) && bannerAnchor(g, i)) {
                            hideFeedCard(c, "噜噜全景广告");
                        }
                        continue;
                    }
                    boolean talent = killTalentCards() && (t.indexOf("达人任务") >= 0
                            || t.indexOf("去达人") >= 0);
                    boolean guess = killGuessCards() && t.indexOf("猜你喜欢") >= 0;
                    boolean activity = killActivityCards()
                            && (t.indexOf("啾啾环游记") >= 0 || t.indexOf("天天领现金") >= 0
                            || t.indexOf("高德超划算") >= 0 || t.indexOf("逛冬日去处") >= 0);
                    boolean orders = mineList && killMineOrders() && t.indexOf("订单") >= 0
                            && t.indexOf("收藏") >= 0 && t.indexOf("待评价") >= 0;
                    boolean lulu = mineList && killMineLuluPromo()
                            && (t.indexOf("首发上线") >= 0 || t.indexOf("抢先玩") >= 0);
                    if (activity) {
                        hideFeedCard(c, "活动推广卡片");
                    } else if (orders) {
                        hideFeedCard(c, "订单收藏待评价");
                    } else if (lulu) {
                        hideFeedCard(c, "噜噜全景广告");
                    } else if (talent || guess) {
                        hideFeedCard(c, talent ? "达人卡片" : "猜你喜欢");
                    }
                }
                return;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    scanPromoList(g.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Feed promo cards: 猜你喜欢 (kill_feed) and 达人任务 / 去达人 (kill_talent_cards). */
    private static void scanPromoCards(View v, View root, int rw, int rh) {
        try {
            if (v == null || isHiddenByUs(v)) return;
            boolean guess = killGuessCards();
            boolean talent = killTalentCards();
            CharSequence cs = viewText(v);
            if (cs != null) {
                String t = cs.toString().trim();
                if (t.length() > 0 && t.length() <= 40) {
                    boolean hit = (guess && t.indexOf("猜你喜欢") >= 0)
                            || (talent && (t.indexOf("达人任务") >= 0
                            || "去达人".equals(t) || t.indexOf("达人中心") >= 0
                            || "达人探店".equals(t)));
                    if (hit) {
                        View card = feedCardOf(v, root, rw, rh);
                        if (card != null) hideFeedCard(card, t);
                    }
                }
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    scanPromoCards(g.getChildAt(i), root, rw, rh);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static View feedCardOf(View leaf, View root, int rw, int rh) {
        View cur = leaf;
        ViewParent p = cur.getParent();
        for (int i = 0; i < 14 && p instanceof View; i++) {
            View pv = (View) p;
            if (pv == root) break;
            String cn = pv.getClass().getSimpleName();
            if (cn.endsWith("AjxList2") || "PullToRefreshList".equals(cn)) {
                return cur;
            }
            cur = pv;
            p = cur.getParent();
        }
        if (cur != leaf) {
            if (cur.getWidth() > 0 && cur.getWidth() <= rw * 92 / 100) return cur;
        }
        View c = cardAncestor(leaf, root, rw, rh);
        return c != null && c != leaf ? c : null;
    }

    private static void hideFeedCard(View card, String why) {
        if (card == null || isFeedHidden(card)) return;
        if (card.getVisibility() != View.GONE) {
            int hh = card.getHeight();
            if (hh > 0) sFeedHeight.put(card, Integer.valueOf(hh));
            card.setVisibility(View.GONE);
            sFeedHidden.add(new WeakReference<View>(card));
            if (sFeedHiddenLog < 12) {
                sFeedHiddenLog++;
                note("ENTRY_CLEANER feed card hidden why=" + why
                        + " cls=" + card.getClass().getSimpleName()
                        + " " + card.getWidth() + "x" + card.getHeight());
            }
            ViewParent p = card.getParent();
            if (p instanceof View) ((View) p).requestLayout();
        }
    }

    private static boolean isFeedHidden(View v) {
        for (int i = 0; i < sFeedHidden.size(); i++) {
            if (sFeedHidden.get(i).get() == v) return true;
        }
        return false;
    }

    private static void restoreFeedCards() {
        if (sFeedHidden.isEmpty()) return;
        for (int i = sFeedHidden.size() - 1; i >= 0; i--) {
            View x = sFeedHidden.get(i).get();
            if (x != null) {
                if (x.getVisibility() == View.GONE) x.setVisibility(View.VISIBLE);
                x.setTranslationY(0f);
            }
        }
        sFeedHidden.clear();
        sFeedHeight.clear();
        restoreFeedListHeights();
        note("ENTRY_CLEANER feed cards restored");
    }

    /** The 噜噜 banner sits between the 订单行 and the 达人任务 card. Text for
     *  other cards may not be bound yet on the first layout pass, so only treat
     *  an empty-text banner as 噜噜 when that neighbour anchor is already bound. */
    private static boolean bannerAnchor(ViewGroup g, int idx) {
        try {
            if (idx > 0) {
                String p = collectTextDeep(g.getChildAt(idx - 1), 0, new StringBuilder());
                if (p.indexOf("订单") >= 0 && p.indexOf("待评价") >= 0) return true;
            }
            if (idx + 1 < g.getChildCount()) {
                String n = collectTextDeep(g.getChildAt(idx + 1), 0, new StringBuilder());
                if (n.indexOf("达人任务") >= 0 || n.indexOf("去达人") >= 0) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 我的 page list: carries the 我的语音包 / 我的车 / 年度出行报告 cards. */
    private static boolean isMineList(ViewGroup g) {
        try {
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c == null || c.getVisibility() == View.GONE) continue;
                String t = collectTextDeep(c, 0, new StringBuilder());
                if (t.indexOf("我的语音包") >= 0 || t.indexOf("我的车") >= 0
                        || t.indexOf("年度出行报告") >= 0) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean hasClickableDeep(View v, int depth) {
        try {
            if (v == null || depth > 8) return false;
            if (depth > 0 && v.isClickable()) return true;
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    if (hasClickableDeep(g.getChildAt(i), depth + 1)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static final java.util.WeakHashMap<View, android.graphics.drawable.Drawable> sMineClipBg =
            new java.util.WeakHashMap<View, android.graphics.drawable.Drawable>();

    /** Shrink non-home AjxList2 lists whose cards were hidden so the leftover
     *  white block disappears (the home list has its own collapse path). */
    private static void shrinkPromoList(View v) {
        try {
            if (v == null) return;
            if (v.getClass().getSimpleName().indexOf("AjxList2") >= 0
                    && v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                if (isHomeSubtree(g)) return;
                boolean anyHidden = false;
                int visBottom = 0;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (isFeedHidden(c)) {
                        anyHidden = true;
                        continue;
                    }
                    if (c.getVisibility() == View.GONE) continue;
                    int bottom = c.getBottom() + Math.round(c.getTranslationY());
                    if (bottom > visBottom) visBottom = bottom;
                }
                if (!anyHidden || visBottom <= 0) return;
                ViewGroup.LayoutParams lp = g.getLayoutParams();
                if (lp == null || lp.height < 0) return;
                int target = visBottom + 24;
                if (lp.height <= target + 24) return;
                if (!sFeedListH.containsKey(g)) {
                    sFeedListH.put(g, Integer.valueOf(lp.height));
                }
                int old = lp.height;
                lp.height = target;
                g.setLayoutParams(lp);
                g.requestLayout();
                clipMineContainer(g, target);
                if (sFeedListLog < 8) {
                    sFeedListLog++;
                    note("ENTRY_CLEANER promo list shrunk " + old + " -> " + target);
                }
                return;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    shrinkPromoList(g.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Trim the page's opaque white backdrop below the last visible card so
     *  the hidden-card block does not stay as a white gap. */
    private static void clipMineContainer(ViewGroup list, int listHeight) {
        try {
            View parent = list;
            View container = null;
            for (int i = 0; i < 4 && parent.getParent() instanceof View; i++) {
                parent = (View) parent.getParent();
                if (parent.getBackground() != null) {
                    container = parent;
                    break;
                }
            }
            if (container == null) return;
            int ch = container.getHeight();
            if (ch <= 0) return;
            int bottom = 0;
            View q = list;
            while (q != null && q != container) {
                bottom += q.getTop();
                q = q.getParent() instanceof View ? (View) q.getParent() : null;
            }
            bottom += listHeight + 40;
            android.graphics.drawable.Drawable bg = container.getBackground();
            android.graphics.drawable.ClipDrawable clip;
            if (bg instanceof android.graphics.drawable.ClipDrawable) {
                clip = (android.graphics.drawable.ClipDrawable) bg;
            } else {
                if (!sMineClipBg.containsKey(container)) sMineClipBg.put(container, bg);
                clip = new android.graphics.drawable.ClipDrawable(bg,
                        android.view.Gravity.TOP,
                        android.graphics.drawable.ClipDrawable.VERTICAL);
                container.setBackground(clip);
            }
            int lvl = Math.max(1200, Math.min(10000, 10000 * bottom / ch));
            if (clip.getLevel() != lvl) clip.setLevel(lvl);
        } catch (Throwable ignored) {
        }
    }

    private static void restoreMineClips() {
        if (sMineClipBg.isEmpty()) return;
        for (java.util.Map.Entry<View, android.graphics.drawable.Drawable> e : sMineClipBg.entrySet()) {
            View v = e.getKey();
            if (v != null && e.getValue() != null) {
                try {
                    v.setBackground(e.getValue());
                } catch (Throwable ignored) {
                }
            }
        }
        sMineClipBg.clear();
    }

    private static void restoreFeedListHeights() {
        restoreMineClips();
        if (sFeedListH.isEmpty()) return;
        for (java.util.Map.Entry<ViewGroup, Integer> e : sFeedListH.entrySet()) {
            ViewGroup g = e.getKey();
            Integer h = e.getValue();
            if (g == null || h == null) continue;
            try {
                ViewGroup.LayoutParams lp = g.getLayoutParams();
                if (lp != null && lp.height != h.intValue()) {
                    lp.height = h.intValue();
                    g.setLayoutParams(lp);
                    g.requestLayout();
                }
            } catch (Throwable ignored) {
            }
        }
        sFeedListH.clear();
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
            if (cardGeometry(v) && v.getClass().getName().indexOf(".Ajx") >= 0) {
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

    /** Trim the home slide-panel backdrop to the bottom of its visible
     *  content so hidden cards / tool cells never leave a white gap. */
    private static void collapseBlankPanel(View home) {
        try {
            ViewGroup list = findHomeList(home);
            if (list == null) return;
            View panel = findSlidePanel(list);
            if (panel == null) return;
            int ph = panel.getHeight();
            if (ph <= 0) return;
            int[] ploc = new int[2];
            panel.getLocationOnScreen(ploc);
            int bottom = contentBottomScreen(list);
            if (bottom <= ploc[1]) return;
            int clipH = bottom - ploc[1] + Math.max(24, ph / 40);
            int pct = Math.max(1200, Math.min(10000, 10000 * clipH / ph));
            android.graphics.drawable.Drawable bg = panel.getBackground();
            android.graphics.drawable.ClipDrawable clip;
            if (bg instanceof android.graphics.drawable.ClipDrawable) {
                clip = (android.graphics.drawable.ClipDrawable) bg;
            } else {
                if (bg == null) return;
                if (sBlankPanel == null || sBlankPanel.get() != panel) {
                    sBlankPanelBg = bg;
                    sBlankPanel = new WeakReference<View>(panel);
                }
                clip = new android.graphics.drawable.ClipDrawable(bg,
                        android.view.Gravity.TOP,
                        android.graphics.drawable.ClipDrawable.VERTICAL);
                panel.setBackground(clip);
            }
            if (clip.getLevel() != pct) clip.setLevel(pct);
        } catch (Throwable ignored) {
        }
    }

    private static void restoreBlankPanel() {
        try {
            if (sBlankPanel == null) return;
            View panel = sBlankPanel.get();
            if (panel != null && sBlankPanelBg != null
                    && panel.getBackground() instanceof android.graphics.drawable.ClipDrawable) {
                panel.setBackground(sBlankPanelBg);
            }
        } catch (Throwable ignored) {
        }
        sBlankPanel = null;
        sBlankPanelBg = null;
    }

    private static ViewGroup findHomeList(View home) {
        if (home == null) return null;
        if (home instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) home;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c == null) continue;
                String cn = c.getClass().getSimpleName();
                if (cn.indexOf("AjxList2") >= 0) return (ViewGroup) c;
                ViewGroup r = c instanceof ViewGroup ? findHomeList(c) : null;
                if (r != null) return r;
            }
        }
        return null;
    }

    private static View findSlidePanel(View list) {
        ViewParent p = list.getParent();
        for (int i = 0; i < 20 && p instanceof View; i++, p = p.getParent()) {
            View pv = (View) p;
            String cn = pv.getClass().getSimpleName();
            if ("RoundRectRelativeLayout".equals(cn)) return pv;
        }
        return null;
    }

    /** Bottom edge (screen coords) of the lowest visible leaf under v. */
    private static int contentBottomScreen(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return 0;
        int max = 0;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c == null || c.getVisibility() != View.VISIBLE) continue;
                if (c instanceof ViewGroup) {
                    int cb = contentBottomScreen(c);
                    if (cb > max) max = cb;
                } else if (c.getWidth() > 0 && c.getHeight() > 0) {
                    int[] loc = new int[2];
                    c.getLocationOnScreen(loc);
                    int b = loc[1] + c.getHeight();
                    if (b > max) max = b;
                }
            }
        }
        return max;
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

    private static boolean isHomeShown(Activity a) {
        try {
            if (a == null || a.isFinishing() || a.getWindow() == null) return false;
            View decor = a.getWindow().getDecorView();
            View home = findHomeRoot(decor);
            return home != null && home.isShown();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static List<Activity> allActivities() {
        List<Activity> out = new ArrayList<Activity>();
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thr = at.getMethod("currentActivityThread").invoke(null);
            Field f = at.getDeclaredField("mActivities");
            f.setAccessible(true);
            Map<?, ?> acts = (Map<?, ?>) f.get(thr);
            if (acts != null) {
                for (Object rec : acts.values()) {
                    try {
                        Field af = rec.getClass().getDeclaredField("activity");
                        af.setAccessible(true);
                        Object a = af.get(rec);
                        if (a instanceof Activity && !((Activity) a).isFinishing()) {
                            out.add((Activity) a);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < sSeenActs.size(); i++) {
            Activity a = sSeenActs.get(i).get();
            if (a != null && !a.isFinishing() && !out.contains(a)) out.add(a);
        }
        return out;
    }

    /** Pick the live Activity whose decor currently hosts a shown home root. */
    private static Activity pickHomeActivity() {
        List<Activity> acts = allActivities();
        Activity fallback = null;
        for (int i = 0; i < acts.size(); i++) {
            Activity a = acts.get(i);
            try {
                if (a == null || a.getWindow() == null) continue;
                View decor = a.getWindow().getDecorView();
                View root = findHomeRoot(decor);
                if (root != null && root.isShown()) return a;
                if (root != null && fallback == null) fallback = a;
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    /** Live diagnostic: inspect every window root independent of sLastActivity. */




    /** Event-driven tool grid filter: ToolboxPanelV3 builds each cell by
     *  calling Label#setText, so hide the cell as soon as a target label is
     *  set, regardless of which home instance is visible. */
    static final class ToolLabelHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            try {
                if (!anyToolFilter()) return;
                if (!(p.thisObject instanceof View)) return;
                if (p.args == null || p.args.length < 1 || !(p.args[0] instanceof String)) {
                    return;
                }
                String text = (String) p.args[0];
                if (!isHideToolLabel(text)) return;
                View lv = (View) p.thisObject;
                lv.post(new ToolLabelHider(lv, text));
            } catch (Throwable ignored) {
            }
        }
    }

    static final class ToolLabelHider implements Runnable {
        private final WeakReference<View> label;
        private final String text;

        ToolLabelHider(View v, String t) {
            label = new WeakReference<View>(v);
            text = t;
        }

        @Override
        public void run() {
            try {
                if (!anyToolFilter()) return;
                View v = label.get();
                if (v == null) return;
                hideToolCell(v, text);
            } catch (Throwable ignored) {
            }
        }
    }

    /* ---------------- 固定首页搜索框 / 首页面板紧凑化 ---------------- */

    /** Measure-and-force hook on every home sheet relayout so the compact
     *  geometry is re-applied in the same layout pass (before the frame is
     *  drawn). Also keeps the AJX list heights from reverting to defaults. */
    private static ViewGroup ajxListAncestor(View v) {
        try {
            ViewParent p = v.getParent();
            for (int i = 0; i < 8 && p instanceof View; i++, p = p.getParent()) {
                View pv = (View) p;
                if (pv instanceof ViewGroup
                        && pv.getClass().getSimpleName().indexOf("AjxList2") >= 0) {
                    return (ViewGroup) pv;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static final class HomeTouchBlockHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam p) {
            try {
                if (!fixHomeSearch()) return;
                Object o = p.thisObject;
                if (o != null && "NewQuickServiceView".equals(o.getClass().getSimpleName())) {
                    p.setResult(Boolean.FALSE);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static final class HomeStatePinHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam p) {
            try {
                if (!fixHomeSearch() || sPanelPinned == null) return;
                Object o = p.thisObject;
                if (o == null || !"NewQuickServiceView".equals(o.getClass().getSimpleName())) return;
                if (p.args == null || p.args.length < 1 || p.args[0] == null) return;
                Object target = p.args[0];
                if (target == sPanelPinned) return;
                String n = target.toString();
                if ("COLLAPSED".equals(n) || "EXPANDED".equals(n) || "DRAGGING".equals(n)) {
                    p.args[0] = sPanelPinned;
                    if (sHomeStatePinLog < 8) {
                        sHomeStatePinLog++;
                        note("HOME_FIX panel state pinned " + n + " -> ANCHORED");
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static final class AjxList2LayoutHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            try {
                Object o = p.thisObject;
                if (!(o instanceof ViewGroup)) return;
                ViewGroup g = (ViewGroup) o;
                if (isNavigatingFast() || g.getVisibility() != View.VISIBLE || g.getWidth() <= 0) return;
                if (isHomeSubtree(g)) {
                    if (!fixHomeSearch()) return;
                    View home = findHomeRoot(g);
                    if (home == null || !home.isShown()) return;
                    long now = android.os.SystemClock.uptimeMillis();
                    WeakReference<View> cr = sLastCompactList;
                    if (cr == null || cr.get() != g
                            || now - sLastCompactAt >= 300) {
                        sLastCompactAt = now;
                        sLastCompactList = new WeakReference<>(g);
                        View qs = findQuickServiceView(home);
                        if (qs != null) freezeHomePanel(qs);
                        compactHomeList(g);
                    }
                    return;
                }
                boolean cards = killGuessCards() || killTalentCards()
                        || killActivityCards() || killMineOrders() || killMineLuluPromo();
                if (!cards) return;
                long now = android.os.SystemClock.uptimeMillis();
                WeakReference<View> rr = sLastMineReflowList;
                if (rr == null || rr.get() != g
                        || now - sLastMineReflowAt >= 400) {
                    sLastMineReflowAt = now;
                    sLastMineReflowList = new WeakReference<>(g);
                    scanPromoList(g);
                    if (killBlankSpace()) {
                        reflowPromoList(g);
                        shrinkPromoList(g);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static java.lang.reflect.Field findAnyField(Class<?> cls, String name) {
        for (Class<?> k = cls; k != null; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static View findQuickServiceView(View home) {
        try {
            java.util.ArrayDeque<View> dq = new java.util.ArrayDeque<View>();
            dq.add(home);
            int guard = 0;
            while (!dq.isEmpty() && guard++ < 400) {
                View x = dq.poll();
                if ("NewQuickServiceView".equals(x.getClass().getSimpleName())) return x;
                if (x instanceof ViewGroup) {
                    ViewGroup g = (ViewGroup) x;
                    for (int i = 0; i < g.getChildCount(); i++) dq.add(g.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static View ancestorByClass(View v, String simple) {
        ViewParent p = v == null ? null : v.getParent();
        for (int i = 0; i < 24 && p instanceof View; i++, p = p.getParent()) {
            View pv = (View) p;
            if (simple.equals(pv.getClass().getSimpleName())) return pv;
        }
        return null;
    }

    /** Lock the home sheet in place: no drag, anchored state only. */
    private static void freezeHomePanel(View qs) {
        try {
            java.lang.reflect.Field f = findAnyField(qs.getClass(), "mDragEnabled");
            if (f == null) return;
            f.setAccessible(true);
            if (f.getBoolean(qs)) {
                f.setBoolean(qs, false);
                if (!sHomeDragLogged) {
                    sHomeDragLogged = true;
                    note("HOME_FIX drag locked cls=" + qs.getClass().getSimpleName());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void applyHomeCompact(View home) {
        try {
            if (home == null || !home.isShown()) return;
            View qs = findQuickServiceView(home);
            if (qs != null) freezeHomePanel(qs);
            ViewGroup list = findHomeList(home);
            if (list != null) compactHomeList(list);
        } catch (Throwable ignored) {
        }
    }

    /** Remember clip bounds so switching the feature off can restore them. */
    private static void setViewClip(View v, android.graphics.Rect r) {
        try {
            java.lang.reflect.Method m = Class.forName("android.view.View")
                    .getMethod("setClipBounds", android.graphics.Rect.class);
            m.invoke(v, r);
        } catch (Throwable ignored) {
        }
    }

    private static android.graphics.Rect getViewClip(View v) {
        try {
            java.lang.reflect.Method m = Class.forName("android.view.View")
                    .getMethod("getClipBounds");
            return (android.graphics.Rect) m.invoke(v);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void setTrackedClip(View v, android.graphics.Rect r) {
        try {
            if (v == null) return;
            android.graphics.Rect cur = getViewClip(v);
            if (r == null) {
                if (cur != null) {
                    setViewClip(v, null);
                    removeTrackedClip(v);
                }
                return;
            }
            if (cur != null && cur.equals(r)) return;
            setViewClip(v, r);
            boolean known = false;
            for (int i = 0; i < sHomeClipped.size(); i++) {
                if (sHomeClipped.get(i).get() == v) {
                    known = true;
                    break;
                }
            }
            if (!known) sHomeClipped.add(new WeakReference<View>(v));
        } catch (Throwable ignored) {
        }
    }

    private static void removeTrackedClip(View v) {
        for (int i = sHomeClipped.size() - 1; i >= 0; i--) {
            if (sHomeClipped.get(i).get() == v) sHomeClipped.remove(i);
        }
    }

    /** Hide tool-grid row containers whose cells were all filtered out. */
    private static void hideEmptyHomeRows(View card) {
        try {
            hideEmptyRowsRec(card, 0, card.getWidth());
        } catch (Throwable ignored) {
        }
    }

    private static void hideEmptyRowsRec(View v, int depth, int cardW) {
        if (!(v instanceof ViewGroup) || depth > 7) return;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE || isHiddenByUs(c)) continue;
            if ("Container".equals(c.getClass().getSimpleName())
                    && cardW > 0 && c.getWidth() >= cardW * 8 / 10
                    && c.getHeight() >= 80 && c.getHeight() <= 420) {
                if (!hasVisibleText(c, 0) && !hasVisibleImage(c, 0)) {
                    c.setVisibility(View.GONE);
                    sHomeRowHidden.add(new WeakReference<View>(c));
                    if (sHomeFixLog < 12) {
                        sHomeFixLog++;
                        note("HOME_FIX empty row hidden " + c.getWidth() + "x" + c.getHeight());
                    }
                    continue;
                }
            }
            hideEmptyRowsRec(c, depth + 1, cardW);
        }
    }

    private static boolean hasVisibleText(View v, int depth) {
        if (v == null || depth > 9 || v.getVisibility() != View.VISIBLE) return false;
        CharSequence cs = viewText(v);
        if (cs != null && cs.toString().trim().length() > 0) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasVisibleText(g.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static boolean hasVisibleImage(View v, int depth) {
        if (v == null || depth > 9 || v.getVisibility() != View.VISIBLE) return false;
        String cn = v.getClass().getSimpleName();
        if (!(v instanceof ViewGroup) && v.getWidth() > 0 && v.getHeight() > 0
                && (cn.indexOf("Image") >= 0 || cn.indexOf("Lottie") >= 0
                || cn.indexOf("Anim") >= 0 || cn.indexOf("Icon") >= 0)) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasVisibleImage(g.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    /** Bottom edge of the real (text/icon) content of a card, relative to
     *  the card's own top. */
    private static int homeCardContentBottom(View card) {
        int[] max = new int[]{0};
        int[] loc = new int[2];
        card.getLocationOnScreen(loc);
        contentBottomRec(card, loc[1], max, 0);
        return max[0];
    }

    private static void contentBottomRec(View v, int cardTop, int[] max, int depth) {
        if (v == null || depth > 9 || v.getVisibility() != View.VISIBLE) return;
        CharSequence cs = viewText(v);
        boolean hasText = cs != null && cs.toString().trim().length() > 0;
        String cn = v.getClass().getSimpleName();
        boolean imageLeaf = !(v instanceof ViewGroup) && v.getHeight() > 0
                && (cn.indexOf("Image") >= 0 || cn.indexOf("Lottie") >= 0
                || cn.indexOf("Anim") >= 0);
        if (hasText || imageLeaf) {
            int[] l = new int[2];
            v.getLocationOnScreen(l);
            int bottom = l[1] + v.getHeight() - cardTop;
            if (bottom > max[0]) max[0] = bottom;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                contentBottomRec(g.getChildAt(i), cardTop, max, depth + 1);
            }
        }
    }

    /** Compact the home AJX list: crop the emptied tool-card bottom, pull the
     *  following blocks (chips row) up by translation, clip list/scroll/panel
     *  so nothing paints below the last visible block. */
    private static void compactHomeList(ViewGroup list) {
        try {
            if (list == null || list.getWidth() <= 0) return;
            int[] ll = new int[2];
            list.getLocationOnScreen(ll);
            int listTopScreen = ll[1];
            int count = list.getChildCount();
            int shift = 0;
            int contentBottomRel = 0;
            boolean any = false;
            for (int i = 0; i < count; i++) {
                View c = list.getChildAt(i);
                if (c == null || c.getVisibility() != View.VISIBLE
                        || isPlaceholder(c) || isHiddenByUs(c)) {
                    if (c != null && sHomeShift.containsKey(c)) {
                        c.setTranslationY(0f);
                        sHomeShift.remove(c);
                    }
                    continue;
                }
                int h = c.getHeight();
                if (h <= 0) continue;
                int eff = h;
                if (!any) {
                    any = true;
                    hideEmptyHomeRows(c);
                    int cb = homeCardContentBottom(c);
                    int want = cb + 10;
                    if (want > 80 && want < h) eff = want;
                }
                if (eff < h) {
                    setTrackedClip(c, new android.graphics.Rect(0, 0, c.getWidth(), eff));
                } else {
                    setTrackedClip(c, null);
                }
                if (shift != 0) {
                    c.setTranslationY(shift);
                    sHomeShift.put(c, Float.valueOf(shift));
                } else if (sHomeShift.containsKey(c)) {
                    c.setTranslationY(0f);
                    sHomeShift.remove(c);
                }
                int bottomRel = c.getBottom() + shift - (h - eff);
                if (bottomRel > contentBottomRel) contentBottomRel = bottomRel;
                shift -= (h - eff);
            }
            if (!any || contentBottomRel <= 0) return;
            int contentBottomScreen = listTopScreen + contentBottomRel;

            // list itself
            if (list.getHeight() > contentBottomRel + 8) {
                setTrackedClip(list, new android.graphics.Rect(0, 0, list.getWidth(),
                        contentBottomRel + 8));
            }
            // scroll container
            View scroll = ancestorByClass(list, "QSScrollContainerV2");
            if (scroll != null && scroll.getHeight() > 0) {
                int[] sl = new int[2];
                scroll.getLocationOnScreen(sl);
                int rel = contentBottomScreen - sl[1] + 8;
                if (rel > 0 && rel < scroll.getHeight()) {
                    setTrackedClip(scroll, new android.graphics.Rect(0, 0,
                            scroll.getWidth(), rel));
                }
            }
            // sheet backdrop
            View panel = findSlidePanel(list);
            if (panel != null && panel.getHeight() > 0) {
                int[] pl = new int[2];
                panel.getLocationOnScreen(pl);
                int clipH = contentBottomScreen - pl[1] + 18;
                if (clipH > 80) {
                    android.graphics.drawable.Drawable bg = panel.getBackground();
                    if (bg != null) {
                        android.graphics.drawable.ClipDrawable clip;
                        if (bg instanceof android.graphics.drawable.ClipDrawable) {
                            clip = (android.graphics.drawable.ClipDrawable) bg;
                        } else {
                            if (sHomeClipBgView == null || sHomeClipBgView.get() != panel
                                    || sHomeClipBgOrig == null) {
                                sHomeClipBgOrig = bg;
                                sHomeClipBgView = new WeakReference<View>(panel);
                            }
                            clip = new android.graphics.drawable.ClipDrawable(bg,
                                    android.view.Gravity.TOP,
                                    android.graphics.drawable.ClipDrawable.VERTICAL);
                            panel.setBackground(clip);
                        }
                        int lvl = Math.max(1200, Math.min(10000,
                                10000 * clipH / panel.getHeight()));
                        if (clip.getLevel() != lvl) clip.setLevel(lvl);
                        sHomeLiveClip = true;
                    }
                }
            }
            // Dock the sheet onto the bottom bar: shift the whole
            // quick-service panel down so the compacted content bottom
            // (search bar + tools + quick chips) sits flush with the top
            // of the bottom tab bar, keeping the chips row visible.
            View qsDock = ancestorByClass(list, "NewQuickServiceView");
            if (qsDock != null) {
                View tab = findBottomTab(qsDock.getRootView());
                if (tab != null && tab.isShown()) {
                    int[] tl = new int[2];
                    tab.getLocationOnScreen(tl);
                    int delta = tl[1] - 8 - contentBottomScreen;
                    if (delta > 800) delta = 800;
                    if (delta < -800) delta = -800;
                    float newTy = qsDock.getTranslationY() + delta;
                    if (Math.abs(qsDock.getTranslationY() - newTy) > 2) {
                        qsDock.setTranslationY(newTy);
                        sHomeDockView = new WeakReference<View>(qsDock);
                        if (sHomeDockLog < 10) {
                            sHomeDockLog++;
                            note("HOME_FIX dock ty=" + (int) newTy
                                    + " tabTop=" + tl[1]
                                    + " contentBottom=" + contentBottomScreen);
                        }
                    }
                }
            }
            if (sHomeFixLog < 12 && !sHomeClipBgLogged) {
                sHomeClipBgLogged = true;
                note("HOME_FIX compact bottom=" + contentBottomScreen
                        + " listRel=" + contentBottomRel + " shift=" + shift);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int sHomeDockLog;

    /** Locate the bottom tab bar (LiteTabBar) for sheet docking. */
    private static View findBottomTab(View root) {
        if (root == null) return null;
        java.util.ArrayDeque<View> q = new java.util.ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 400) {
            View v = q.poll();
            if (v == null) continue;
            if ("LiteTabBar".equals(v.getClass().getSimpleName())
                    && v.isShown() && v.getHeight() > 0) {
                return v;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) q.add(g.getChildAt(i));
            }
        }
        return null;
    }

    private static boolean sHomeClipBgLogged;

    private static void restoreHomeCompact() {
        try {
            View dq = sHomeDockView == null ? null : sHomeDockView.get();
            if (sHomeShift.isEmpty() && sHomeRowHidden.isEmpty()
                    && !sHomeLiveClip && sHomeClipped.isEmpty()
                    && (dq == null || dq.getTranslationY() == 0f)) {
                sHomeDockView = null;
                return;
            }
            if (dq != null && dq.getTranslationY() != 0f) dq.setTranslationY(0f);
            sHomeDockView = null;
            for (java.util.Map.Entry<View, Float> e : sHomeShift.entrySet()) {
                View v = e.getKey();
                if (v != null) v.setTranslationY(0f);
            }
            sHomeShift.clear();
            for (int i = 0; i < sHomeRowHidden.size(); i++) {
                View v = sHomeRowHidden.get(i).get();
                if (v != null && v.getVisibility() == View.GONE) v.setVisibility(View.VISIBLE);
            }
            sHomeRowHidden.clear();
            for (int i = 0; i < sHomeClipped.size(); i++) {
                View v = sHomeClipped.get(i).get();
                if (v != null) setViewClip(v, null);
            }
            sHomeClipped.clear();
            if (sHomeLiveClip) {
                sHomeLiveClip = false;
                View p = sHomeClipBgView == null ? null : sHomeClipBgView.get();
                if (p != null && sHomeClipBgOrig != null) p.setBackground(sHomeClipBgOrig);
                sHomeClipBgView = null;
                sHomeClipBgOrig = null;
                note("HOME_FIX restored");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void note(String msg) {
        try {
            XposedBridge.log("AmapSkinLab: " + msg);
        } catch (Throwable ignored) {
        }
    }

    /** Capture every resumed Activity (including SplashActivity, whose
     *  onResume is inherited and cannot be hooked on the subclass itself).
     *  The host draws the home page inside SplashActivity's window while
     *  ActivityThread.mActivities only lists an internal NewMapActivity. */
    static final class ResumeHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            try {
                if (p.args == null || p.args.length < 1) return;
                if (!(p.args[0] instanceof Activity)) return;
                Activity a = (Activity) p.args[0];
                if (a.isFinishing()) return;
                sLastActivity = a;
                boolean known = false;
                for (int i = sSeenActs.size() - 1; i >= 0; i--) {
                    Activity old = sSeenActs.get(i).get();
                    if (old == null) {
                        sSeenActs.remove(i);
                    } else if (old == a) {
                        known = true;
                    }
                }
                if (!known) sSeenActs.add(new WeakReference<Activity>(a));
                if (sResumeLog < 12) {
                    sResumeLog++;
                    note("ENTRY_CLEANER resumed " + a.getClass().getName());
                }
                pokeDecorSync();
            } catch (Throwable ignored) {
            }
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
