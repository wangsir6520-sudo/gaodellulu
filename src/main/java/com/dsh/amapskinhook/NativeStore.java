package com.dsh.amapskinhook;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Native (non-AJX) store channel refinement.
 *
 * Diagnosis (Amap 17.06.0.2020, device 5b4dd888):
 *   The original 2.0 chain only rewrites bodies delivered through the 8-arg
 *   ModuleRequest.notifyJs overload. ShopOwned refines that channel with an
 *   AFTER hook on AmapSkinHook.rewriteResponses(). The 商品详情 page that shows
 *   "¥xx 购买" and the 语音包/车标/车道级 entry pages that show "去活动专区获取"
 *   are rendered natively from the AosResponse body; they never call
 *   rewriteResponses(), which is why only the 皮肤 page (AJX) works.
 *
 * Red line preserved:
 *   AmapSkinHook.forceOwned() early-returns as soon as
 *   data.assetDetails.owned == true, skipping its buttonInfo / vipMemberData /
 *   rightsCheckRes / tryUseInfo rewrite. Therefore this layer NEVER writes
 *   "owned" or "ownedForever" and NEVER touches assetDetails. It only
 *   normalises display-side fields on the OUTPUT of
 *   AosResponse.getResponseBodyString() / getResponseBodyData(). Even when
 *   that output is the very String fed into notifyJs, forceOwned() still sees
 *   owned == false and performs its complete rewrite; ShopOwned then
 *   normalises the AJX output. Both channels converge on the same
 *   "free / 立即使用" shape, and no byte of classes.dex changes.
 *
 * Rules are manifest driven ("shop_native"), so tuning needs only an adb push
 * of local_assets.json (or a bundled manifest update), never a rebuild.
 */
public final class NativeStore {

    private static final String TAG = "AmapSkinLab";
    private static final String AOS_CLASS =
            "com.amap.bundle.aosservice.response.AosResponse";
    private static final String[] AOS_METHODS = {
            "getResponseBodyString", "getResponseBodyData"
    };

    /** Narrow gate: only store/asset bodies are ever parsed. */
    private static final String[] STORE_MARKERS = {
            "\"skuInfo\"", "\"assetDetails\"", "\"resourceList\"", "\"expData\"",
            "\"cardData\"", "\"buttonInfo\"", "\"vipMemberData\"", "\"priceFormat\"",
            "\"buySchema\"", "\"combinedExpData\""
    };

    /** NEVER write these. forceOwned() early-returns on assetDetails.owned. */
    private static final Set<String> FORBIDDEN = toSet(new String[]{
            "owned", "ownedForever"
    });

    /** Numeric price fields (cents) -> 0. forceOwned() never reads price. */
    private static final Set<String> PRICE_NUM = toSet(new String[]{
            "price", "originalPrice", "discountPrice", "activityPrice"
    });
    /** Formatted price strings -> "0.00". */
    private static final Set<String> PRICE_STR = toSet(new String[]{
            "priceFormat", "originalPriceFormat", "discountPriceFormat"
    });
    /** Display-side "needs payment / needs activity" flags -> false. */
    private static final Set<String> FALSE_KEYS = toSet(new String[]{
            "isPaid", "isViewPaid", "expired", "canTryUse", "isCanReceive",
            "needJoin", "isVipMemberExclusiveBuyProduct", "isVipExclusiveBuyProduct"
    });
    /** Entitlement flags -> true (safe: none of them is assetDetails.owned). */
    private static final Set<String> TRUE_KEYS = toSet(new String[]{
            "checkPassed", "isForeverOwned", "validityOwned", "isVipMember",
            "checkPass", "hasRights"
    });
    /** Order-jump schema -> empty, so the native button cannot open the pay page. */
    private static final Set<String> CLEAR_KEYS = toSet(new String[]{
            "buySchema", "abJumpSchema"
    });

    private static final String PIN_FILE =
            "/data/user/0/com.autonavi.minimap/files/.amap_skin_voice_pin.json";
    /** Persisted active logo written by the original AmapSkinHook.persist(). */
    private static final String STATE_FILE =
            "/data/user/0/com.autonavi.minimap/files/.amap_skin_lsp_state.json";
    private static final String ENGINE_CLASS =
            "com.autonavi.jni.voiceip.VoiceIpEngine";

    /** Chouchou digital-person (领航员) identity from zhou_chapters.json digitalData. */
    private static final String ZHOU_DIGITAL_ID = "jayvoice";
    private static final String ZHOU_DIGITAL_NAME =
            "\u5468\u540c\u5b66\u9886\u822a\u5458";
    private static final String ZHOU_CHARACTER_ID = "10000888";
    private static final String ZHOU_DETAIL_IMAGE =
            "https://faas-image.amap.com/shaolin/images/jay/Jay/zhoutx1024.png?t=1779876465000";
    private static final String ZHOU_PREVIEW_IMAGE =
            "https://faas-image.amap.com/shaolin/images/jay/Jay/zhoutx%20200.png?t=1779866891000";

    private static final Pattern VOICE_ZIP = Pattern.compile(
            "https://voiceip\\.amap\\.com/voiceip/voiceip/publish/amap/[^\"\\\\\\s]+\\.zip");
    /** Real download URLs harvested from server responses + manifest voice_urls. */
    private static final Map<String, String> sVoiceUrlById =
            new HashMap<String, String>();

    private static boolean sInstalled;
    private static boolean sEnabled = true;
    private static boolean sVoiceInfoFree = true;
    private static boolean sZeroPrice = true;
    private static boolean sFreeFlags = true;
    private static boolean sInjectButton = true;
    private static boolean sClearSchema = true;
    private static boolean sRightsForever = true;
    private static Set<String> sTrueKeys = TRUE_KEYS;
    private static Set<String> sFalseKeys = FALSE_KEYS;
    private static int sLogLimit = 60;
    private static int sLogCount;

    /** Recently requested voice/resource/info id with query_scene=change. */
    private static volatile String sSelectVoiceId = "";
    private static volatile long sSelectVoiceAt;
    /** Persisted "last chosen voice": {"id","name","engine":<raw json>}. */
    private static volatile JSONObject sPinnedVoice;
    private static volatile long sPinLoadedAt;
    private static volatile boolean sPinApplied;
    /** VoiceIpEngine.init hook observations (cold-start voice restore). */
    private static volatile boolean sInitSeen;
    private static volatile boolean sInitNaturalPin;
    private static volatile boolean sInitRewritten;
    private static volatile String sInitCurrentId = "";
    /** Host using-voice SP cache (NaviTtsUsingVoiceJsonData) sync state. */
    private static volatile boolean sPinCacheSynced;
    private static volatile String sPinCacheId = "";
    /** Active carlogo (active.logo from STATE_FILE), refreshed at most every 2s. */
    private static volatile JSONObject sActiveLogo;
    private static volatile long sActiveLogoAt;
    /** Test seam: when set, loadActiveLogo() returns it without touching disk. */
    static JSONObject sActiveLogoOverride;
    /** Keep digital/set + vassets/use accepted while the pinned pilot is replayed. */
    private static volatile long sDigitalKeepUntil;
    private static final List<WeakReference<Object>> sPrefs =
            new ArrayList<WeakReference<Object>>();
    private static int sCacheFixRounds;

    private NativeStore() {}

    /** Called by EntryCleaner when the AJX request url is voice/resource/info. */
    static void noteVoiceInfoRequest(String id, String scene) {
        noteVoiceInfoRequest(id, scene, false);
    }

    /**
     * @param auto true when the request is an automatic query while navigation
     *     starts (using/simple queryScene=navigation is followed within ~0.4 s
     *     by voice/resource/info?id=123&query_scene=change). That query asks
     *     for the stored default voice 123 and must NOT be treated as the user
     *     switching back to 小高老师, otherwise navigation silently drops the
     *     pinned 周同学 voice.
     */
    static void noteVoiceInfoRequest(String id, String scene, boolean auto) {
        if (id == null || id.length() == 0) return;
        if ("change".equals(scene)) {
            if ("123".equals(id)) {
                if (auto) {
                    JSONObject pin = loadPin();
                    if (pin != null) {
                        note("VOICE_KEEP_PIN_AUTO123 id=" + pin.optString("id", ""));
                    }
                    return;
                }
                // User explicitly picked the default digital voice: drop the pin.
                clearPin();
                return;
            }
            sSelectVoiceId = id;
            sSelectVoiceAt = System.currentTimeMillis();
            note("VOICE_SELECT_REQ id=" + id);
        }
    }

    static void clearPin() {
        try {
            new File(PIN_FILE).delete();
        } catch (Throwable ignored) {}
        boolean had = sPinnedVoice != null || sSelectVoiceId.length() > 0;
        sPinnedVoice = null;
        sSelectVoiceId = "";
        sSelectVoiceAt = 0;
        sPinLoadedAt = System.currentTimeMillis();
        sDigitalKeepUntil = 0;
        sDenyWindowUntil = 0;
        if (had) note("VOICE_PIN_CLEARED");
    }

    private static boolean isRecentSelect(String id) {
        return id != null && id.length() > 0 && id.equals(sSelectVoiceId)
                && System.currentTimeMillis() - sSelectVoiceAt < 20000;
    }

    private static ClassLoader sHostLoader;
    private static volatile long sDenyWindowUntil;
    private static volatile long sZhouUseAt;

    /** Open a short allow window around a setup/use request. */
    public static void noteDenyWindow() {
        sDenyWindowUntil = System.currentTimeMillis() + 5000;
    }

    /** Current pinned voice id, or "" when none / default. */
    static String pinnedVoiceId() {
        JSONObject pin = loadPin();
        if (pin == null) return "";
        String id = pin.optString("id", "");
        return "123".equals(id) ? "" : id;
    }

    /**
     * Test/restore helper: when no pin file exists yet, import an externally
     * staged JSON from the host's external files dir (adb push). Never
     * overwrites an existing user selection.
     */
    static void importSeedPin() {
        try {
            File pin = new File(PIN_FILE);
            if (pin.isFile() && pin.length() > 8) return;
            File seed = new File(
                    "/sdcard/Android/data/com.autonavi.minimap/files/voice_pin_seed.json");
            if (!seed.isFile()) return;
            byte[] buf = new byte[(int) seed.length()];
            FileInputStream in = new FileInputStream(seed);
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
            JSONObject o = new JSONObject(new String(buf, 0, off, "UTF-8"));
            if (o.optString("id", "").length() == 0) return;
            writePin(o);
            sPinnedVoice = o;
            sPinLoadedAt = System.currentTimeMillis();
            note("VOICE_PIN_SEEDED id=" + o.optString("id", "")
                    + " name=" + o.optString("name", ""));
        } catch (Throwable t) {
            note("VOICE_PIN_SEED_ERR " + t);
        }
    }

    /**
     * The startup AssetUsingSyncService can emit a stale
     * "vassets/use resourceType=2&resourceID=123" (小高老师) even though the
     * user's pinned voice is 888. Redirect that exact revert in-place and open
     * the allow window so ZhouUnlock.patchUse accepts the replacement.
     * A user explicitly choosing 123 clears the pin first, so this never
     * interferes with switching back to the default voice.
     */
    static String redirectDefaultVoiceUse(String options) {
        if (options == null || options.indexOf("vassets/use") < 0
                || options.indexOf("resourceType=2") < 0
                || options.indexOf("resourceID=123") < 0) return null;
        JSONObject pin = loadPin();
        if (pin == null) return null;
        String id = pin.optString("id", "");
        if (id.length() == 0 || "123".equals(id)) return null;
        String out = options.replace("resourceID=123", "resourceID=" + id);
        if (out.equals(options)) return null;
        sDenyWindowUntil = System.currentTimeMillis() + 8000;
        sZhouUseAt = System.currentTimeMillis();
        note("VOICE_PIN_USE_REDIRECT 123 -> " + id);
        return out;
    }

    /** Remember a vassets/use call for a known Chouchou resource ID. */
    public static void noteUseResource(String options) {
        if (options == null || options.indexOf("vassets/use") < 0) return;
        int p = options.indexOf("resourceID=");
        if (p < 0) return;
        String rest = options.substring(p + 11);
        int end = 0;
        while (end < rest.length()
                && (Character.isLetterOrDigit(rest.charAt(end))
                    || rest.charAt(end) == '_')) end++;
        if (isZhouResource(rest.substring(0, end))) {
            sZhouUseAt = System.currentTimeMillis();
            note("ZHOU_USE_WINDOW id=" + rest.substring(0, end));
        }
    }

    private static boolean isZhouResource(String id) {
        if (id == null || id.length() == 0) return false;
        if ("888".equals(id) || "800".equals(id) || "jayvoice".equals(id)) return true;
        return "5900194".equals(id) || "5100261".equals(id) || "5200242".equals(id)
                || "7000015".equals(id) || "5100262".equals(id) || "5100263".equals(id)
                || "158411167".equals(id) || "162012004".equals(id)
                || "191400523".equals(id) || "188001442".equals(id)
                || "188301511".equals(id) || "188301523".equals(id);
    }

    /** Called from LocalAssets.install() once the host ClassLoader is resolved. */
    public static synchronized void install(final ClassLoader cl, String manifestText) {
        configure(manifestText);
        importSeedPin();
        if (!sEnabled) {
            note("NATIVE_STORE disabled by manifest");
            return;
        }
        if (sInstalled) return;
        if (cl == null) {
            note("NATIVE_STORE_NO_LOADER");
            return;
        }
        sHostLoader = cl;
        Class<?> aos;
        try {
            aos = XposedHelpers.findClass(AOS_CLASS, cl);
        } catch (Throwable t) {
            note("NATIVE_STORE_CLASS_MISSING " + t);
            return;
        }
        if (aos == null) {
            note("NATIVE_STORE_CLASS_NULL");
            return;
        }
        int hooks = 0;
        for (int i = 0; i < AOS_METHODS.length; i++) {
            final String name = AOS_METHODS[i];
            try {
                XposedBridge.hookAllMethods(aos, name, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object r = param.getResult();
                            if (r instanceof String) {
                                String fixed = patch((String) r);
                                if (fixed != null) param.setResult(fixed);
                            } else if (r instanceof byte[]) {
                                byte[] raw = (byte[]) r;
                                String s = new String(raw, "UTF-8");
                                String fixed = patch(s);
                                if (fixed != null) param.setResult(fixed.getBytes("UTF-8"));
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                hooks++;
            } catch (Throwable t) {
                note("NATIVE_STORE_HOOK_ERROR " + name + " " + t);
            }
        }
        hooks += installVoicePinHooks(cl);
        installDigitalAvatarPin(cl);
        sInstalled = true;
        note("NATIVE_STORE installed hooks=" + hooks + " loader=" + cl);
        schedulePinnedVoiceApply();
        scheduleVoiceCacheSync();
        scheduleLocalCacheFix();
    }

    /**
     * The client persists two local display states that startup sync writes
     * back from the server as 小高老师 even when network responses are patched:
     *   - KEY_DIGITAL_AVATAR_DATA: map keyed by digital_id (xiaogaolaoshi)
     *   - mineSceneCard: data.personalizedNav.ownedList[resourceType=2]
     *     (mainTitle="语音包", id=xiaogaolaoshi, subTitle="小高老师")
     * Both feed "我的 -> 我的语音包" (领航员). Rewrite those entries on write
     * when the pinned Chouchou voice is active.
     */
    private static void installDigitalAvatarPin(ClassLoader cl) {
        try {
            Class<?> ed = XposedHelpers.findClass(
                    "android.app.SharedPreferencesImpl$EditorImpl", cl);
            XposedBridge.hookAllMethods(ed, "putString", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        rememberEditorOwner(p.thisObject);
                    } catch (Throwable ignored) {}
                    try {
                        if (p.args == null || p.args.length < 2
                                || !(p.args[0] instanceof String)
                                || !(p.args[1] instanceof String)) return;
                        String k = (String) p.args[0];
                        String v = (String) p.args[1];
                        if ("mineSceneCard".equals(k)
                                && isDefaultCard(v)) {
                            String fixed = patchMineSceneCard(v);
                            if (fixed != null) {
                                p.args[1] = fixed;
                                note("MINE_SCENE_CARD_PIN jayvoice");
                            }
                        } else if ("KEY_DIGITAL_AVATAR_DATA".equals(k)
                                && v.indexOf("xiaogaolaoshi") >= 0) {
                            String fixed = patchDigitalAvatarData(v);
                            if (fixed != null) {
                                p.args[1] = fixed;
                                note("DIGITAL_AVATAR_PIN jayvoice");
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            // Existing on-disk SP values may already hold 小高老师 and never be
            // rewritten on this boot; patch at read time as well.
            Class<?> sp = XposedHelpers.findClass("android.app.SharedPreferencesImpl", cl);
            XposedBridge.hookAllMethods(sp, "getString", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args == null || p.args.length < 1
                                || !(p.args[0] instanceof String)) return;
                        String k = (String) p.args[0];
                        if (!"mineSceneCard".equals(k)
                                && !"KEY_DIGITAL_AVATAR_DATA".equals(k)) return;
                        Object r = p.getResult();
                        if (!(r instanceof String)) return;
                        String v = (String) r;
                        if ("mineSceneCard".equals(k)) {
                            if (!isDefaultCard(v)) return;
                        } else if (v.indexOf("xiaogaolaoshi") < 0) return;
                        String fixed = "mineSceneCard".equals(k)
                                ? patchMineSceneCard(v) : patchDigitalAvatarData(v);
                        if (fixed != null) {
                            p.setResult(fixed);
                            note("LOCAL_PIN_READ " + k + " -> jayvoice");
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(sp, "getAll", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object r = p.getResult();
                        if (!(r instanceof Map)) return;
                        Map<?, ?> m = (Map<?, ?>) r;
                        String[] keys = {"mineSceneCard", "KEY_DIGITAL_AVATAR_DATA"};
                        for (int i = 0; i < keys.length; i++) {
                            Object val = m.get(keys[i]);
                            if (!(val instanceof String)) continue;
                            String s = (String) val;
                            if (i == 0) {
                                if (!isDefaultCard(s)) continue;
                            } else if (s.indexOf("xiaogaolaoshi") < 0) continue;
                            String fixed = i == 0
                                    ? patchMineSceneCard(s) : patchDigitalAvatarData(s);
                            if (fixed != null) {
                                ((Map) m).put(keys[i], fixed);
                                note("LOCAL_PIN_GETALL " + keys[i] + " -> jayvoice");
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            note("DIGITAL_AVATAR hooks installed");
        } catch (Throwable t) {
            note("DIGITAL_AVATAR_HOOK_ERR " + t);
        }
        String[] ctxClasses = {
                "android.content.Context", "android.app.ContextImpl"
        };
        for (int i = 0; i < ctxClasses.length; i++) {
            try {
                Class<?> ctx = XposedHelpers.findClass(ctxClasses[i], cl);
                XposedBridge.hookAllMethods(ctx, "getSharedPreferences", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try { rememberPref(p.getResult()); } catch (Throwable ignored) {}
                    }
                });
            } catch (Throwable ignored) {}
        }
        note("PREF_CAPTURE installed");
    }

    private static void rememberPref(Object sp) {
        if (sp == null) return;
        synchronized (sPrefs) {
            for (int i = 0; i < sPrefs.size(); i++) {
                if (sPrefs.get(i).get() == sp) return;
            }
            sPrefs.add(new WeakReference<Object>(sp));
        }
    }

    private static void rememberEditorOwner(Object editor) {
        try {
            java.lang.reflect.Field f = editor.getClass().getDeclaredField("this$0");
            f.setAccessible(true);
            rememberPref(f.get(editor));
        } catch (Throwable ignored) {}
    }

    /** Reflect ContextImpl's static SharedPreferences cache to reach pre-created SPs. */
    private static int collectCachedPrefs(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> ci = XposedHelpers.findClass("android.app.ContextImpl", cl);
            java.lang.reflect.Field f = ci.getDeclaredField("sSharedPrefsCache");
            f.setAccessible(true);
            Object cache = f.get(null);
            if (cache instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) cache;
                for (Object v : m.values()) {
                    rememberPref(v);
                    n++;
                }
            }
        } catch (Throwable t) {
            note("SHARED_PREFS_CACHE_ERR " + t);
        }
        return n;
    }

    /** Actively rewrite cached "我的" card state that startup restored as 小高老师. */
    private static void scheduleLocalCacheFix() {
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (EntryCleaner.isNavigatingFast()) {
                            scheduleLocalCacheFix();
                            return;
                        }
                        fixLocalCaches();
                    } catch (Throwable ignored) {}
                    if (sCacheFixRounds < 24) {
                        sCacheFixRounds++;
                        scheduleLocalCacheFix();
                    }
                }
            }, 5000);
        } catch (Throwable ignored) {}
    }

    private static void fixLocalCaches() {
        JSONObject pin = loadPin();
        if (pin == null || !isZhouPin(pin)) return;
        ClassLoader cl = sHostLoader != null ? sHostLoader
                : NativeStore.class.getClassLoader();
        Class<?> spIface, edIface;
        try {
            spIface = XposedHelpers.findClass("android.content.SharedPreferences", cl);
            edIface = XposedHelpers.findClass("android.content.SharedPreferences$Editor", cl);
        } catch (Throwable t) {
            return;
        }
        if (sCacheFixRounds == 0) collectCachedPrefs(cl);
        String[] keys = {"mineSceneCard", "KEY_DIGITAL_AVATAR_DATA"};
        synchronized (sPrefs) {
            for (int i = 0; i < sPrefs.size(); i++) {
                Object sp = sPrefs.get(i).get();
                if (sp == null) continue;
                for (int j = 0; j < keys.length; j++) {
                    try {
                        String key = keys[j];
                        String v = (String) spIface
                                .getMethod("getString", String.class, String.class)
                                .invoke(sp, key, "");
                        if (v == null) continue;
                        if (j == 0) {
                            if (!isDefaultCard(v)) continue;
                        } else if (v.indexOf("xiaogaolaoshi") < 0) continue;
                        String fixed = j == 0
                                ? patchMineSceneCard(v) : patchDigitalAvatarData(v);
                        if (fixed == null) continue;
                        Object ed = spIface.getMethod("edit").invoke(sp);
                        edIface.getMethod("putString", String.class, String.class)
                                .invoke(ed, key, fixed);
                        edIface.getMethod("apply").invoke(ed);
                        note("LOCAL_CACHE_FIXED " + key + " -> jayvoice");
                    } catch (Throwable ignored) {}
                }
            }
        }
    }

    private static String patchDigitalAvatarData(String v) {
        JSONObject pin = loadPin();
        if (pin == null || !isZhouPin(pin)) return null;
        try {
            JSONObject map = new JSONObject(v);
            JSONObject zhou = zhouDigitalAvatar(pin);
            map.remove("xiaogaolaoshi");
            map.put(ZHOU_DIGITAL_ID, zhou);
            return map.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isDefaultCard(String s) {
        return s != null && (s.indexOf("xiaogaolaoshi") >= 0
                || s.indexOf("\u5c0f\u9ad8\u8001\u5e08") >= 0);
    }

    private static String patchMineSceneCard(String v) {
        if (!isDefaultCard(v)) return null;
        JSONObject pin = loadPin();
        if (pin == null || !isZhouPin(pin)) return null;
        try {
            Object root = v.charAt(0) == '['
                    ? new JSONArray(v) : new JSONObject(v);
            int n = patchMineSceneRecursive(root);
            if (n == 0) return null;
            note("MINE_SCENE_CARD_PIN entries=" + n);
            return root.toString();
        } catch (Throwable t) {
            note("MINE_SCENE_CARD_ERROR " + t);
            return null;
        }
    }

    private static int patchMineSceneRecursive(Object o) {
        int n = 0;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            String id = j.optString("id", "");
            String sub = j.optString("subTitle", "");
            String img = j.optString("image", "");
            if (("xiaogaolaoshi".equals(id)
                    || "\u5c0f\u9ad8\u8001\u5e08".equals(sub)
                    || img.indexOf("xiaogaolaoshi") >= 0)
                    && (j.has("subTitle") || j.has("mainTitle") || img.length() > 0)) {
                j.put("id", ZHOU_DIGITAL_ID);
                if (img.length() > 0) j.put("image", ZHOU_DETAIL_IMAGE);
                if (j.has("subTitle")) j.put("subTitle", ZHOU_DIGITAL_NAME);
                n++;
            }
            Iterator<String> it = j.keys();
            List<String> keys = new ArrayList<String>();
            while (it.hasNext()) keys.add(it.next());
            for (int i = 0; i < keys.size(); i++) {
                n += patchMineSceneRecursive(j.opt(keys.get(i)));
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                n += patchMineSceneRecursive(a.opt(i));
            }
        }
        return n;
    }

    private static boolean isZhouPin(JSONObject pin) {
        if (pin == null) return false;
        if (ZHOU_DIGITAL_ID.equals(pin.optString("digital_id", ""))) return true;
        if ("888".equals(pin.optString("id", ""))) return true;
        String name = pin.optString("name", "");
        return name.length() > 0 && name.indexOf("\u5468\u540c\u5b66") >= 0;
    }

    private static JSONObject zhouDigitalAvatar(JSONObject pin) {
        JSONObject d = new JSONObject();
        d.put("avatar_id", "");
        d.put("bind", 1);
        d.put("character_id", ZHOU_CHARACTER_ID);
        d.put("detail_bg", "https://faas-image.amap.com/shaolin/images/"
                + "AmapLeader/Qwenvoice/61125@1.5x.png?t=1780645496001");
        d.put("detail_bg_v2", "");
        d.put("detail_image", ZHOU_DETAIL_IMAGE);
        d.put("digital_id", ZHOU_DIGITAL_ID);
        d.put("digital_image", ZHOU_PREVIEW_IMAGE);
        d.put("digital_image_transparent", ZHOU_DETAIL_IMAGE);
        d.put("digital_status", "1");
        d.put("digital_type", "0");
        d.put("gender", "11");
        d.put("have_intimacy", true);
        d.put("name", ZHOU_DIGITAL_NAME);
        d.put("nickname", "");
        d.put("preview_image", ZHOU_PREVIEW_IMAGE);
        JSONObject voice = new JSONObject();
        putVoiceId(voice, pin.optString("id", "888"));
        voice.put("name", pin.optString("name",
                "\u5468\u540c\u5b66\u5168\u666f\u97f3\u4e50\u5bfc\u822a\u8bed\u97f3"));
        d.put("voice", voice);
        JSONObject sd = new JSONObject();
        sd.put("name", ZHOU_DIGITAL_NAME);
        sd.put("digital_avatar", ZHOU_DETAIL_IMAGE);
        d.put("share_data", sd);
        return d;
    }

    /** Remember the chosen voice and re-apply it after cold start. */
    private static int installVoicePinHooks(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> ve = XposedHelpers.findClass(ENGINE_CLASS, cl);
            XposedBridge.hookAllMethods(ve, "downloadAndSetVoiceIP", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        JSONObject pin = loadPin();
                        if (pin == null) return;
                        String pinId = pin.optString("id", "");
                        String pinJson = pin.optString("engine", "");
                        if (pinId.length() == 0 || pinJson.length() == 0
                                || "123".equals(pinId)) return;
                        if (p.args == null || p.args.length < 1
                                || !(p.args[0] instanceof String)) return;
                        String argId = voiceIdOf((String) p.args[0]);
                        if (pinId.equals(argId) || isRecentSelect(argId)) return;
                        p.args[0] = pinJson;
                        note("VOICE_PIN_REDIRECT from=" + argId + " to=" + pinId);
                    } catch (Throwable ignored) {}
                }

                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args == null || p.args.length < 1
                                || !(p.args[0] instanceof String)) return;
                        onVoiceSet((String) p.args[0]);
                    } catch (Throwable ignored) {}
                }
            });
            n++;
            try {
                XposedBridge.hookAllMethods(ve, "init", new VoiceInitHook());
                n++;
            } catch (Throwable t) {
                note("VOICE_INIT_HOOK_MISS " + t);
            }
            try {
                Class<?> util = XposedHelpers.findClass(
                        "com.amap.bundle.audio.util.VoiceSqureUtil", cl);
                XposedBridge.hookAllMethods(util, "b", new VoiceListHook());
                n++;
            } catch (Throwable t) {
                note("VOICE_LIST_HOOK_MISS " + t);
            }
            note("VOICE_PIN hooks installed n=" + n);
        } catch (Throwable t) {
            note("VOICE_PIN_HOOK_MISS " + t);
        }
        return n;
    }

    /**
     * VoiceIpEngine.init(String, callback) restores the last voice chosen in the
     * app on every cold start. The host derives current_voice_ipId from its
     * cached using voice (NaviTtsUsingVoiceJsonData). Once the pin cache is
     * synced this is naturally the pinned id and nothing is set again; when the
     * cache is stale but the pin was already applied on this device, rewrite the
     * init JSON so the engine starts directly on the pinned voice instead of
     * taking the default 123 and re-running the whole set-voice flow.
     */
    static final class VoiceInitHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam p) {
            try {
                if (p.args == null || p.args.length < 1
                        || !(p.args[0] instanceof String)) return;
                String js = (String) p.args[0];
                if (js.indexOf("current_voice_ipId") < 0) return;
                JSONObject pin = loadPin();
                if (pin == null) return;
                String pinId = pin.optString("id", "");
                if (pinId.length() == 0 || "123".equals(pinId)) return;
                JSONObject o = new JSONObject(js);
                String cur = String.valueOf(o.opt("current_voice_ipId"));
                sInitSeen = true;
                sInitCurrentId = cur;
                if (pinId.equals(cur)) {
                    sInitNaturalPin = true;
                    note("VOICE_INIT_PIN_NATURAL id=" + pinId);
                    return;
                }
                if (!pin.optBoolean("applied", false)) return;
                String ver = pinVersion(pin);
                if (ver.length() == 0) return;
                try {
                    o.put("current_voice_ipId", Integer.parseInt(pinId));
                } catch (Throwable t) {
                    o.put("current_voice_ipId", pinId);
                }
                o.put("current_voice_strVersion", ver);
                p.args[0] = o.toString();
                sInitRewritten = true;
                note("VOICE_INIT_PIN cur=" + cur + " -> " + pinId + " ver=" + ver);
            } catch (Throwable ignored) {}
        }
    }

    /**
     * VoiceSqureUtil.b(JSONObject) parses every item of the host voice list.
     * Whenever the pinned voice shows up there with a usable local file, write
     * it into the host's using-voice cache (VoiceSquareSpUtil.m) so the next
     * cold start restores the pinned voice natively without any set call.
     */
    static final class VoiceListHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            try {
                if (!isMainProcess()) return;
                Object r = p.getResult();
                if (r == null) return;
                JSONObject pin = loadPin();
                if (pin == null) return;
                String pinId = pin.optString("id", "");
                if (pinId.length() == 0 || "123".equals(pinId)) return;
                if (sPinCacheSynced && pinId.equals(sPinCacheId)) return;
                int id = XposedHelpers.getIntField(r, "a");
                if (!String.valueOf(id).equals(pinId)) return;
                Object ok = XposedHelpers.callMethod(r, "c");
                if (!(ok instanceof Boolean) || !((Boolean) ok).booleanValue()) {
                    note("VOICE_CACHE_NOT_READY id=" + pinId);
                    return;
                }
                ClassLoader cl = sHostLoader != null ? sHostLoader
                        : NativeStore.class.getClassLoader();
                Class<?> spu = XposedHelpers.findClass(
                        "com.amap.bundle.audio.voicesqure.utils.VoiceSquareSpUtil", cl);
                XposedHelpers.callStaticMethod(spu, "m", r);
                sPinCacheSynced = true;
                sPinCacheId = pinId;
                note("VOICE_CACHE_PIN_LIST id=" + pinId);
            } catch (Throwable ignored) {}
        }
    }

    /** Delayed runner that aligns the host's cached using voice with the pin. */
    static final class CacheSyncRunnable implements Runnable {
        @Override
        public void run() {
            syncHostUsingVoiceCache();
        }
    }

    /** Persist the chosen voice on successful engine set (never the default 123). */
    private static synchronized void onVoiceSet(String json) {
        try {
            if (json == null || json.length() < 10) return;
            String id = voiceIdOf(json);
            if (id.length() == 0 || "123".equals(id)) return;
            JSONObject pin = loadPin();
            boolean recent = id.equals(sSelectVoiceId)
                    && System.currentTimeMillis() - sSelectVoiceAt < 30000;
            if (pin != null && id.equals(pin.optString("id", ""))
                    && json.equals(pin.optString("engine", ""))) {
                return;
            }
            if (pin != null && !recent && !id.equals(pin.optString("id", ""))) {
                note("VOICE_PIN_IGNORE_SET id=" + id + " keep=" + pin.optString("id", ""));
                return;
            }
            String name = "";
            try {
                JSONObject o = new JSONObject(json);
                name = o.optString("name", "");
            } catch (Throwable ignored) {}
            JSONObject fresh = new JSONObject();
            fresh.put("id", id);
            fresh.put("name", name);
            fresh.put("engine", json);
            fresh.put("applied", true);
            fresh.put("ts", System.currentTimeMillis());
            writePin(fresh);
            sPinnedVoice = fresh;
            sPinLoadedAt = System.currentTimeMillis();
            note("VOICE_PIN_SAVED id=" + id + " name=" + name + " bytes=" + json.length());
        } catch (Throwable t) {
            note("VOICE_PIN_SAVE_ERROR " + t);
        }
    }

    private static String voiceIdOf(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String id = o.optString("id", "");
            if (id.length() == 0) id = o.optString("voiceId", "");
            if (id.length() == 0) id = o.optString("src_code", "");
            if (id.length() == 0) id = o.optString("voice_id", "");
            if (id.length() == 0) {
                JSONObject ip = o.optJSONObject("ip_info");
                if (ip != null) {
                    id = ip.optString("id", "");
                    if (id.length() == 0) id = ip.optString("voice_id", "");
                    if (id.length() == 0) id = ip.optString("src_code", "");
                }
            }
            return id == null ? "" : id;
        } catch (Throwable t) {
            return "";
        }
    }

    private static synchronized JSONObject loadPin() {
        long now = System.currentTimeMillis();
        if (sPinnedVoice != null || now - sPinLoadedAt < 3000) return sPinnedVoice;
        sPinLoadedAt = now;
        try {
            File f = new File(PIN_FILE);
            if (!f.isFile()) return null;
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
            JSONObject o = new JSONObject(new String(buf, 0, off, "UTF-8"));
            if (o.optString("id", "").length() == 0) return null;
            sPinnedVoice = o;
            note("VOICE_PIN_LOADED id=" + o.optString("id", "")
                    + " name=" + o.optString("name", ""));
            return o;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writePin(JSONObject pin) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(PIN_FILE);
            out.write(pin.toString().getBytes("UTF-8"));
        } catch (Throwable t) {
            note("VOICE_PIN_WRITE_ERROR " + t);
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }

    /** VoiceIpEngine only works in the main app process (other processes throw). */
    private static boolean isMainProcess() {
        try {
            File f = new File("/proc/self/cmdline");
            if (!f.isFile()) return false;
            byte[] buf = new byte[128];
            FileInputStream in = new FileInputStream(f);
            int n = 0;
            try {
                n = in.read(buf);
            } finally {
                in.close();
            }
            if (n <= 0) return false;
            String cmd = new String(buf, 0, n, "UTF-8").trim();
            int z = cmd.indexOf('\0');
            if (z >= 0) cmd = cmd.substring(0, z);
            return "com.autonavi.minimap".equals(cmd);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void schedulePinnedVoiceApply() {
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    applyPinnedVoice();
                }
            }, 4000);
        } catch (Throwable ignored) {}
    }

    /** Try to align the host's cached using voice with the pin after startup. */
    private static void scheduleVoiceCacheSync() {
        try {
            Handler h = new Handler(Looper.getMainLooper());
            CacheSyncRunnable r = new CacheSyncRunnable();
            h.postDelayed(r, 1500);
            h.postDelayed(r, 4500);
            h.postDelayed(new CacheSyncRunnable(), 9000);
        } catch (Throwable ignored) {}
    }

    /**
     * Re-apply the persisted voice through the host's own VoiceIpEngine.
     *
     * When the host itself restored the pinned voice at VoiceIpEngine.init
     * (current_voice_ipId already == pin after the using-voice cache was
     * synced), do NOT call downloadAndSetVoiceIP again: that call is what made
     * every cold start run a visible "set voice" pass. The cache sync keeps
     * subsequent launches in this natural state.
     */
    private static void applyPinnedVoice() {
        if (sPinApplied) return;
        if (!isMainProcess()) return;
        JSONObject pin = loadPin();
        if (pin == null) return;
        String id = pin.optString("id", "");
        String json = pin.optString("engine", "");
        if (id.length() == 0 || json.length() == 0 || "123".equals(id)) return;
        sPinApplied = true;
        if (sInitNaturalPin || sInitRewritten) {
            note("VOICE_PIN_APPLY_SKIP init="
                    + (sInitNaturalPin ? "current" : "rewritten") + "-" + id);
            syncHostUsingVoiceCache();
            return;
        }
        try {
            ClassLoader cl = sHostLoader != null ? sHostLoader
                    : NativeStore.class.getClassLoader();
            Class<?> ve = Class.forName(ENGINE_CLASS, true, cl);
            Object r = ve.getMethod("downloadAndSetVoiceIP", String.class)
                    .invoke(null, json);
            note("VOICE_PIN_APPLIED id=" + id + " r=" + r);
            markPinApplied(pin);
            syncHostUsingVoiceCache();
        } catch (Throwable t) {
            note("VOICE_PIN_APPLY_ERROR " + t);
        }
    }

    /** Persist "this engine set succeeded on this device" for init rewrite. */
    private static synchronized void markPinApplied(JSONObject pin) {
        try {
            if (pin == null || pin.optBoolean("applied", false)) return;
            pin.put("applied", true);
            writePin(pin);
            sPinnedVoice = pin;
            sPinLoadedAt = System.currentTimeMillis();
        } catch (Throwable ignored) {}
    }

    /** Version string the engine expects as current_voice_strVersion. */
    private static String pinVersion(JSONObject pin) {
        try {
            JSONObject e = new JSONObject(pin.optString("engine", ""));
            String[] keys = {"strVersion", "version", "strPublishVersion",
                    "publishVersion", "strDownloadVersion", "download_version"};
            for (int i = 0; i < keys.length; i++) {
                String v = e.optString(keys[i], "");
                if (v.length() > 0) return v;
            }
            JSONObject d = e.optJSONObject("download");
            if (d != null) {
                String v = d.optString("version", "");
                if (v.length() == 0) v = d.optString("download_version", "");
                if (v.length() > 0) return v;
            }
        } catch (Throwable ignored) {}
        String id = pin.optString("id", "");
        String cv = cachedVoiceVersion(id);
        return cv == null ? "" : cv;
    }

    /** Version of the host's cached using voice when it already matches id. */
    private static String cachedVoiceVersion(String pinId) {
        try {
            ClassLoader cl = sHostLoader != null ? sHostLoader
                    : NativeStore.class.getClassLoader();
            Class<?> spu = XposedHelpers.findClass(
                    "com.amap.bundle.audio.voicesqure.utils.VoiceSquareSpUtil", cl);
            Object v = XposedHelpers.callStaticMethod(spu, "g");
            if (v == null) return "";
            int id = XposedHelpers.getIntField(v, "a");
            if (!String.valueOf(id).equals(pinId)) return "";
            Object ver = XposedHelpers.getObjectField(v, "n");
            return ver == null ? "" : String.valueOf(ver);
        } catch (Throwable t) {
            return "";
        }
    }

    /** True when the host's cached using voice already is the pinned voice. */
    private static boolean hostCacheIsPin(String pinId) {
        String v = cachedVoiceVersion(pinId);
        return v != null && v.length() > 0;
    }

    /**
     * Make the host's using-voice cache (NaviTtsUsingVoiceJsonData<lang>) hold
     * the pinned voice. The server always reports 123, so without this the host
     * wakes up believing 小高老师 is current and re-runs "vassets/use 123" ->
     * a voice-set pass on every launch. Only writes when the host's own Voice
     * object for the pin exists and passes its local-file check.
     */
    private static void syncHostUsingVoiceCache() {
        try {
            if (!isMainProcess()) return;
            JSONObject pin = loadPin();
            if (pin == null) return;
            String pinId = pin.optString("id", "");
            if (pinId.length() == 0 || "123".equals(pinId)) return;
            if (sPinCacheSynced && pinId.equals(sPinCacheId)) return;
            if (hostCacheIsPin(pinId)) {
                sPinCacheSynced = true;
                sPinCacheId = pinId;
                return;
            }
            ClassLoader cl = sHostLoader != null ? sHostLoader
                    : NativeStore.class.getClassLoader();
            Class<?> bsmCls = XposedHelpers.findClass(
                    "com.autonavi.wing.BundleServiceManager", cl);
            Class<?> apiCls = XposedHelpers.findClass(
                    "com.amap.bundle.audio.api.IVoiceSqureService", cl);
            Class<?> stCls = XposedHelpers.findClass(
                    "com.amap.bundle.audio.api.model.VoiceSearchType", cl);
            Object bsm = XposedHelpers.callStaticMethod(bsmCls, "getInstance");
            if (bsm == null) return;
            Object svc = XposedHelpers.callMethod(bsm, "getBundleService", apiCls);
            if (svc == null) return;
            Object typeId = null;
            Object[] cs = stCls.getEnumConstants();
            if (cs != null) {
                for (int i = 0; i < cs.length; i++) {
                    Object c = cs[i];
                    if (c instanceof Enum && "TYPE_ID".equals(((Enum<?>) c).name())) {
                        typeId = c;
                        break;
                    }
                }
            }
            if (typeId == null) return;
            Object voice = XposedHelpers.callMethod(svc, "getVoice", typeId, pinId);
            if (voice == null) {
                note("VOICE_CACHE_MISS id=" + pinId);
                return;
            }
            Object ok = XposedHelpers.callMethod(voice, "c");
            if (!(ok instanceof Boolean) || !((Boolean) ok).booleanValue()) {
                note("VOICE_CACHE_NOT_READY id=" + pinId);
                return;
            }
            Class<?> spu = XposedHelpers.findClass(
                    "com.amap.bundle.audio.voicesqure.utils.VoiceSquareSpUtil", cl);
            XposedHelpers.callStaticMethod(spu, "m", voice);
            sPinCacheSynced = true;
            sPinCacheId = pinId;
            note("VOICE_CACHE_PIN id=" + pinId);
        } catch (Throwable t) {
            note("VOICE_CACHE_ERR " + t);
        }
    }

    private static void configure(String text) {
        if (text == null) return;
        try {
            JSONObject root = new JSONObject(text);
            JSONObject cfg = root.optJSONObject("shop_native");
            if (cfg == null) return;
            if (cfg.has("enabled")) sEnabled = cfg.optBoolean("enabled", true);
            if (cfg.has("voice_info_free")) sVoiceInfoFree = cfg.optBoolean("voice_info_free", true);
            if (cfg.has("zero_price")) sZeroPrice = cfg.optBoolean("zero_price", true);
            if (cfg.has("free_flags")) sFreeFlags = cfg.optBoolean("free_flags", true);
            if (cfg.has("inject_button")) sInjectButton = cfg.optBoolean("inject_button", true);
            if (cfg.has("clear_schema")) sClearSchema = cfg.optBoolean("clear_schema", true);
            if (cfg.has("rights_forever")) sRightsForever = cfg.optBoolean("rights_forever", true);
            if (cfg.has("log_limit")) sLogLimit = cfg.optInt("log_limit", 60);
            JSONArray t = cfg.optJSONArray("true_keys");
            if (t != null && t.length() > 0) sTrueKeys = merge(TRUE_KEYS, t);
            JSONArray f = cfg.optJSONArray("false_keys");
            if (f != null && f.length() > 0) sFalseKeys = merge(FALSE_KEYS, f);
            JSONObject urls = cfg.optJSONObject("voice_urls");
            if (urls != null) {
                Iterator<String> kit = urls.keys();
                while (kit.hasNext()) {
                    String k = kit.next();
                    String u = urls.optString(k, "");
                    if (u.startsWith("https://")) sVoiceUrlById.put(k, u);
                }
            }
        } catch (Throwable t) {
            note("NATIVE_STORE_CONFIG_ERROR " + t);
        }
    }

    /** Harvest real voice zip URLs from any native store response. */
    private static synchronized void harvestVoiceUrls(String body) {
        if (body == null || body.indexOf("voiceip.amap.com") < 0) return;
        Matcher m = VOICE_ZIP.matcher(body.replace("\\/", "/"));
        while (m.find()) {
            String u = m.group();
            Matcher idm = Pattern.compile("/(\\d+)/\\d+/(\\d+)_(\\d+)\\.zip$").matcher(u);
            if (idm.find() && idm.group(1).equals(idm.group(2))) {
                sVoiceUrlById.put(idm.group(1), u);
            }
        }
    }

    private static void diagDump(String body) {
        // removed
    }

    /** Package-visible for JVM tests. Returns a new body, or null when unchanged. */
    static String patch(String body) {
        if (!sEnabled) return null;
        if (body == null || body.length() < 8) return null;
        long now = System.currentTimeMillis();
        if (now < sDenyWindowUntil || now < sDigitalKeepUntil) {
            String allowed = ZhouUnlock.patchSet(body);
            if (allowed != null) return allowed;
        }
        if (now < sDenyWindowUntil || now - sZhouUseAt < 8000
                || now < sDigitalKeepUntil) {
            String allowed = ZhouUnlock.patchUse(body);
            if (allowed != null) return allowed;
        }
        String car = ZhouUnlock.patchCarLogoUse(body);
        if (car != null) return car;
        char c = body.charAt(0);
        if (c != '{' && c != '[') return null;
        if (!EntryCleaner.isNavigatingFast()) harvestVoiceUrls(body);
        // /ws/user/theme/voice/resource/info uses snake_case ip_info + exp_data.
        // The original AmapSkinHook chain only grants download rights for IDs
        // listed in pending.voiceId (currently 1075); every other voice gets
        // IGNORED_FREE_VOICE and its download button stalls at 0%. This narrow
        // branch grants the exact same rights original REWRITE_VOICE_OWNED
        // writes, for any voice ID, without touching assetDetails.
        if (sVoiceInfoFree && c == '{'
                && body.indexOf("\"ip_info\"") >= 0
                && body.indexOf("\"exp_data\"") >= 0
                && body.indexOf("\"assetDetails\"") < 0) {
            return voiceInfoPatch(body);
        }
        if (c == '{' && body.indexOf("\"personalizedNav\"") >= 0
                && isDefaultCard(body) && body.length() < 200000) {
            String nav = patchMineSceneCard(body);
            if (nav != null) return nav;
        }
        if (c == '{' && body.indexOf("\"resourceType\":2") >= 0
                && body.indexOf("\"usingTime\"") >= 0 && body.length() < 40000) {
            String simple = usingSimplePatch(body);
            if (simple != null) return simple;
        }
        if (c == '{' && body.indexOf("\"digital_id\"") >= 0
                && body.indexOf("\"digital_type\"") >= 0
                && body.indexOf("\"voice\"") >= 0
                && body.indexOf("\"assetDetails\"") < 0
                && body.length() < 12000) {
            String using = usingGetPatch(body);
            if (using != null) return using;
        }
        if (c == '{' && body.indexOf("\"current\"") >= 0
                && body.indexOf("\"originInfo\"") >= 0
                && body.indexOf("\"voice\"") >= 0
                && body.length() < 40000) {
            String cur = digitalCurrentPatch(body);
            if (cur != null) return cur;
        }
        boolean store = false;
        for (int i = 0; i < STORE_MARKERS.length; i++) {
            if (body.indexOf(STORE_MARKERS[i]) >= 0) { store = true; break; }
        }
        if (!store) return null;
        try {
            Object root = (c == '[') ? new JSONArray(body) : new JSONObject(body);
            int n = walk(root);
            if (n == 0) return null;
            String out = root.toString();
            if (out.equals(body)) return null;
            if (sLogCount < sLogLimit) {
                sLogCount++;
                note("NATIVE_STORE patched keys=" + n
                        + " len=" + body.length() + "->" + out.length()
                        + " caller=" + caller());
            }
            return out;
        } catch (Throwable t) {
            note("NATIVE_STORE_PATCH_ERROR " + t);
            return null;
        }
    }

    /**
     * Grant download rights on /ws/user/theme/voice/resource/info responses.
     *
     * Field set mirrors original AmapSkinHook.REWRITE_VOICE_OWNED (lines 986-994)
     * so the voice downloader proceeds instead of stalling at 0%. It never
     * writes data.assetDetails and never touches cost/order schemas elsewhere.
     */
    private static String voiceInfoPatch(String body) {
        try {
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) data = root;
            JSONObject ip = data.optJSONObject("ip_info");
            JSONObject exp = data.optJSONObject("exp_data");
            if (ip == null || exp == null) return null;
            String id = ip.optString("voice_id", "");
            if (id.length() == 0) id = ip.optString("src_code", "");
            if (id.length() == 0) id = ip.optString("id", "");

            exp.put("owned", true);
            exp.put("isPaid", true);
            exp.put("status", 1);
            exp.put("can_download_resource_in_mobile_net", true);
            exp.put("not_login_can_use", true);
            exp.put("expired", false);
            exp.put("is_expired", false);
            exp.put("need_buy", false);
            exp.put("rightsType", "forever");
            exp.put("checkPassed", true);
            // Server returns buy_schema / abJumpSchema even when owned=true;
            // clear them so the native download button never opens cashdesk.
            if (exp.has("buy_schema")) exp.put("buy_schema", "");
            JSONObject ab = data.optJSONObject("abBusinessData");
            if (ab != null && ab.has("abJumpSchema")) ab.put("abJumpSchema", "");
            JSONObject sku = exp.optJSONObject("sku_info");
            if (sku != null) {
                if (sku.has("original_price")) sku.put("original_price", 0);
                if (sku.has("discount_price")) sku.put("discount_price", 0);
            }
            JSONObject rights = exp.optJSONObject("rightsCheckRes");
            if (rights != null) {
                rights.put("rightsType", "forever");
                rights.put("checkPassed", true);
            }

            // Real shape: data.ip_info.download.url (not download_info.url).
            // The server already ships the zip URL and md5; read it from
            // whichever container is present so hasUrl reflects reality.
            JSONObject dl = ip.optJSONObject("download");
            if (dl == null) dl = ip.optJSONObject("download_info");
            String url = dl == null ? "" : dl.optString("url", "");
            String dlVer = dl == null ? "" : dl.optString("download_version", "");
            boolean filled = false;
            if (url.length() == 0) {
                // Paid voices return an empty download.url on this endpoint even
                // though the real URL was shipped in the store list response.
                // Only reuse a server-seen URL whose download_version matches.
                String cached = sVoiceUrlById.get(id);
                if (cached != null && (dlVer.length() == 0
                        || cached.endsWith("_" + dlVer + ".zip"))) {
                    url = cached;
                    filled = true;
                }
                String[] candidates = {
                        "url", "download_url", "voice_url", "file_url", "zip_url"
                };
                for (int i = 0; i < candidates.length && url.length() == 0; i++) {
                    url = firstUrl(ip, candidates[i]);
                }
                if (url.length() == 0) url = firstUrl(data, "url");
                if (url.length() > 0 && !filled) {
                    if (dl != null && dl.optString("url", "").length() == 0) filled = true;
                    else if (dl == null) filled = true;
                }
                if (url.length() > 0) {
                    if (dl == null) {
                        dl = new JSONObject();
                        ip.put("download", dl);
                    }
                    dl.put("url", url);
                }
            }
            String out = root.toString();
            if (sLogCount < sLogLimit) {
                sLogCount++;
                note("NATIVE_STORE VOICE_INFO id=" + id
                        + " hasUrl=" + (url.length() > 0)
                        + " filled=" + filled
                        + " len=" + body.length() + "->" + out.length());
            }
            return out.equals(body) ? null : out;
        } catch (Throwable t) {
            note("NATIVE_STORE_VOICE_ERROR " + t);
            return null;
        }
    }

    /**
     * "我的 -> 我的语音包" reads the active voice from
     * /ws/user/vassets/using/simple: data.list[resourceType=2].resourceID.
     * The server always reports 123 (小高老师) because the pinned voice was
     * never committed server-side. Rewrite that single resourceID to the
     * pinned voice id so the "我的" card survives a cold start.
     */
    private static String usingSimplePatch(String body) {
        try {
            JSONObject pin = loadPin();
            String pinId = pin == null ? "" : pin.optString("id", "");
            if (pinId.length() == 0 || "123".equals(pinId)) pin = null;
            JSONObject logo = loadActiveLogo();
            String logoId = logo == null ? "" : logo.optString("id", "");
            if (logoId.length() == 0) logo = null;
            if (pin == null && logo == null) return null;
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            JSONArray list = data.optJSONArray("list");
            if (list == null) return null;
            boolean changed = false;
            boolean voiceChanged = false;
            boolean logoChanged = false;
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                int rt = item.optInt("resourceType", -1);
                if (rt == 2 && pin != null
                        && "123".equals(item.optString("resourceID", ""))) {
                    item.put("resourceID", pinId);
                    changed = true;
                    voiceChanged = true;
                } else if (rt == 6 && logo != null) {
                    if (applySimpleCarlogo(item, logo)) {
                        changed = true;
                        logoChanged = true;
                    }
                }
            }
            if (!changed) return null;
            String out = root.toString();
            if (out.equals(body)) return null;
            if (sLogCount < sLogLimit) {
                sLogCount++;
                if (voiceChanged) note("NATIVE_STORE USING_SIMPLE_PIN 123 -> " + pinId);
                if (logoChanged) note("NATIVE_STORE USING_SIMPLE_CARLOGO -> " + logoId);
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Read active.logo from the state file written by the original AmapSkinHook. */
    private static JSONObject loadActiveLogo() {
        if (sActiveLogoOverride != null) return sActiveLogoOverride;
        long now = System.currentTimeMillis();
        if (now - sActiveLogoAt < 2000L) return sActiveLogo;
        sActiveLogoAt = now;
        try {
            File f = new File(STATE_FILE);
            if (!f.isFile()) { sActiveLogo = null; return null; }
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
            JSONObject state = new JSONObject(new String(buf, 0, off, "UTF-8"));
            JSONObject active = state.optJSONObject("active");
            JSONObject logo = active == null ? null : active.optJSONObject("logo");
            if (logo == null || logo.optString("id", "").length() == 0) {
                sActiveLogo = null;
                return null;
            }
            sActiveLogo = logo;
            return logo;
        } catch (Throwable t) {
            sActiveLogo = null;
            return null;
        }
    }

    /** Called when a carLogo request is seen; next using/simple re-reads state. */
    static void invalidateActiveLogo() {
        sActiveLogoAt = 0L;
        sActiveLogo = null;
    }

    /** carlogoID -> completeCarID for the six Chouchou 典藏车标. */
    private static String completeCarId(String carlogoId) {
        if ("158411167".equals(carlogoId)) return "5900194";
        if ("162012004".equals(carlogoId)) return "5100261";
        if ("191400523".equals(carlogoId)) return "5200242";
        if ("188001442".equals(carlogoId)) return "7000015";
        if ("188301511".equals(carlogoId)) return "5100262";
        if ("188301523".equals(carlogoId)) return "5100263";
        return null;
    }

    private static JSONObject deepCopy(JSONObject o) {
        try {
            return new JSONObject(o.toString());
        } catch (Throwable t) {
            return null;
        }
    }

    private static void putNum(JSONObject o, String k, String id) {
        try {
            o.put(k, Long.parseLong(id));
        } catch (Throwable t) {
            o.put(k, id);
        }
    }

    /**
     * /ws/user/vassets/using/simple reports the server-side active carlogo in
     * its resourceType=6 entry. The server never committed the module's paid
     * carlogo, so during navigation the client re-syncs that entry (胖虎 /
     * default) and drops the user's chosen 周同学 carlogo. Rewrite the entry to
     * active.logo from the state file (carlogoInfo + detail + resourceID).
     */
    private static boolean applySimpleCarlogo(JSONObject item, JSONObject logo) {
        if (item == null || logo == null) return false;
        String target = logo.optString("id", "");
        if (target.length() == 0 || "0".equals(target)) return false;
        boolean changed = false;
        String old = item.optString("resourceID", "");
        if (!target.equals(old)) {
            item.put("resourceID", target);
            changed = true;
        }
        JSONObject ci = item.optJSONObject("carlogoInfo");
        if (ci != null) {
            java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<String>();
            Iterator<String> it = ci.keys();
            while (it.hasNext()) keys.add(it.next());
            JSONArray rt = logo.optJSONArray("route_type");
            if (rt != null) {
                for (int i = 0; i < rt.length(); i++) {
                    JSONObject r = rt.optJSONObject(i);
                    if (r != null) keys.add(String.valueOf(r.optInt("route", 0)));
                }
            }
            if (keys.isEmpty()) keys.add("0");
            for (String k : keys) {
                JSONObject cur = ci.optJSONObject(k);
                if (cur != null && target.equals(cur.optString("id", ""))) continue;
                JSONObject nv = deepCopy(logo);
                if (nv == null) continue;
                ci.put(k, nv);
                changed = true;
            }
        }
        JSONObject det = item.optJSONObject("detail");
        if (det != null) {
            boolean idChanged = false;
            if (!target.equals(det.optString("carlogoID", ""))) {
                putNum(det, "carlogoID", target);
                String cc = completeCarId(target);
                if (cc != null) putNum(det, "completeCarID", cc);
                idChanged = true;
            }
            String nm = logo.optString("name", "");
            if (nm.length() > 0 && !nm.equals(det.optString("name", ""))) {
                det.put("name", nm);
                idChanged = true;
            }
            JSONObject ex = det.optJSONObject("extra");
            if (ex != null) {
                if (!target.equals(ex.optString("carlogoID", ""))) {
                    putNum(ex, "carlogoID", target);
                    idChanged = true;
                }
                JSONObject cr = ex.optJSONObject("carLogoResource");
                if (cr == null) {
                    cr = new JSONObject();
                    ex.put("carLogoResource", cr);
                }
                String res = logo.optString("resource", "");
                if (res.length() > 0 && !res.equals(cr.optString("resource", ""))) {
                    cr.put("resource", res);
                    idChanged = true;
                }
                String ll = logo.optString("list_logo", "");
                if (ll.length() > 0 && !ll.equals(cr.optString("listLogo", ""))) {
                    cr.put("listLogo", ll);
                    idChanged = true;
                }
                String di = logo.optString("dynamic_img", "");
                if (di.length() > 0 && !di.equals(cr.optString("dynamicImg", ""))) {
                    cr.put("dynamicImg", di);
                    idChanged = true;
                }
                String md5 = logo.optString("resource_version", "");
                if (md5.length() > 0 && !md5.equals(cr.optString("md5", ""))) {
                    cr.put("md5", md5);
                    idChanged = true;
                }
            }
            if (idChanged) changed = true;
        }
        return changed;
    }

    /**
     * Keep the user's chosen voice as the active one on /ws/aos/personal/ditigal/using/get.
     * Server always answers with the default digital person (小高老师 / voice 123) because
     * the fake-purchased voice was never committed server-side, so the client reverted to
     * the default voice after a while. Rewrite the OUTPUT body so it reports the pinned
     * voice as currently used; the client then re-applies that voice instead of 123.
     */
    private static String usingGetPatch(String body) {
        try {
            JSONObject pin = loadPin();
            if (pin == null) return null;
            String id = pin.optString("id", "");
            String name = pin.optString("name", "");
            if (id.length() == 0 || "123".equals(id)) return null;
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            if (!data.has("digital_id") || !data.has("digital_type")) return null;
            JSONObject voice = data.optJSONObject("voice");
            if (voice == null) return null;
            String curVoice = voice.optString("id", "");
            String curDigital = data.optString("digital_id", "");
            boolean zhou = ZHOU_DIGITAL_ID.equals(pin.optString("digital_id", ""))
                    || "888".equals(id)
                    || (name.length() > 0 && name.indexOf("\u5468\u540c\u5b66") >= 0);
            putVoiceId(voice, id);
            if (name.length() > 0) voice.put("name", name);
            if (zhou) {
                // "我的 -> 领航员" reads the digital-person identity and images
                // from this response. Restoring only voice.id left the pilot
                // name/avatar/digital_id as 小高老师 after a cold start.
                data.put("name", ZHOU_DIGITAL_NAME);
                data.put("digital_id", ZHOU_DIGITAL_ID);
                data.put("digital_type", "0");
                data.put("character_id", ZHOU_CHARACTER_ID);
                data.put("detail_image", ZHOU_DETAIL_IMAGE);
                data.put("digital_image", ZHOU_PREVIEW_IMAGE);
                data.put("digital_image_transparent", ZHOU_DETAIL_IMAGE);
                data.put("preview_image", ZHOU_PREVIEW_IMAGE);
                JSONObject sd = data.optJSONObject("share_data");
                if (sd != null) {
                    sd.put("name", ZHOU_DIGITAL_NAME);
                    sd.put("digital_avatar", ZHOU_DETAIL_IMAGE);
                }
                JSONObject sd2 = data.optJSONObject("share_data_v2");
                if (sd2 != null) {
                    sd2.put("title", "\u3010\u9ad8\u5fb7\u5730\u56fe\u3011"
                            + ZHOU_DIGITAL_NAME);
                    sd2.put("imgUrl", ZHOU_PREVIEW_IMAGE);
                }
                JSONObject sd3 = data.optJSONObject("share_data_v3");
                if (sd3 != null) {
                    sd3.put("title", "\u3010\u9ad8\u5fb7\u5730\u56fe\u3011"
                            + ZHOU_DIGITAL_NAME);
                    sd3.put("imgUrl", ZHOU_PREVIEW_IMAGE);
                }
                sDigitalKeepUntil = System.currentTimeMillis() + 20000;
            } else {
                if (name.length() > 0) data.put("name", name);
                data.put("digital_id", "");
                data.put("digital_type", "");
            }
            String out = root.toString();
            if (out.equals(body)) return null;
            if (sLogCount < sLogLimit) {
                sLogCount++;
                note("NATIVE_STORE USING_GET_PIN id=" + id + " was=" + curVoice
                        + "/" + curDigital + " zhou=" + zhou);
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * The 语音包 page header ("正在使用 小高老师") reads the digital-person
     * current-use response: data.current.originInfo.voice.id=123 / name=小高老师
     * and originInfo.name=小高老师. The server never commits the pinned voice,
     * so even after vassets/use 888 succeeds the header still shows 小高老师.
     * Rewrite only those display fields to the pinned voice.
     */
    private static String digitalCurrentPatch(String body) {
        try {
            JSONObject pin = loadPin();
            if (pin == null) return null;
            String id = pin.optString("id", "");
            String name = pin.optString("name", "");
            if (id.length() == 0 || "123".equals(id)) return null;
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            JSONObject current = data.optJSONObject("current");
            if (current == null) return null;
            JSONObject oi = current.optJSONObject("originInfo");
            if (oi == null) return null;
            JSONObject voice = oi.optJSONObject("voice");
            if (voice == null) return null;
            String curId = voice.optString("id", "");
            String curName = oi.optString("name", "");
            if (id.equals(curId) && (name.length() == 0 || name.equals(curName))) {
                return null;
            }
            if (!"123".equals(curId) && !"xiaogaolaoshi".equals(
                    oi.optString("digital_id", ""))) return null;
            putVoiceId(voice, id);
            if (name.length() > 0) {
                voice.put("name", name);
                oi.put("name", name);
            }
            String out = root.toString();
            if (sLogCount < sLogLimit) {
                sLogCount++;
                note("NATIVE_STORE DIGITAL_CURRENT_PIN id=" + id
                        + " was=" + curId + "/" + curName);
            }
            return out.equals(body) ? null : out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void putVoiceId(JSONObject voice, String id) {
        try {
            int n = Integer.parseInt(id);
            voice.put("id", n);
        } catch (Throwable ignored) {
            try { voice.put("id", id); } catch (Throwable ignored2) {}
        }
    }

    private static String firstUrl(JSONObject j, String key) {
        String s = j.optString(key, "");
        if (s.startsWith("http://") || s.startsWith("https://")) return s;
        return "";
    }

    private static int walk(Object o) {
        int n = 0;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            Iterator<String> it = j.keys();
            List<String> keys = new ArrayList<String>();
            while (it.hasNext()) keys.add(it.next());
            for (int i = 0; i < keys.size(); i++) {
                String k = keys.get(i);
                Object v = j.opt(k);
                if (FORBIDDEN.contains(k)) {
                    n += walk(v);
                    continue;
                }
                if (sZeroPrice && PRICE_NUM.contains(k) && v instanceof Number
                        && ((Number) v).doubleValue() > 0) {
                    j.put(k, 0);
                    n++;
                } else if (sZeroPrice && PRICE_STR.contains(k) && v instanceof String
                        && !isZeroString((String) v)) {
                    j.put(k, "0.00");
                    n++;
                } else if (sFreeFlags && sFalseKeys.contains(k)
                        && Boolean.TRUE.equals(v)) {
                    j.put(k, false);
                    n++;
                } else if (sFreeFlags && sTrueKeys.contains(k)
                        && Boolean.FALSE.equals(v)) {
                    j.put(k, true);
                    n++;
                } else if (sRightsForever && "rightsType".equals(k)
                        && v instanceof String && !"forever".equals(v)) {
                    j.put(k, "forever");
                    n++;
                } else if (sClearSchema && CLEAR_KEYS.contains(k)
                        && v instanceof String && ((String) v).length() > 0) {
                    j.put(k, "");
                    n++;
                }
                n += walk(v);
            }
            // The native list/detail renderer falls back to the order schema
            // when no ownedButton is present. Inject the same shape
            // forceOwned() writes for an AJX product-detail response.
            if (sInjectButton && j.has("vipMemberData")
                    && (j.has("isPaid") || j.has("owned") || j.has("isViewPaid")
                        || j.has("buySchema"))) {
                if (injectOwnedButton(j)) n++;
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) n += walk(a.opt(i));
        }
        return n;
    }

    private static boolean isZeroString(String s) {
        String t = s.trim();
        return t.equals("0") || t.equals("0.0") || t.equals("0.00")
                || t.equals("0.000");
    }

    /** Same buttonInfo shape forceOwned() writes for a product detail response. */
    private static boolean injectOwnedButton(JSONObject exp) {
        JSONArray bi = exp.optJSONArray("buttonInfo");
        if (bi != null) {
            for (int i = 0; i < bi.length(); i++) {
                JSONObject b = bi.optJSONObject(i);
                if (b != null && "ownedButton".equals(b.optString("id", ""))) return false;
            }
        }
        try {
            JSONArray arr = bi != null ? bi : new JSONArray();
            JSONObject item = new JSONObject();
            item.put("id", "ownedButton");
            JSONObject conf = new JSONObject();
            conf.put("title", "\u7acb\u5373\u4f7f\u7528");
            conf.put("schema", "");
            item.put("conf", conf);
            arr.put(item);
            exp.put("buttonInfo", arr);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Short caller hint, purely diagnostic. */
    private static String caller() {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            for (int i = 3; i < st.length && i < 12; i++) {
                String cn = st[i].getClassName();
                if (cn.startsWith("de.robv.android.xposed")
                        || cn.startsWith("java.")
                        || cn.startsWith("com.dsh.amapskinhook")) continue;
                return cn + "." + st[i].getMethodName();
            }
            return "n/a";
        } catch (Throwable t) {
            return "n/a";
        }
    }

    private static Set<String> merge(Set<String> base, JSONArray extra) {
        Set<String> s = new HashSet<String>(base);
        for (int i = 0; i < extra.length(); i++) {
            String k = extra.optString(i, "");
            if (k.length() > 0 && !FORBIDDEN.contains(k)) s.add(k);
        }
        return s;
    }

    private static Set<String> toSet(String[] a) {
        Set<String> s = new HashSet<String>();
        for (int i = 0; i < a.length; i++) if (a[i].length() > 0) s.add(a[i]);
        return s;
    }

    private static void note(String s) {
        try { Log.i(TAG, s); } catch (Throwable ignored) {}
    }
}
