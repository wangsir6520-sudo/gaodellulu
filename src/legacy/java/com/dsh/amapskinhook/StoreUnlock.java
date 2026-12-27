package com.dsh.amapskinhook;

import android.util.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Broad, defensive unlock layer for Amap 17.06.0.2020 skin store / VIP / feed.
 *
 * Unlike AmapSkinHook and LocalVip, this class never edits their smali callbacks.
 * It installs its own independent hooks on the AJX response paths and on
 * SharedPreferences read paths, with type-preserving rewrites and hard limits.
 */
public final class StoreUnlock {
    private static final String TAG = "AmapSkinLab";
    private static final long VIP_EXPIRE_MS = 4102444800000L; // 2100-01-01
    private static final int MAX_DEPTH = 10;
    private static final int MAX_NODES = 8000;

    private static final String[] RESP_CLASSES = HookSpec.AJX_REQUEST_CLASSES;
    private static final String[] RESP_METHODS = HookSpec.AJX_RESPONSE_METHODS;

    private static final String[] PAYLOAD_MARKERS = {
            "owned", "Owned", "rightsCheckRes", "skuInfo", "assetDetails",
            "buttonInfo", "isPaid", "payStatus", "payState", "needPay",
            "expired", "vip", "Vip", "VIP", "member", "Member",
            "guessLike", "youMayLike", "\u731c\u4f60\u559c\u6b22",
            // Amap 17.06 activity/store page button + membership-state literals.
            "\u53bb\u6d3b\u52a8\u4e13\u533a\u83b7\u53d6", "\u7acb\u5373\u8d2d\u4e70",
            "\u5f00\u901a\u4f1a\u5458", "\u7acb\u5373\u5f00\u901a", "\u8ba2\u9605",
            "vipStatus", "memberStatus", "vipInfo", "memberInfo", "isMember",
            // Amap 17.06 voice / resource store wording variants + payload keys.
            "\u53bb\u6d3b\u52a8\u533a\u83b7\u53d6", "\u53bb\u6d3b\u52a8\u533a",
            "\u6d3b\u52a8\u4e13\u533a", "\u6d3b\u52a8\u533a",
            "\u7acb\u5373\u83b7\u53d6", "\u53bb\u9886\u53d6", "\u7acb\u5373\u9886\u53d6",
            "\u514d\u8d39\u9886\u53d6", "\u53bb\u5f00\u901a",
            "price", "Price", "\u00a5", "\uffe5",
            "voiceList", "voiceDetail", "voiceItem", "voiceInfo", "voiceStore",
            "\u8bed\u97f3\u5305", "useStatus", "ownedStatus", "buyStatus", "saleStatus",
            "isLocked", "locked", "resourceList", "resList", "productList"
    };

    private static final String[] TRUE_KEYS = {
            "owned", "ownedForever", "isForeverOwned", "validityOwned",
            "checkPassed", "isPaid", "isVip", "isVipUser", "hasVip",
            "vip", "vipFlag", "unlocked", "purchased", "buyed", "canUse",
            "hasRight", "rightOwned", "isOwned", "foreverOwned", "paid",
            "isMember", "hasMember", "vipStatus", "memberStatus",
            "hasVipRight", "hasPrivilege", "isVipValid", "isOwn",
            "isUse", "canUse", "isCanUse", "usable", "isUsable", "isBought",
            "hasBought", "isOpen", "isActive", "ownedStatus", "buyStatus",
            "saleStatus", "useStatus"
    };

    private static final String[] FALSE_KEYS = {
            "expired", "isExpired", "needPay", "needPurchase", "canTryUse",
            "isCanReceive", "isFreeTrial", "needBuy", "showPay", "payRequired",
            "isLocked", "locked", "needGet", "needActivity", "forbid", "disabled",
            "canNotUse", "notOwned", "noRight", "needUnlock"
    };

    private static final String[] VIP_LEVEL_KEYS = {
            "vipLevel", "vipType", "level", "memberLevel", "userVipLevel", "vipGrade"
    };

    private static final String[] VIP_EXPIRE_KEYS = {
            "vipExpireTime", "expireTime", "endTime", "validEndTime", "vipEndTime"
    };

    private static final String[] FEED_KEYS = {
            "guessLike", "youMayLike", "guessYouLike", "recommendList", "recommendModule"
    };

    private static final String[] SP_CLASSES = HookSpec.SP_IMPL_CLASSES;

    private static int sNodes;
    private static int sHitCount;

    private StoreUnlock() {}

    public static void install(ClassLoader cl, Config cfg) {
        if (cl == null || cfg == null) return;
        try {
            // IMPORTANT: do NOT hook the host's fetch / notifyJs / formatMockData /
            // AosResponse.getResponseBodyString here. AmapSkinHook (the original,
            // proven crack) rewrites the raw body in notifyJs BEFORE-hookedMethod;
            // forceOwned() returns early when assetDetails.owned is already true.
            // Patching the raw AOS body first made forceOwned skip buttonInfo,
            // vipMemberData and rightsCheckRes -> "need to purchase" + no VIP.
            // All response rewriting is therefore chained AFTER the original
            // module's own rewriteResponses() via VipBridge.
            hookSafely(findClass("android.app.SharedPreferencesImpl", cl), "getBoolean", new SpBoolHook());
            hookSafely(findClass("android.app.SharedPreferencesImpl", cl), "getInt", new SpIntHook());
            hookSafely(findClass("android.app.SharedPreferencesImpl", cl), "getLong", new SpLongHook());
            hookSafely(findClass("android.app.SharedPreferencesImpl", cl), "getString", new SpStringHook());
            hookSafely(findClass("android.app.SharedPreferencesImpl$EditorImpl", cl), "putString", new SpPutHook());
            HookProbe.probeClasses(HookSpec.VIP_STATE_CLASSES, cl);
            VipBridge.install();
            // BASELINE (early working builds): the ONLY response rewrite is the
            // AFTER hook on AmapSkinHook.rewriteResponses installed by
            // VipBridge. Do NOT add hooks on HttpResponse / AosResponse /
            // notifyJs / notifyResponse / fetch / formatMockData here:
            // forceOwned() returns early when data.assetDetails.owned is true,
            // and any pre-emptive rewrite of the raw body suppresses the
            // buttonInfo / vipMemberData / rightsCheckRes rewrite. Every
            // "extra channel" added after 2.0.2 re-triggered that regression.
            note("STORE_UNLOCK installed");
        } catch (Throwable t) {
            err("STORE_UNLOCK_INSTALL_ERROR", t);
        }
    }

    /**
     * Fallback for AJX responses the original 8-arg notifyJs path never sees.
     * AmapSkinHook only rewrites notifyJs(JsFunctionCallback, I, I, String,
     * String, I, String, String) with the body in args[3]; the 7-arg overload
     * notifyJs(JsFunctionCallback, I, I, J, I, String, String) used by
     * ModuleRequest$AjxBinaryCallback (binaryFetch) keeps its body in args[5]
     * and previously passed through untouched. It is NOT handled by
     * AmapSkinHook.forceOwned(), so assetDetails payloads are processed here as
     * well (forceOwnedData() replicates that rewrite in Java).
     */
    private static void hookOtherNotifyJs(ClassLoader cl) {
        Class<?> mr = findClass("com.autonavi.minimap.ajx3.modules.net.ModuleRequest", cl);
        if (mr == null) return;
        try {
            XposedBridge.hookAllMethods(mr, "notifyJs", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object[] args = param.args;
                        if (args == null || args.length == 0) return;
                        if (args.length == 8 && args[3] instanceof String) return;
                        for (int i = 0; i < args.length; i++) {
                            Object a = args[i];
                            if (!(a instanceof String)) continue;
                            String s = (String) a;
                            if (s.length() < 12 || s.charAt(0) != '{') continue;
                            String fixed = patchFinal(s);
                            if (fixed != null && !fixed.equals(s)) {
                                args[i] = fixed;
                                hit("notifyJs.arg" + i);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            note("STORE_UNLOCK notifyJs fallback hooked");
        } catch (Throwable t) {
            err("STORE_UNLOCK_NOTIFYJS_ERROR", t);
        }
    }

    /**
     * XHR / XMLHttpRequest channel (Amap 17.06 ModuleRequest.sendHttp ->
     * ModuleRequest$a.onSuccess -> notifyResponse(JsFunctionCallback, int,
     * JSONObject headers, String body, int errCode, String errMsg)).
     * The whole newer AJX store front-end (voice packs, car logos, activity
     * zone bundles) fetches its JSON through this channel, which neither
     * AmapSkinHook nor the 8-arg notifyJs hook ever sees. The response body is
     * the first JSON-looking String argument (args[3]) and is rewritten here
     * before notifyResponse packs it into {statusCode, headers, body} and hands
     * it to JS.
     */
    private static void hookNotifyResponse(ClassLoader cl) {
        Class<?> mr = findClass("com.autonavi.minimap.ajx3.modules.net.ModuleRequest", cl);
        if (mr == null) return;
        try {
            XposedBridge.hookAllMethods(mr, "notifyResponse", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object[] args = param.args;
                        if (args == null) return;
                        for (int i = 0; i < args.length; i++) {
                            Object a = args[i];
                            if (!(a instanceof String)) continue;
                            String s = (String) a;
                            if (s.length() < 12) continue;
                            char c = s.charAt(0);
                            if (c != '{' && c != '[') continue;
                            String fixed = patchFinal(s);
                            if (fixed != null && !fixed.equals(s)) {
                                args[i] = fixed;
                                hit("notifyResponse.arg" + i);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            note("STORE_UNLOCK notifyResponse hooked");
        } catch (Throwable t) {
            err("STORE_UNLOCK_NOTIFYRESP_ERROR", t);
        }
    }

    private static Class<?> findClass(String name, ClassLoader cl) {
        try { return XposedHelpers.findClass(name, cl); } catch (Throwable t) { return null; }
    }

    /* ------------------------------------------------------------------ */
    /* Transport layers: Amap's own HTTP response objects.                 */
    /*                                                                     */
    /* The AJX module hooks above only see pages that call ModuleRequest.  */
    /* The redesigned 17.06 storefront (voice packs / car logos /          */
    /* lane-level skins) fetches its JSON elsewhere - AOS responses        */
    /* (com.autonavi.core.network.inter.response.HttpResponse) and okhttp  */
    /* - so the same rewrite is also applied at the response-object level. */
    /* Payloads that belong to the legacy skin chain (assetDetails /       */
    /* vipMemberData) are deliberately left untouched here so the original */
    /* AmapSkinHook.forceOwned() / rewriteResponses() keeps doing its job. */
    /* ------------------------------------------------------------------ */

    private static void hookHttpLayers(ClassLoader cl) {
        Class<?> hr = findClass("com.autonavi.core.network.inter.response.HttpResponse", cl);
        if (hr != null) {
            try {
                XposedBridge.hookAllMethods(hr, "getResponseBodyString", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object r = param.getResult();
                        if (!(r instanceof String)) return;
                        String fixed = patchHttpBody((String) r);
                        if (fixed != null) { param.setResult(fixed); hit("http.str"); }
                    }
                });
                XposedBridge.hookAllMethods(hr, "getResponseBodyData", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object r = param.getResult();
                        if (!(r instanceof byte[])) return;
                        byte[] fixed = patchHttpBytes((byte[]) r);
                        if (fixed != null) { param.setResult(fixed); hit("http.bytes"); }
                    }
                });
                note("STORE_UNLOCK http response hooked");
            } catch (Throwable t) {
                err("STORE_UNLOCK_HTTP_ERROR", t);
            }
        }
        Class<?> ao = findClass("com.amap.bundle.aosservice.response.AosResponse", cl);
        if (ao != null) {
            try {
                XposedBridge.hookAllMethods(ao, "getResponseBodyData", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object r = param.getResult();
                        if (!(r instanceof byte[])) return;
                        byte[] fixed = patchHttpBytes((byte[]) r);
                        if (fixed != null) { param.setResult(fixed); hit("aos.bytes"); }
                    }
                });
            } catch (Throwable t) {
                err("STORE_UNLOCK_AOS_ERROR", t);
            }
        }
        Class<?> ok = findClass("okhttp3.ResponseBody", cl);
        if (ok != null) {
            try {
                XposedBridge.hookAllMethods(ok, "string", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object r = param.getResult();
                        if (!(r instanceof String)) return;
                        String fixed = patchHttpBody((String) r);
                        if (fixed != null) { param.setResult(fixed); hit("okhttp.str"); }
                    }
                });
                note("STORE_UNLOCK okhttp hooked");
            } catch (Throwable t) {
                err("STORE_UNLOCK_OKHTTP_ERROR", t);
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Native Java voice / theme store (classes4.dex, not AJX / notifyJs). */
    /*                                                                     */
    /* VoiceRequestManager.b() -> IHttpService.sendAos(                    */
    /*     AosRequest("/ws/user/theme/voice/resource/info"), callback)     */
    /* VoiceRequestManager$a.onSuccess(Response) -> ResponseBody           */
    /*     .getByteData() -> new JSONObject(String) -> data.ip_info /      */
    /*     data.exp_data -> VoiceSqureUtil.b(JSONObject)                   */
    /* VoiceRequestManager.a(JSONArray) -> parseVoiceInfoArray             */
    /*   entries carry voiceInfo / expData / ipUserInfo / uid              */
    /*                                                                     */
    /* AmapSkinHook.forceOwned() only matches the product-detail shape      */
    /* (assetDetails + skuInfo + expData), so none of these fields are      */
    /* covered by the original module.                                     */
    /* ------------------------------------------------------------------ */
    private static void hookVoiceStore(ClassLoader cl) {
        Class<?> vrm = findClass(
                "com.amap.bundle.audio.voicesqure.request.VoiceRequestManager", cl);
        if (vrm != null) {
            try {
                XposedBridge.hookAllMethods(vrm, "a", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object[] args = param.args;
                            if (args == null) return;
                            for (int i = 0; i < args.length; i++) {
                                if (args[i] instanceof JSONArray) {
                                    if (patchJsonArray((JSONArray) args[i])) hit("voice.array");
                                } else if (args[i] instanceof JSONObject) {
                                    if (patchJsonObject((JSONObject) args[i])) hit("voice.object");
                                } else if (args[i] instanceof String) {
                                    String fixed = patchHttpBody((String) args[i]);
                                    if (fixed != null) { args[i] = fixed; hit("voice.string"); }
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                note("STORE_UNLOCK voice array hooked");
            } catch (Throwable t) {
                err("STORE_UNLOCK_VOICE_ARRAY_ERROR", t);
            }
        }
        Class<?> vsu = findClass("com.amap.bundle.audio.util.VoiceSqureUtil", cl);
        if (vsu != null) {
            try {
                XposedBridge.hookAllMethods(vsu, "b", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object[] args = param.args;
                            if (args != null && args.length > 0 && args[0] instanceof JSONObject) {
                                if (patchJsonObject((JSONObject) args[0])) hit("voice.ipinfo");
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                note("STORE_UNLOCK voice ipinfo hooked");
            } catch (Throwable t) {
                err("STORE_UNLOCK_VOICE_IPINFO_ERROR", t);
            }
        }
        // com.amap.network.api.http.response.ResponseBody is abstract; its only
        // implementation delegates to HttpResponse.getResponseBodyData(). Hook
        // the concrete adapter as well so the byte[] is rewritten regardless of
        // how the delegate method is dispatched on this ROM.
        Class<?> ra = findClass("com.amap.network.http.response.ResponseAdapter$a", cl);
        if (ra != null) {
            try {
                XposedBridge.hookAllMethods(ra, "getByteData", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object r = param.getResult();
                        if (!(r instanceof byte[])) return;
                        byte[] fixed = patchHttpBytes((byte[]) r);
                        if (fixed != null) { param.setResult(fixed); hit("adapter.bytes"); }
                    }
                });
                XposedBridge.hookAllMethods(ra, "getStringData", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object r = param.getResult();
                        if (!(r instanceof String)) return;
                        String fixed = patchHttpBody((String) r);
                        if (fixed != null) { param.setResult(fixed); hit("adapter.str"); }
                    }
                });
                note("STORE_UNLOCK response adapter hooked");
            } catch (Throwable t) {
                err("STORE_UNLOCK_ADAPTER_ERROR", t);
            }
        }
    }

    /** In-place rewrite of a JSONArray of store assets. */
    private static boolean patchJsonArray(JSONArray a) {
        if (a == null) return false;
        boolean changed = false;
        for (int i = 0; i < a.length() && i < 500; i++) {
            Object o = a.opt(i);
            if (o instanceof JSONObject) changed |= patchJsonObject((JSONObject) o);
            else if (o instanceof JSONArray) changed |= patchJsonArray((JSONArray) o);
        }
        return changed;
    }

    /** Shared guard for transport-level bodies. Legacy skin payloads are skipped. */
    private static String patchHttpBody(String s) {
        if (s == null) return null;
        int n = s.length();
        if (n < 12 || n > 400000) return null;
        char c = s.charAt(0);
        int i = 0;
        while (i < n && (c == ' ' || c == '\n' || c == '\r' || c == '\t')) {
            i++;
            if (i >= n) return null;
            c = s.charAt(i);
        }
        if (c != '{' && c != '[') return null;
        // Legacy skin payloads are still owned by AmapSkinHook.forceOwned().
        // Never run the full rewrite here: setting data.assetDetails.owned
        // early makes forceOwned() return before buttonInfo / vipMemberData /
        // rightsCheckRes are patched. But DO unlock every backpack array -
        // the original module only injects the single "lulu" entry, which is
        // exactly why "only lulu works" on the homepage skin list.
        if (s.indexOf("assetDetails") >= 0 || s.indexOf("vipMemberData") >= 0) {
            return patchOwnedOnly(s.substring(i));
        }
        // The 17.06 storefront uses snake_case keys (ip_info / exp_data /
        // own_status) and front-end constant button labels, so the old
        // buttonInfo / FINAL_MARKERS pre-filter silently skipped it.
        if (!hasStoreHint(s)) return null;
        sample("http", s);
        return patchFinal(s);
    }

    /**
     * Transport-level pass that ONLY unlocks backpack arrays. It deliberately
     * skips forceOwnedData / rewriteObject / rewriteStoreObject so the original
     * AmapSkinHook.forceOwned() still sees the untouched raw body and performs
     * its own buttonInfo / vipMemberData / rightsCheckRes rewrite afterwards.
     */
    public static String patchOwnedOnly(String s) {
        if (s == null || s.length() < 12 || s.length() > 400000) return null;
        try {
            char c = s.charAt(0);
            Object root;
            if (c == '{') root = new JSONObject(s);
            else if (c == '[') root = new JSONArray(s);
            else return null;
            sProtectLegacy = true;
            boolean changed = ownStoreArrays(root);
            sProtectLegacy = false;
            if (!changed) return null;
            String out = root.toString();
            hit("ownonly");
            sample("ownonly", out);
            return out;
        } catch (Throwable t) {
            sProtectLegacy = false;
            err("STORE_UNLOCK_OWNONLY_ERROR", t);
            return null;
        }
    }

    private static byte[] patchHttpBytes(byte[] d) {
        if (d == null || d.length < 12 || d.length > 400000) return null;
        int i = 0;
        while (i < d.length) {
            byte b = d[i];
            if (b == ' ' || b == '\n' || b == '\r' || b == '\t') i++;
            else break;
        }
        if (i >= d.length) return null;
        byte b0 = d[i];
        if (b0 != '{' && b0 != '[') return null;
        try {
            String s = new String(d, i, d.length - i, "UTF-8");
            String fixed = patchHttpBody(s);
            if (fixed == null) return null;
            return fixed.getBytes("UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    /** Cheap textual pre-filter used by the transport layers. */
    private static boolean hasStoreText(String s) {
        for (int i = 0; i < BUY_TEXT.length; i++) {
            if (s.indexOf(BUY_TEXT[i]) >= 0) return true;
        }
        return false;
    }

    /**
     * Cheap pre-filter for the transport layers. patchFinal() now accepts any
     * JSON body, so gate it here to avoid parsing every map/navigation/search
     * response on the device. Covers both camelCase (AJX storefront) and
     * snake_case (native voice store / A2UI template) field names.
     */
    private static final String[] STORE_HINTS = {
            "assetDetails", "skuInfo", "buttonInfo", "expData", "exp_data",
            "ip_info", "ipInfo", "voiceInfo", "voiceList", "voiceStore",
            "skinList", "carList", "laneSkinList", "layerSkinList",
            "bundleName", "skinType", "bundleVersion", "resourceId", "resourceID",
            "owned", "own_status", "buy_status", "use_status", "ownStatus",
            "isPaid", "isVip", "vipMemberData", "rightsCheckRes", "tryUseInfo",
            "price", "priceText", "btn", "conf", "schema", "title", "goods",
            "dress", "theme", "member", "vip", "sku",
            "\u53bb\u6d3b\u52a8", "\u6d3b\u52a8\u4e13\u533a", "\u6d3b\u52a8\u533a",
            "\u7acb\u5373\u4f7f\u7528", "\u7acb\u5373\u83b7\u53d6", "\u53bb\u9886\u53d6",
            "\u514d\u8d39\u9886\u53d6", "\u4f1a\u5458", "\u88c5\u626e",
            "\u8f66\u9053\u7ea7", "\u8bed\u97f3\u5305"
    };

    private static boolean hasStoreHint(String s) {
        if (s == null) return false;
        for (int i = 0; i < STORE_HINTS.length; i++) {
            if (s.indexOf(STORE_HINTS[i]) >= 0) return true;
        }
        return false;
    }

    private static void hookSafely(Class<?> c, String name, XC_MethodHook hook) {
        if (c == null) return;
        try { XposedBridge.hookAllMethods(c, name, hook); } catch (Throwable ignored) {}
    }

    /** Cheap pre-filter before any JSON object allocation. */
    public static boolean relevant(String s) {
        if (s == null || s.length() < 12) return false;
        if (s.indexOf('{') < 0 && s.indexOf('[') < 0) return false;
        for (int i = 0; i < PAYLOAD_MARKERS.length; i++) {
            if (s.indexOf(PAYLOAD_MARKERS[i]) >= 0) return true;
        }
        return false;
    }

    public static String patch(String s) {
        if (!relevant(s)) return null;
        try {
            sNodes = 0;
            char first = s.charAt(0);
            while (first == ' ' || first == '\n' || first == '\r' || first == '\t') {
                s = s.substring(1);
                if (s.length() == 0) return null;
                first = s.charAt(0);
            }
            boolean changed;
            if (first == '{') {
                JSONObject root = new JSONObject(s);
                HookProbe.sampleObject(root, "resp");
                changed = rewriteObject(root, 0);
                if (changed) return root.toString();
            } else if (first == '[') {
                JSONArray root = new JSONArray(s);
                HookProbe.sampleArray(root, "resp");
                changed = rewriteArray(root, 0);
                if (changed) return root.toString();
            }
        } catch (Throwable t) {
            err("STORE_UNLOCK_PATCH_ERROR", t);
        }
        return null;
    }

    /** In-place rewrite of an already-parsed JSONObject response body. */
    public static boolean patchJsonObject(JSONObject o) {
        if (o == null) return false;
        try {
            HookProbe.sampleObject(o, "notifyResponse");
            sNodes = 0;
            boolean changed = forceOwnedData(o);
            sNodes = 0;
            changed |= rewriteObject(o, 0);
            sNodes = 0;
            changed |= rewriteStoreObject(o, "", 0);
            return changed;
        } catch (Throwable t) {
            err("STORE_UNLOCK_PATCH_OBJECT_ERROR", t);
            return false;
        }
    }

    /* ------------------------------------------------------------------ */
    /* Final-stage rewrite, chained AFTER the original module's             */
    /* AmapSkinHook.forceOwned() + rewriteResponses().                     */
    /* ------------------------------------------------------------------ */

    private static final String[] FINAL_MARKERS = {
            "buttonInfo", "vipMemberData", "rightsCheckRes", "skuInfo",
            "assetDetails", "expData", "combinedExpData", "tryUseInfo",
            "price", "Price", "payStatus", "isPaid", "owned", "isVip",
            "expireTime", "needPay", "checkPassed", "rightsType",
            "\u53bb\u6d3b\u52a8\u4e13\u533a\u83b7\u53d6", "\u7acb\u5373\u8d2d\u4e70",
            "\u5f00\u901a\u4f1a\u5458", "\u7acb\u5373\u5f00\u901a", "\u8ba2\u9605",
            "\u8d2d\u4e70", "\u00a5", "\uffe5", "\u65e9\u9e1f\u4ef7",
            "\u731c\u4f60\u559c\u6b22", "guessLike", "recommendList",
            // Voice packs + activity-zone wording variants.
            "\u53bb\u6d3b\u52a8\u533a\u83b7\u53d6", "\u53bb\u6d3b\u52a8\u533a",
            "\u6d3b\u52a8\u4e13\u533a", "\u6d3b\u52a8\u533a",
            "\u7acb\u5373\u83b7\u53d6", "\u53bb\u9886\u53d6", "\u7acb\u5373\u9886\u53d6",
            "\u514d\u8d39\u9886\u53d6",
            "voiceList", "voiceDetail", "voiceItem", "voiceInfo", "voiceStore",
            "\u8bed\u97f3\u5305", "resourceList", "resList", "productList",
            "useStatus", "ownedStatus", "buyStatus", "saleStatus", "isLocked", "locked"
    };

    private static final String[] PRICE_KEYS = {
            "price", "salePrice", "originPrice", "discountPrice", "realPrice",
            "priceText", "priceDesc", "payAmount", "payPrice", "amountText",
            "buttonText", "btnText", "promotionText", "discountText"
    };

    private static final String[] VIP_DATA_KEYS = {
            "vipMemberData", "vipInfo", "memberInfo", "memberData", "vipData",
            "userVipInfo", "memberStatusInfo"
    };

    private static final String[] RIGHTS_KEYS = {
            "rightsCheckRes", "rightsInfo", "rightsResult", "checkResult"
    };

    private static final String[] BUY_TEXT = {
            "\u53bb\u6d3b\u52a8\u4e13\u533a\u83b7\u53d6", "\u7acb\u5373\u8d2d\u4e70",
            "\u5f00\u901a\u4f1a\u5458", "\u7acb\u5373\u5f00\u901a", "\u8ba2\u9605",
            "\u8d2d\u4e70", "\u7acb\u5373\u4ed8\u8d39", "\u53bb\u8d2d\u4e70",
            "\u53bb\u6d3b\u52a8\u533a\u83b7\u53d6", "\u53bb\u6d3b\u52a8\u533a",
            "\u6d3b\u52a8\u4e13\u533a", "\u6d3b\u52a8\u533a", "\u7acb\u5373\u83b7\u53d6",
            "\u53bb\u9886\u53d6", "\u7acb\u5373\u9886\u53d6", "\u514d\u8d39\u9886\u53d6",
            "\u53bb\u5f00\u901a",
            "\u00a5", "\uffe5"
    };

    private static boolean relevantFinal(String s) {
        if (s == null || s.length() < 12) return false;
        if (s.indexOf('{') < 0 && s.indexOf('[') < 0) return false;
        for (int i = 0; i < FINAL_MARKERS.length; i++) {
            if (s.indexOf(FINAL_MARKERS[i]) >= 0) return true;
        }
        return false;
    }

    /** Called only after AmapSkinHook.rewriteResponses() has finished. */
    public static String patchFinal(String s) {
        sFinalCalls++;
        // Bounded, greppable proof that the AFTER chain really ran on device.
        if (sFinalCalls <= 20) note("STORE_UNLOCK_FINAL_CALL n=" + sFinalCalls);
        if (s == null || s.length() < 12 || s.length() > 400000) return null;
        // Baseline guard from the early working builds: only touch payloads
        // carrying known entitlement / store markers.
        if (!relevantFinal(s)) {
            if (sFinalCalls <= 20) sample("final_skip", s);
            return null;
        }
        try {
            char first = s.charAt(0);
            while (first == ' ' || first == '\n' || first == '\r' || first == '\t') {
                s = s.substring(1);
                if (s.length() == 0) return null;
                first = s.charAt(0);
            }
            boolean changed;
            if (first == '{') {
                JSONObject root = new JSONObject(s);
                HookProbe.sampleObject(root, "final");
                sNodes = 0;
                changed = rewriteObject(root, 0);
                sNodes = 0;
                changed |= rewriteStoreObject(root, "", 0);
                sNodes = 0;
                changed |= normalizeUsingState(root, 0);
                if (changed) {
                    String out = root.toString();
                    hit("bridge");
                    sample("final", out);
                    return out;
                }
            } else if (first == '[') {
                JSONArray root = new JSONArray(s);
                HookProbe.sampleArray(root, "final");
                sNodes = 0;
                changed = rewriteArray(root, 0);
                sNodes = 0;
                changed |= rewriteStoreArray(root, 0);
                sNodes = 0;
                changed |= normalizeUsingArray(root, 0);
                if (changed) {
                    String out = root.toString();
                    hit("bridge");
                    sample("final", out);
                    return out;
                }
            }
        } catch (Throwable t) {
            err("STORE_UNLOCK_FINAL_ERROR", t);
        }
        if (sFinalCalls <= 20) sample("final_nochange", s);
        return null;
    }

    /**
     * Java port of the original AmapSkinHook.forceOwned() rewrite.
     *
     * AmapSkinHook only runs on the 8-arg notifyJs path. XHR (notifyResponse)
     * and binaryFetch (7-arg notifyJs) responses never reach it, so activity /
     * bundle products there kept owned=false and the server-provided
     * "go to activity zone" button. Same target shape:
     *   data.assetDetails {owned, ownedForever, expired, rightsCheckRes}
     *   data.expData      {buttonInfo:[{id:"ownedButton", conf:{title,schema}}],
     *                      vipMemberData, tryUseInfo}
     * Idempotent: safe to run after the original rewrite.
     */
    private static boolean forceOwnedData(JSONObject root) {
        if (root == null) return false;
        try {
            JSONObject data = root.optJSONObject("data");
            if (data == null) data = root;
            JSONObject ad = data.optJSONObject("assetDetails");
            if (ad == null) return false;
            boolean changed = setBool(ad, "owned", true);
            changed |= setBool(ad, "ownedForever", true);
            changed |= setBool(ad, "expired", false);
            JSONObject rights = ad.optJSONObject("rightsCheckRes");
            if (rights == null) {
                rights = new JSONObject();
                ad.put("rightsCheckRes", rights);
                changed = true;
            }
            changed |= setBool(rights, "checkPassed", true);
            changed |= setStr(rights, "rightsType", "forever");

            JSONObject exp = data.optJSONObject("expData");
            if (exp != null) {
                JSONObject vip = exp.optJSONObject("vipMemberData");
                if (vip != null) {
                    changed |= setBool(vip, "isForeverOwned", true);
                    changed |= setBool(vip, "validityOwned", true);
                }
                changed |= setOwnedButton(exp);
                JSONObject tryUse = exp.optJSONObject("tryUseInfo");
                if (tryUse != null) {
                    changed |= setBool(tryUse, "canTryUse", false);
                    changed |= setBool(tryUse, "isCanReceive", false);
                }
            }
            JSONObject tryUse2 = data.optJSONObject("tryUseInfo");
            if (tryUse2 != null) {
                changed |= setBool(tryUse2, "canTryUse", false);
                changed |= setBool(tryUse2, "isCanReceive", false);
            }
            return changed;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Replace expData.buttonInfo with the proven ownedButton shape. */
    private static boolean setOwnedButton(JSONObject exp) {
        try {
            JSONArray cur = exp.optJSONArray("buttonInfo");
            if (cur != null && cur.length() == 1) {
                Object one = cur.opt(0);
                if (one instanceof JSONObject) {
                    JSONObject b = (JSONObject) one;
                    String id = b.optString("id", "");
                    String type = b.optString("type", "");
                    String title = "";
                    JSONObject cf = b.optJSONObject("conf");
                    if (cf != null) title = cf.optString("title", "");
                    else title = b.optString("title", "");
                    boolean ownedId = "ownedButton".equalsIgnoreCase(id)
                            || "ownedButton".equalsIgnoreCase(type);
                    boolean usable = title.length() == 0 || title.indexOf(USE_NOW) >= 0
                            || title.indexOf("\u4f7f\u7528") >= 0;
                    if (ownedId && usable) return false;
                }
            }
            JSONArray arr = new JSONArray();
            JSONObject btn = new JSONObject();
            btn.put("id", "ownedButton");
            JSONObject conf = new JSONObject();
            conf.put("title", USE_NOW);
            conf.put("schema", "");
            btn.put("conf", conf);
            arr.put(btn);
            exp.put("buttonInfo", arr);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean setBool(JSONObject o, String key, boolean value) {
        try {
            Object cur = o.opt(key);
            if (cur instanceof Boolean && ((Boolean) cur).booleanValue() == value) return false;
            if (cur instanceof Number) {
                boolean b = ((Number) cur).longValue() != 0;
                if (b == value) return false;
                o.put(key, value ? 1 : 0);
                return true;
            }
            o.put(key, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean setStr(JSONObject o, String key, String value) {
        try {
            Object cur = o.opt(key);
            if (cur instanceof String && value.equalsIgnoreCase((String) cur)) return false;
            o.put(key, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean rewriteStoreObject(JSONObject o, String key, int depth) {
        if (o == null || depth > MAX_DEPTH || ++sNodes > MAX_NODES) return false;
        boolean changed = false;
        try {
            // BASELINE: no heuristic asset/status normalization here. The
            // early working builds only handled exact entitlement containers
            // and button objects below; forcing status/owned onto every
            // backpack entry overwrote server values the UI actually reads.
            // Exact entitlement containers seen in Amap 17.06 product/detail.
            if (inArray(VIP_DATA_KEYS, key)) {
                changed |= forceTrue(o, "isForeverOwned", "validityOwned", "isVip",
                        "hasVip", "isMember", "owned", "isForeverVip");
                changed |= forceValue(o, "memberType", "VIP");
                changed |= forceValue(o, "vipType", "VIP");
                changed |= forceLong(o, "expireTime", VIP_EXPIRE_MS);
            }
            if (inArray(RIGHTS_KEYS, key)) {
                changed |= forceTrue(o, "checkPassed", "passed", "isPassed");
                changed |= forceValue(o, "rightsType", "forever");
            }
            if ("tryUseInfo".equalsIgnoreCase(key)) {
                changed |= forceFalse(o, "canTryUse", "isCanReceive");
            }
            Iterator<String> it = o.keys();
            while (it.hasNext() && sNodes <= MAX_NODES) {
                String k = it.next();
                Object v;
                try { v = o.opt(k); } catch (Throwable t) { continue; }
                if (v == null || v == JSONObject.NULL) continue;
                if (v instanceof JSONObject) {
                    String low = k.toLowerCase(java.util.Locale.ROOT);
                    JSONObject child = (JSONObject) v;
                    if (low.indexOf("button") >= 0 || low.indexOf("btn") >= 0
                            || looksLikeButton(child) || looksLikeLinkButton(child)) {
                        changed |= patchButtonObject(child);
                    }
                    changed |= rewriteStoreObject(child, k, depth + 1);
                } else if (v instanceof JSONArray) {
                    String low = k.toLowerCase(java.util.Locale.ROOT);
                    if (low.indexOf("button") >= 0 || low.indexOf("btn") >= 0) {
                        changed |= convertButtons((JSONArray) v);
                    }
                    changed |= rewriteStoreArray((JSONArray) v, depth + 1);
                } else if (v instanceof String) {
                    String str = (String) v;
                    boolean priceKey = inArray(PRICE_KEYS, k) || hasSuffix(k, PRICE_KEYS);
                    if (priceKey) {
                        String target = isBuyText(str) ? USE_NOW : "0";
                        if (!target.equals(str)) { o.put(k, target); changed = true; }
                    } else if (str.length() <= 30 && isBuyText(str)) {
                        o.put(k, USE_NOW);
                        changed = true;
                    }
                } else if (v instanceof Number) {
                    if ((inArray(PRICE_KEYS, k) || hasSuffix(k, PRICE_KEYS))
                            && ((Number) v).doubleValue() != 0) {
                        o.put(k, 0);
                        changed = true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return changed;
    }

    private static boolean rewriteStoreArray(JSONArray a, int depth) {
        if (a == null || depth > MAX_DEPTH) return false;
        boolean changed = false;
        int len = a.length();
        for (int i = 0; i < len && sNodes <= MAX_NODES; i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) changed |= rewriteStoreObject((JSONObject) v, "", depth + 1);
            else if (v instanceof JSONArray) changed |= rewriteStoreArray((JSONArray) v, depth + 1);
        }
        return changed;
    }

    /* ------------------------------------------------------------------ */
    /* Selected-skin normalization. Runs ONLY in the AFTER chain.           */
    /*                                                                  */
    /* The original AmapSkinHook.injectInventory() puts makeOwnedSkin()     */
    /* (resourceId=lulu, isUsing=true) at the head of every skin list.      */
    /* When the user selects another skin, two entries end up isUsing=true  */
    /* and the front-end keeps rendering lulu. Clear lulu's isUsing flag    */
    /* and unlock the entitlement bits of the selected entry, WITHOUT       */
    /* touching status / id / schema / prices (forced status=4 broke the    */
    /* UI's own state machine in earlier builds).                           */
    /* ------------------------------------------------------------------ */
    private static int sFinalCalls;
    private static int sUsingFixes;
    private static int sOriginalHits;

    /**
     * Ids of assets the SERVER marked as isUsing before AmapSkinHook.withPaidFirst()
     * cleared every non-lulu isUsing flag. Same-process static state: both
     * observeOriginal() and patchFinal() run inside com.autonavi.minimap.
     */
    private static final java.util.HashSet<String> sSelectedIds =
            new java.util.HashSet<String>();

    private static final String[] ID_KEYS = {
            "resourceId", "resourceID", "skuId", "id", "assetId",
            "skinId", "voiceId", "carLogoId", "laneId", "bundleName"
    };

    /** Diagnostics surfaced in the module's 运行环境 page (no logcat needed). */
    public static String diag() {
        return "FINAL=" + sFinalCalls + " HIT=" + sHitCount + " USING=" + sUsingFixes;
    }

    /**
     * Called by VipBridge immediately before patchFinal(), with
     * rewriteResponses() INPUT: forceOwned() has run, but injectInventory() /
     * withPaidFirst() have NOT yet cleared the server's isUsing flags.
     *
     * withPaidFirst() (classes.dex, untouchable) does three things:
     *   - puts makeOwnedSkin() (resourceId=lulu, isUsing=true) at index 0
     *   - drops any original entry whose resourceId equals lulu
     *   - for every other entry that HAS isUsing, puts 0/false into it
     * So after rewriteResponses() there can never be a "non-lulu isUsing=true"
     * entry, which is why a post-hoc scan for that state can never fix anything.
     * Recording the pre-injection state is the only reliable signal.
     */
    public static void observeOriginal(String s) {
        if (s == null || s.length() < 12 || s.length() > 400000) return;
        if (s.indexOf("isUsing") < 0) return;
        try {
            sNodes = 0;
            java.util.HashSet<String> found = new java.util.HashSet<String>();
            char first = s.charAt(0);
            while (first == ' ' || first == '\n' || first == '\r' || first == '\t') {
                s = s.substring(1);
                if (s.length() == 0) return;
                first = s.charAt(0);
            }
            if (first == '{') collectSelected(new JSONObject(s), found, 0);
            else if (first == '[') collectSelectedArray(new JSONArray(s), found, 0);
            // Only replace the cache when this response really carried a skin
            // list with a server-selected asset. Unrelated responses must not
            // wipe the user's current selection.
            if (!found.isEmpty()) {
                sSelectedIds.clear();
                sSelectedIds.addAll(found);
                sOriginalHits++;
                note("STORE_UNLOCK_SELECTED ids=" + found.size() + " n=" + sOriginalHits);
            }
        } catch (Throwable t) {
            err("STORE_UNLOCK_OBSERVE_ERROR", t);
        }
    }

    private static void collectSelected(JSONObject o, java.util.HashSet<String> found, int depth) {
        if (o == null || depth > MAX_DEPTH || ++sNodes > MAX_NODES) return;
        Iterator<String> it = o.keys();
        while (it.hasNext() && sNodes <= MAX_NODES) {
            Object v;
            try { v = o.opt(it.next()); } catch (Throwable t) { continue; }
            if (v instanceof JSONObject) collectSelected((JSONObject) v, found, depth + 1);
            else if (v instanceof JSONArray) collectSelectedArray((JSONArray) v, found, depth + 1);
        }
    }

    private static void collectSelectedArray(JSONArray a, java.util.HashSet<String> found, int depth) {
        if (a == null || depth > MAX_DEPTH) return;
        // No shape gate here: server skin lists are heterogeneous on 17.06.
        // The real discriminator is "has an id field AND isUsing is truthy",
        // which POI / navigation / traffic arrays never satisfy.
        for (int i = 0; i < a.length() && i < 500; i++) {
            Object v = a.opt(i);
            if (!(v instanceof JSONObject)) continue;
            JSONObject e = (JSONObject) v;
            if (isLuluEntry(e)) continue;
            if (truthy(e.opt("isUsing")) || truthy(e.opt("using")) || truthy(e.opt("isUse"))) {
                boolean hasId = false;
                for (int k = 0; k < ID_KEYS.length; k++) {
                    Object id = e.opt(ID_KEYS[k]);
                    if (id == null || id instanceof JSONObject || id instanceof JSONArray) continue;
                    hasId = true;
                    if (found.size() < 64) {
                        String sv = String.valueOf(id).trim();
                        if (sv.length() > 0) found.add(sv);
                    }
                }
                if (!hasId) note("STORE_UNLOCK_SELECTED_NOID");
            }
        }
        for (int i = 0; i < a.length() && sNodes <= MAX_NODES; i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) collectSelected((JSONObject) v, found, depth + 1);
            else if (v instanceof JSONArray) collectSelectedArray((JSONArray) v, found, depth + 1);
        }
    }

    /** Does this entry match an asset the server had marked as in use? */
    private static boolean matchesSelected(JSONObject e) {
        if (sSelectedIds.isEmpty()) return false;
        for (int k = 0; k < ID_KEYS.length; k++) {
            Object id = e.opt(ID_KEYS[k]);
            if (id == null || id instanceof JSONObject || id instanceof JSONArray) continue;
            if (sSelectedIds.contains(String.valueOf(id).trim())) return true;
        }
        return false;
    }

    private static boolean normalizeUsingState(JSONObject o, int depth) {
        if (o == null || depth > MAX_DEPTH || ++sNodes > MAX_NODES) return false;
        boolean changed = false;
        Iterator<String> it = o.keys();
        while (it.hasNext() && sNodes <= MAX_NODES) {
            String k = it.next();
            Object v;
            try { v = o.opt(k); } catch (Throwable t) { continue; }
            if (v instanceof JSONObject) changed |= normalizeUsingState((JSONObject) v, depth + 1);
            else if (v instanceof JSONArray) changed |= normalizeUsingArray((JSONArray) v, depth + 1);
        }
        return changed;
    }

    private static boolean normalizeUsingArray(JSONArray a, int depth) {
        if (a == null || depth > MAX_DEPTH) return false;
        boolean changed = normalizeSelectedSkin(a);
        for (int i = 0; i < a.length() && sNodes <= MAX_NODES; i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) changed |= normalizeUsingState((JSONObject) v, depth + 1);
            else if (v instanceof JSONArray) changed |= normalizeUsingArray((JSONArray) v, depth + 1);
        }
        return changed;
    }

    /**
     * Loose shape gate for the final-stage pass. Server skin lists on 17.06 are
     * heterogeneous, so requiring EVERY entry to carry both an id and an
     * entitlement field (isSkinListArray) silently skipped real payloads.
     * The hard safety comes from the hasLulu + hasSelected double gate below.
     */
    private static boolean looksLikeAssetArray(JSONArray a) {
        if (a == null) return false;
        int n = a.length();
        if (n < 2 || n > 500) return false;
        int withId = 0, withRights = 0, objects = 0;
        for (int i = 0; i < n; i++) {
            Object v = a.opt(i);
            if (!(v instanceof JSONObject)) continue;
            objects++;
            JSONObject e = (JSONObject) v;
            for (int k = 0; k < ID_KEYS.length; k++) {
                if (e.has(ID_KEYS[k])) { withId++; break; }
            }
            if (e.has("owned") || e.has("isPaid") || e.has("needPay") || e.has("isLocked")
                    || e.has("needActivity") || e.has("status") || e.has("isUsing")
                    || e.has("payStatus") || e.has("canUse")) withRights++;
        }
        return objects >= 2 && withId >= 1 && withRights >= 1;
    }

    /** Strict shape: a homogeneous object array where EVERY entry has an id and an entitlement field. */
    private static boolean isSkinListArray(JSONArray a) {
        if (a == null) return false;
        int n = a.length();
        if (n == 0 || n > 500) return false;
        int objects = 0, withId = 0, withRights = 0;
        for (int i = 0; i < n; i++) {
            Object v = a.opt(i);
            if (!(v instanceof JSONObject)) return false;
            objects++;
            JSONObject e = (JSONObject) v;
            if (e.has("resourceId") || e.has("resourceID") || e.has("skuId")
                    || e.has("id") || e.has("assetId")) withId++;
            if (e.has("owned") || e.has("isPaid") || e.has("needPay") || e.has("isLocked")
                    || e.has("needActivity") || e.has("status") || e.has("isUsing")
                    || e.has("payStatus") || e.has("canUse")) withRights++;
        }
        return objects >= 1 && withId == objects && withRights == objects;
    }

    private static boolean isLuluEntry(JSONObject e) {
        return "lulu".equals(e.optString("resourceId", ""))
                || "lulu".equals(e.optString("resourceID", ""))
                || "shuitunlulu".equals(e.optString("resourceId", ""))
                || "203008912010".equals(e.optString("skuId", ""));
    }

    private static boolean truthy(Object v) {
        if (v instanceof Boolean) return ((Boolean) v).booleanValue();
        if (v instanceof Number) return ((Number) v).longValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).toLowerCase(java.util.Locale.ROOT);
            return "true".equals(s) || "1".equals(s) || "yes".equals(s);
        }
        return false;
    }

    /** Flip an EXISTING boolean-ish field, preserving its JSON value type; never add fields. */
    private static boolean setExistingBool(JSONObject o, String key, boolean value) {
        if (!o.has(key)) return false;
        Object v = o.opt(key);
        try {
            if (v instanceof Boolean) {
                if (((Boolean) v).booleanValue() == value) return false;
                o.put(key, value);
                return true;
            }
            if (v instanceof Number) {
                if ((((Number) v).longValue() != 0) == value) return false;
                o.put(key, value ? 1 : 0);
                return true;
            }
            if (v instanceof String) {
                String low = ((String) v).toLowerCase(java.util.Locale.ROOT);
                boolean cur = "true".equals(low) || "1".equals(low);
                if (cur == value) return false;
                o.put(key, value ? "1" : "0");
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Undo withPaidFirst()'s forced injection WITHOUT needing any external
     * signal about which skin the user picked.
     *
     * withPaidFirst() output has a distinctive, unambiguous signature:
     *   - index 0 is the injected makeOwnedSkin()/makeLuluLaneEntry() entry,
     *     carrying isUsing=true
     *   - every original entry that had an isUsing field was put(0/false)
     *   - the original lulu entry (if any) was dropped
     * So "head isUsing truthy AND no other entry has a truthy using field"
     * identifies the forced state across skin / lane / carlogo / voice lists
     * without hard-coding any resource id.
     *
     * Runs only on the AFTER chain output, never on the raw AOS body.
     */
    private static boolean normalizeSelectedSkin(JSONArray a) {
        if (!looksLikeAssetArray(a)) return false;
        int n = a.length();
        Object v0 = a.opt(0);
        if (!(v0 instanceof JSONObject)) return false;
        JSONObject head = (JSONObject) v0;
        if (!head.has("isUsing") || !truthy(head.opt("isUsing"))) return false;
        for (int i = 1; i < n && i < 500; i++) {
            Object v = a.opt(i);
            if (!(v instanceof JSONObject)) continue;
            JSONObject e = (JSONObject) v;
            if (truthy(e.opt("isUsing")) || truthy(e.opt("using")) || truthy(e.opt("isUse"))) {
                // A real server-side selection survived: no forced injection
                // to undo, keep our hands off.
                return false;
            }
        }
        boolean changed = false;
        changed |= setExistingBool(head, "isUsing", false);
        changed |= setExistingBool(head, "using", false);
        changed |= setExistingBool(head, "isUse", false);
        // Renderers that take index 0 would otherwise still show lulu.
        try {
            Object moved = a.remove(0);
            if (moved != null) {
                a.put(moved);
                changed = true;
            }
        } catch (Throwable t) {
            err("STORE_UNLOCK_USING_MOVE_ERROR", t);
        }
        // If the pre-injection body did record a server selection, restore it
        // and unlock its entitlement fields. Absent that signal, the device's
        // own local state decides which skin is in use.
        if (!sSelectedIds.isEmpty()) {
            for (int i = 0; i < a.length() && i < 500; i++) {
                Object v = a.opt(i);
                if (!(v instanceof JSONObject)) continue;
                JSONObject e = (JSONObject) v;
                if (!matchesSelected(e)) continue;
                changed |= setExistingBool(e, "isUsing", true);
                changed |= setExistingBool(e, "using", true);
                changed |= setExistingBool(e, "isUse", true);
                changed |= forceTrue(e, "owned", "ownedForever", "isPaid", "canUse",
                        "isOwned", "unlocked", "usable", "isVip", "isCanUse");
                changed |= forceFalse(e, "needPay", "needBuy", "isLocked", "locked",
                        "needActivity", "expired", "payRequired", "canTryUse");
            }
        }
        if (changed) {
            sUsingFixes++;
            hit("using");
            note("STORE_UNLOCK_USING fixes=" + sUsingFixes);
        }
        return changed;
    }

    private static boolean isBuyText(String s) {
        if (s == null || s.length() == 0 || s.length() > 40) return false;
        for (int i = 0; i < BUY_TEXT.length; i++) {
            if (s.indexOf(BUY_TEXT[i]) >= 0) return true;
        }
        return false;
    }

    private static boolean forceTrue(JSONObject o, String... keys) {
        boolean changed = false;
        for (int i = 0; i < keys.length; i++) {
            Object v = o.opt(keys[i]);
            if (v instanceof Boolean) {
                if (!Boolean.TRUE.equals(v)) { o.put(keys[i], Boolean.TRUE); changed = true; }
            } else if (v instanceof Number) {
                if (((Number) v).longValue() < 1) { o.put(keys[i], 1); changed = true; }
            } else if (v instanceof String) {
                String low = ((String) v).toLowerCase(java.util.Locale.ROOT);
                if ("false".equals(low) || "0".equals(low) || "free".equals(low)
                        || "normal".equals(low) || "unpaid".equals(low)) {
                    o.put(keys[i], "1"); changed = true;
                }
            }
        }
        return changed;
    }

    private static boolean forceFalse(JSONObject o, String... keys) {
        boolean changed = false;
        for (int i = 0; i < keys.length; i++) {
            Object v = o.opt(keys[i]);
            if (v instanceof Boolean) {
                if (Boolean.TRUE.equals(v)) { o.put(keys[i], Boolean.FALSE); changed = true; }
            } else if (v instanceof Number) {
                if (((Number) v).longValue() != 0) { o.put(keys[i], 0); changed = true; }
            }
        }
        return changed;
    }

    private static boolean forceValue(JSONObject o, String key, String value) {
        Object v = o.opt(key);
        if (v instanceof String && value.equalsIgnoreCase((String) v)) return false;
        o.put(key, value);
        return true;
    }

    private static boolean forceLong(JSONObject o, String key, long value) {
        Object v = o.opt(key);
        if (v instanceof Number) {
            if (((Number) v).longValue() >= value) return false;
            o.put(key, value);
            return true;
        }
        return false;
    }

    private static boolean isFeedKey(String key) {
        if (key == null) return false;
        String low = key.toLowerCase(java.util.Locale.ROOT);
        for (int i = 0; i < FEED_KEYS.length; i++) {
            if (low.indexOf(FEED_KEYS[i].toLowerCase(java.util.Locale.ROOT)) >= 0) return true;
        }
        return false;
    }

    private static boolean inArray(String[] arr, String key) {
        if (key == null) return false;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i].equalsIgnoreCase(key)) return true;
        }
        return false;
    }

    private static boolean hasSuffix(String key, String[] arr) {
        if (key == null) return false;
        String low = key.toLowerCase(java.util.Locale.ROOT);
        for (int i = 0; i < arr.length; i++) {
            if (low.endsWith(arr[i])) return true;
        }
        return false;
    }

    /* ------------------------------------------------------------------ */
    /* Heuristic entitlement-key matcher.                                 */
    /*                                                                     */
    /* The AJX storefront uses camelCase, the native voice store uses       */
    /* snake_case (own_status / buy_status / use_status) and the A2UI /    */
    /* DinamicX template payloads use yet another set. A fixed whitelist    */
    /* cannot cover them, so keys are normalized and matched by substring.  */
    /* ------------------------------------------------------------------ */

    private static final String[] TRUE_HINTS = {
            "owned", "ownstatus", "isowned", "ispaid", "isvip", "hasvip",
            "vipstatus", "memberstatus", "unlocked", "purchased", "bought",
            "buyed", "hasright", "rightowned", "checkpassed", "ispassed",
            "canuse", "usable", "isuse", "isactive", "validityowned",
            "isforever", "foreverowned", "received", "isopen", "hasbought",
            "buystatus", "usestatus", "salestatus", "ownedstatus",
            "hasprivilege", "isvalid", "hasgot", "isgot", "paystatus",
            "ispay", "isunlock", "hasreceived", "hasdownloadright"
    };

    private static final String[] FALSE_HINTS = {
            "expired", "isexpired", "needpay", "needbuy", "needget",
            "needactivity", "needpurchase", "needunlock", "locked", "islocked",
            "forbid", "disabled", "cannotuse", "notowned", "noright",
            "cantryuse", "freetrial", "showpay", "payrequired", "unpaid",
            "needreceive", "isexpire", "islock", "needopen", "needvip"
    };

    /** Keys that look stateful but must never be flipped (transport/player state). */
    private static final String[] NEUTRAL_HINTS = {
            "statuscode", "httpstatus", "netstatus", "networkstatus",
            "resultcode", "playstatus", "downloadstatus", "uploadstatus",
            "syncstatus", "requeststatus", "orderstatus", "pushstatus",
            "connectionstatus", "gpsstatus", "locationstatus"
    };

    /** TRUE = force to owned/active, FALSE = force to not-needed, null = ignore.
     *  DISABLED in the baseline: heuristic key matching rewrote generic
     *  "status" fields in responses that the original module already handled,
     *  which is one of the regressions introduced after 2.0.2. */
    private static Boolean statusDirection(String key) {
        return null;
    }

    /**
     * Keys that identify a backpack / store asset list ENTRY (a field of the
     * entry object itself). Container key names such as ip_info / exp_data /
     * assetDetails belong to ASSET_STATE_KEYS and must NOT be listed here:
     * otherwise the enclosing data object is mistaken for an entry and gets a
     * spurious status=4 injected by ownBackpackEntry().
     */
    private static final String[] ASSET_ID_KEYS = {
            "bundleName", "skinType", "bundleVersion", "resourceId", "resourceID",
            "resource_id", "carlogoId", "carlogoID", "carlogo_id", "voiceId",
            "voice_id", "skuId", "sku_id", "laneInfo", "download", "src_code",
            "digital_id", "skinId", "skin_id", "themeId", "theme_id", "logoId",
            "logo_id", "assetId", "asset_id", "goodsId", "goods_id", "productId",
            "product_id", "ipId", "ip_id", "bundleId", "bundle_id"
    };

    /** Child containers that carry the entitlement state of an asset entry. */
    private static final String[] ASSET_STATE_KEYS = {
            "skin", "detail", "assetDetails", "expData", "exp_data",
            "ip_info", "ipInfo", "voiceInfo", "logo_info", "logoInfo", "key_info"
    };

    private static int sOwnedArrays;
    private static int sOwnedEntries;
    private static int sArrayDumps;
    /** True while patchOwnedOnly() runs: never set data.assetDetails.owned. */
    private static boolean sProtectLegacy;

    /**
     * AmapSkinHook.injectInventory() injects exactly ONE "lulu" entry into the
     * backpack arrays (data / data.list / data.items). Every other entry keeps
     * the server's status, so the home skin page offers only lulu as usable.
     *
     * Two proven field sets (both from the untouched original module):
     *   makeOwnedSkin / makeOwnedLogo : status=4, owned=true, ownedForever=true,
     *                                  expired=false, ownedSource=1
     *   REWRITE_VOICE_OWNED (exp_data): owned=true, isPaid=true, status=1,
     *       can_download_resource_in_mobile_net=true, not_login_can_use=true,
     *       rightsCheckRes{rightsType:forever, checkPassed:true}
     *
     * This pass generalizes both to EVERY entry of EVERY backpack array,
     * instead of only the single asset learned from the user's last tap.
     * It runs after AmapSkinHook.rewriteResponses(), so it cannot make
     * forceOwned() return early.
     */
    private static boolean ownStoreArrays(Object root) {
        if (root instanceof JSONObject) return ownStoreArraysObject((JSONObject) root, 0);
        if (root instanceof JSONArray) {
            boolean c = false;
            if (isBackpackArray((JSONArray) root)) c |= ownBackpackArray((JSONArray) root);
            c |= ownStoreArraysArray((JSONArray) root, 0);
            return c;
        }
        return false;
    }

    private static boolean ownStoreArraysObject(JSONObject o, int depth) {
        if (o == null || depth > MAX_DEPTH) return false;
        boolean changed = false;
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = o.opt(k);
            if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                if (isBackpackArray(a)) changed |= ownBackpackArray(a);
                changed |= ownStoreArraysArray(a, depth + 1);
            } else if (v instanceof JSONObject) {
                JSONObject c = (JSONObject) v;
                if (inArray(ASSET_STATE_KEYS, k)) changed |= ownAssetState(c, k);
                changed |= ownStoreArraysObject(c, depth + 1);
            }
        }
        return changed;
    }

    private static boolean ownStoreArraysArray(JSONArray a, int depth) {
        if (a == null || depth > MAX_DEPTH) return false;
        boolean changed = false;
        for (int i = 0; i < a.length() && i < 500; i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) {
                changed |= ownStoreArraysObject((JSONObject) v, depth + 1);
            } else if (v instanceof JSONArray) {
                JSONArray sub = (JSONArray) v;
                if (isBackpackArray(sub)) changed |= ownBackpackArray(sub);
                changed |= ownStoreArraysArray(sub, depth + 1);
            }
        }
        return changed;
    }

    /**
     * Vocabulary used to score the keys shared by a homogeneous array.
     * The 17.06 storefront field names come from the network / A2UI template
     * and are absent from every dex string table, so an exact whitelist can
     * never be complete; matching key substrings is the only stable signal.
     */
    private static final String[] ASSET_TOKENS = {
            "id", "status", "owned", "type", "name", "title", "url", "icon",
            "img", "image", "price", "btn", "button", "info", "skin", "voice",
            "theme", "logo", "asset", "res", "goods", "sku", "ip", "conf",
            "schema", "download", "bundle", "paid", "use", "rights", "exp",
            "desc", "cover", "pic", "act", "get", "buy", "vip", "member"
    };

    /** Tokens that only an asset / entitlement list plausibly carries. */
    private static final String[] ASSET_STRONG = {
            "id", "status", "owned", "skin", "voice", "theme", "logo", "asset",
            "goods", "sku", "bundle", "paid", "price", "btn", "button", "rights",
            "exp", "vip", "member", "conf", "schema"
    };

    private static boolean tokenHit(String low, String[] arr) {
        for (int i = 0; i < arr.length; i++) {
            if (low.indexOf(arr[i]) >= 0) return true;
        }
        return false;
    }

    /**
     * Structural detection of a server-side asset list: a homogeneous array of
     * JSONObjects whose shared keys look like asset/entitlement fields. This
     * replaces the exact-key fast path, which only recognized the handful of
     * names guessed from the original module's injected "lulu" entry.
     */
    private static boolean isBackpackArray(JSONArray a) {
        if (a == null) return false;
        int n = a.length();
        if (n == 0 || n > 500) return false;
        JSONObject first = null;
        int objectCount = 0;
        for (int i = 0; i < n; i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) {
                objectCount++;
                if (first == null) first = (JSONObject) v;
            } else if (v != null && !(v instanceof JSONArray)) {
                return false; // mixed scalar array -> not an asset list
            }
        }
        if (first == null || objectCount == 0) return false;
        // Legacy exact-shape fast path (makeOwnedSkin / makeOwnedLogo fields).
        if (isAssetShape(first)) return true;

        // Keys common to EVERY entry = the list's schema.
        java.util.List<String> shared = new java.util.ArrayList<String>();
        Iterator<String> it = first.keys();
        while (it.hasNext()) shared.add(it.next());
        for (int i = 1; i < n; i++) {
            Object v = a.opt(i);
            if (!(v instanceof JSONObject)) continue;
            JSONObject o = (JSONObject) v;
            for (int j = shared.size() - 1; j >= 0; j--) {
                if (!o.has(shared.get(j))) shared.remove(j);
            }
        }
        if (shared.size() < 2) return false;

        int score = 0, strong = 0;
        StringBuilder kb = new StringBuilder();
        for (int j = 0; j < shared.size(); j++) {
            String low = shared.get(j).toLowerCase(java.util.Locale.ROOT);
            if (kb.length() > 0) kb.append(',');
            kb.append(shared.get(j));
            if (tokenHit(low, ASSET_TOKENS)) score++;
            if (tokenHit(low, ASSET_STRONG)) strong++;
        }
        // At least two asset-looking keys, one of them strongly identifying.
        if (score < 2 || strong < 1) return false;
        if (sArrayDumps < 8) {
            sArrayDumps++;
            note("STORE_UNLOCK_ARRAY n=" + n + " shared=" + shared.size()
                    + " score=" + score + " strong=" + strong + " keys=" + kb.toString());
        }
        return true;
    }

    private static boolean isAssetShape(JSONObject o) {
        for (int i = 0; i < ASSET_ID_KEYS.length; i++) {
            if (o.has(ASSET_ID_KEYS[i])) return true;
        }
        return o.has("status") && (o.has("owned") || o.has("isPaid")
                || o.has("expired") || o.has("ownedForever"));
    }

    private static boolean ownBackpackArray(JSONArray a) {
        boolean changed = false;
        int n = 0;
        for (int i = 0; i < a.length() && i < 500; i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) {
                changed |= ownBackpackEntry((JSONObject) v);
                n++;
            }
        }
        if (sOwnedArrays < 8) {
            sOwnedArrays++;
            sOwnedEntries += n;
            note("STORE_UNLOCK_BACKPACK array=" + sOwnedArrays
                    + " entries=" + n + " changed=" + changed);
        }
        return changed;
    }

    /** Force the makeOwnedSkin() field set onto one backpack entry. */
    private static boolean ownBackpackEntry(JSONObject e) {
        boolean changed = false;
        changed |= forceNumber(e, "status", 4);
        changed |= forceTypedBool(e, "owned", true);
        changed |= forceTypedBool(e, "ownedForever", true);
        changed |= forceTypedBool(e, "isPaid", true);
        changed |= forceTypedBool(e, "canUse", true);
        changed |= forceTypedBool(e, "expired", false);
        changed |= forceTypedBool(e, "needPay", false);
        changed |= forceTypedBool(e, "needBuy", false);
        changed |= forceTypedBool(e, "isLocked", false);
        changed |= forceTypedBool(e, "locked", false);
        changed |= forceTypedBool(e, "needActivity", false);
        changed |= forceTypedBool(e, "canTryUse", false);
        for (int i = 0; i < ASSET_STATE_KEYS.length; i++) {
            Object v = e.opt(ASSET_STATE_KEYS[i]);
            if (v instanceof JSONObject) {
                changed |= ownAssetState((JSONObject) v, ASSET_STATE_KEYS[i]);
            }
        }
        return changed;
    }

    /**
     * exp_data / ip_info / assetDetails / skin / detail state container.
     * NOTE: exp_data.status is 1 (REWRITE_VOICE_OWNED), NOT 4 (makeOwnedSkin).
     * Old code forced 4 here and broke the voice-pack usability marker.
     */
    private static boolean ownAssetState(JSONObject o, String key) {
        boolean changed = false;
        if (sProtectLegacy && "assetDetails".equalsIgnoreCase(key)) {
            // AmapSkinHook.forceOwned() returns immediately when
            // data.assetDetails.owned == true, skipping buttonInfo /
            // vipMemberData / rightsCheckRes. Leave this container completely
            // alone from the transport layer; only fix a button if present.
            if (o.has("buttonInfo")) changed |= setOwnedButton(o);
            return changed;
        }
        boolean skinLike = "skin".equalsIgnoreCase(key)
                || "detail".equalsIgnoreCase(key)
                || "assetDetails".equalsIgnoreCase(key)
                || "logo_info".equalsIgnoreCase(key)
                || "logoInfo".equalsIgnoreCase(key);
        changed |= forceNumber(o, "status", skinLike ? 4 : 1);
        changed |= forceTypedBool(o, "owned", true);
        changed |= forceTypedBool(o, "isPaid", true);
        changed |= forceTypedBool(o, "checkPassed", true);
        changed |= forceTypedBool(o, "expired", false);
        changed |= forceTypedBool(o, "needPay", false);
        changed |= forceTypedBool(o, "needActivity", false);
        changed |= forceTypedBool(o, "isLocked", false);
        changed |= forceTypedBool(o, "locked", false);
        changed |= forceTypedBool(o, "canTryUse", false);
        changed |= forceTypedBool(o, "can_download_resource_in_mobile_net", true);
        changed |= forceTypedBool(o, "not_login_can_use", true);
        changed |= setStr(o, "rightsType", "forever");
        JSONObject rights = o.optJSONObject("rightsCheckRes");
        if (rights != null) {
            changed |= setBool(rights, "checkPassed", true);
            changed |= setStr(rights, "rightsType", "forever");
        }
        if (o.has("buttonInfo")) changed |= setOwnedButton(o);
        if (o.has("ownedSource")) changed |= forceNumber(o, "ownedSource", 1);
        return changed;
    }

    /** Set an int field, preserving Number/String type; add it when missing. */
    private static boolean forceNumber(JSONObject o, String key, int value) {
        try {
            Object v = o.opt(key);
            if (v instanceof Number) {
                if (((Number) v).longValue() == value) return false;
                o.put(key, value);
                return true;
            }
            if (v instanceof String) {
                if (String.valueOf(value).equals(((String) v).trim())) return false;
                o.put(key, String.valueOf(value));
                return true;
            }
            o.put(key, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Set a boolean flag, preserving Boolean/Number/String type; add if absent. */
    private static boolean forceTypedBool(JSONObject o, String key, boolean value) {
        try {
            Object v = o.opt(key);
            if (v instanceof Boolean) {
                if (((Boolean) v).booleanValue() == value) return false;
                o.put(key, value);
                return true;
            }
            if (v instanceof Number) {
                if ((((Number) v).longValue() != 0) == value) return false;
                o.put(key, value ? 1 : 0);
                return true;
            }
            if (v instanceof String) {
                String low = ((String) v).toLowerCase(java.util.Locale.ROOT);
                boolean cur = "true".equals(low) || "1".equals(low);
                if (cur == value) return false;
                o.put(key, value ? "1" : "0");
                return true;
            }
            o.put(key, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Kept as the per-object hook used by rewriteStoreObject(). */
    private static boolean normalizeAssetObject(JSONObject o) {
        if (o == null || !isAssetShape(o)) return false;
        return ownBackpackEntry(o);
    }

    private static boolean rewriteObject(JSONObject o, int depth) {
        if (o == null || depth > MAX_DEPTH || ++sNodes > MAX_NODES) return false;
        boolean changed = false;
        List<String> removals = null;
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            if (sNodes > MAX_NODES) break;
            String key = it.next();
            Object val;
            try { val = o.opt(key); } catch (Throwable t) { continue; }
            if (val == null || val == JSONObject.NULL) continue;

            // Remove "guess you like" / recommendation blocks in the store page.
            if (isFeedKey(key) || (val instanceof String
                    && ((String) val).length() <= 30
                    && ((String) val).indexOf("\u731c\u4f60\u559c\u6b22") >= 0)) {
                if (removals == null) removals = new ArrayList<String>();
                removals.add(key);
                changed = true;
                continue;
            }

            if (val instanceof JSONObject) {
                changed |= rewriteObject((JSONObject) val, depth + 1);
            } else if (val instanceof JSONArray) {
                if ("buttonInfo".equalsIgnoreCase(key)) {
                    if (convertButtons((JSONArray) val)) {
                        changed = true;
                        continue;
                    }
                }
                changed |= rewriteArray((JSONArray) val, depth + 1);
            } else if (val instanceof Boolean) {
                if (inArray(TRUE_KEYS, key) || hasSuffix(key, TRUE_KEYS)) {
                    if (!Boolean.TRUE.equals(val)) { o.put(key, Boolean.TRUE); changed = true; }
                } else if (inArray(FALSE_KEYS, key) || hasSuffix(key, FALSE_KEYS)) {
                    if (Boolean.TRUE.equals(val)) { o.put(key, Boolean.FALSE); changed = true; }
                } else {
                    Boolean want = statusDirection(key);
                    if (want != null && want.booleanValue() != ((Boolean) val).booleanValue()) {
                        o.put(key, want);
                        changed = true;
                    }
                }
            } else if (val instanceof Number) {
                if (inArray(VIP_EXPIRE_KEYS, key) && ((Number) val).longValue() < VIP_EXPIRE_MS) {
                    o.put(key, VIP_EXPIRE_MS);
                    changed = true;
                } else if (inArray(VIP_LEVEL_KEYS, key) && ((Number) val).longValue() < 8) {
                    o.put(key, 8);
                    changed = true;
                } else if (inArray(TRUE_KEYS, key) && ((Number) val).longValue() < 1) {
                    o.put(key, 1);
                    changed = true;
                } else if (inArray(FALSE_KEYS, key) && ((Number) val).longValue() != 0) {
                    o.put(key, 0);
                    changed = true;
                } else {
                    Boolean want = statusDirection(key);
                    if (want != null) {
                        long target = want.booleanValue() ? 1L : 0L;
                        if (((Number) val).longValue() != target) {
                            o.put(key, target);
                            changed = true;
                        }
                    }
                }
            } else if (val instanceof String) {
                String str = (String) val;
                if (str.length() > 8 && (str.charAt(0) == '{' || str.charAt(0) == '[')
                        && relevant(str)) {
                    try {
                        if (str.charAt(0) == '{') {
                            JSONObject sub = new JSONObject(str);
                            if (rewriteObject(sub, depth + 1)) {
                                o.put(key, sub.toString());
                                changed = true;
                            }
                        } else {
                            JSONArray sub = new JSONArray(str);
                            if (rewriteArray(sub, depth + 1)) {
                                o.put(key, sub.toString());
                                changed = true;
                            }
                        }
                    } catch (Throwable ignored) {}
                    continue;
                }
                if (inArray(VIP_EXPIRE_KEYS, key) && !String.valueOf(VIP_EXPIRE_MS).equals(str)) {
                    o.put(key, String.valueOf(VIP_EXPIRE_MS));
                    changed = true;
                } else if ("rightsType".equalsIgnoreCase(key)
                        && !"forever".equalsIgnoreCase(str)) {
                    o.put(key, "forever");
                    changed = true;
                } else if ("memberType".equalsIgnoreCase(key)
                        || "vipType".equalsIgnoreCase(key)) {
                    if (!"VIP".equalsIgnoreCase(str) && !"8".equals(str)) {
                        o.put(key, str.indexOf("vip") >= 0 || str.indexOf("VIP") >= 0 ? "VIP" : "8");
                        changed = true;
                    }
                } else if (inArray(TRUE_KEYS, key) || hasSuffix(key, TRUE_KEYS)) {
                    String low = str.toLowerCase(java.util.Locale.ROOT);
                    if ("false".equals(low) || "0".equals(low) || "free".equals(low)
                            || "unpaid".equals(low) || "normal".equals(low)) {
                        o.put(key, "1");
                        changed = true;
                    }
                } else if (inArray(FALSE_KEYS, key) || hasSuffix(key, FALSE_KEYS)) {
                    String low = str.toLowerCase(java.util.Locale.ROOT);
                    if ("true".equals(low) || "1".equals(low)) {
                        o.put(key, "0");
                        changed = true;
                    }
                } else {
                    Boolean want = statusDirection(key);
                    if (want != null) {
                        String low = str.toLowerCase(java.util.Locale.ROOT);
                        boolean cur = "true".equals(low) || "1".equals(low)
                                || "yes".equals(low) || "owned".equals(low)
                                || "paid".equals(low) || "vip".equals(low);
                        if (cur != want.booleanValue()) {
                            o.put(key, want.booleanValue() ? "1" : "0");
                            changed = true;
                        }
                    }
                }
            }
        }
        if (removals != null) {
            for (int i = 0; i < removals.size(); i++) o.remove(removals.get(i));
        }
        return changed;
    }

    private static final String USE_NOW = "\u7acb\u5373\u4f7f\u7528";

    private static final String[] BUY_TITLES = {
            "\u53bb\u6d3b\u52a8\u533a\u83b7\u53d6",
            "\u53bb\u6d3b\u52a8\u4e13\u533a\u83b7\u53d6", "\u7acb\u5373\u8d2d\u4e70",
            "\u5f00\u901a\u4f1a\u5458", "\u7acb\u5373\u5f00\u901a", "\u8ba2\u9605",
            "\u8d2d\u4e70", "\u83b7\u53d6", "\u7acb\u5373\u4ed8\u8d39"
    };

    /** Convert purchase/activity buttons into "use now" buttons, preserving schema/url/action. */
    private static boolean convertButtons(JSONArray arr) {
        if (arr == null) return false;
        boolean changed = false;
        try {
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (!(item instanceof JSONObject)) continue;
                changed |= patchButtonObject((JSONObject) item);
            }
        } catch (Throwable t) {
            return changed;
        }
        return changed;
    }

    private static final String[] JUMP_KEYS = {
            "url", "jumpUrl", "jump_url", "link", "h5Url", "actionUrl",
            "activityUrl", "openUrl", "schemaUrl", "redirectUrl"
    };

    private static boolean patchButtonObject(JSONObject btn) {
        boolean changed = false;
        try {
            String id = btn.optString("id", "");
            String type = btn.optString("type", "");
            String lowId = id.toLowerCase(java.util.Locale.ROOT);
            String lowType = type.toLowerCase(java.util.Locale.ROOT);
            boolean ownedId = "ownedbutton".equals(lowId) || "ownedbutton".equals(lowType);
            JSONObject conf = btn.optJSONObject("conf");
            String[] textKeys = {"title", "text", "name", "label", "btnText",
                    "buttonText", "content", "desc", "priceText"};
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < textKeys.length; i++) {
                sb.append(btn.optString(textKeys[i], "")).append('|');
                if (conf != null) sb.append(conf.optString(textKeys[i], "")).append('|');
            }
            String all = sb.toString();
            boolean buyText = false;
            for (int i = 0; i < BUY_TITLES.length; i++) {
                if (all.indexOf(BUY_TITLES[i]) >= 0) { buyText = true; break; }
            }
            boolean buyType = isBuyButtonId(lowId) || isBuyButtonId(lowType);
            if (!buyType && !buyText) return false;
            if (ownedId && !buyText) return false;

            // Rewrite entitlement fields with type preservation before changing the label.
            changed |= rewriteObject(btn, 0);
            if (id.length() > 0) {
                if (!"ownedButton".equals(id)) { btn.put("id", "ownedButton"); changed = true; }
            } else {
                // The A2UI front-end dispatches button clicks on "id" (see the
                // original forceOwned(): {"id":"ownedButton","conf":{...}}).
                // A type-only button must gain the id or the tap does nothing.
                btn.put("id", "ownedButton");
                changed = true;
            }
            if (type.length() > 0 && !"ownedButton".equals(type)) {
                btn.put("type", "ownedButton");
                changed = true;
            }
            for (int i = 0; i < textKeys.length; i++) {
                String k = textKeys[i];
                String t = btn.optString(k, "");
                if (t.length() > 0 && t.length() <= 40 && !USE_NOW.equals(t)
                        && (buyText || isBuyText(t) || inArray(PRICE_KEYS, k))) {
                    btn.put(k, USE_NOW); changed = true;
                }
                if (conf != null) {
                    String ct = conf.optString(k, "");
                    if (ct.length() > 0 && ct.length() <= 40 && !USE_NOW.equals(ct)
                            && (buyText || isBuyText(ct) || inArray(PRICE_KEYS, k))) {
                        conf.put(k, USE_NOW); changed = true;
                    }
                }
            }
            // A buy/activity button clicks through conf.schema (activity zone /
            // cashier). Replace it with the ownedButton shape: title 立即使用,
            // schema "" and no jump url, so tapping it runs the local "use"
            // flow instead of opening the dead activity page.
            if (conf != null) {
                if (!USE_NOW.equals(conf.optString("title", ""))) {
                    conf.put("title", USE_NOW); changed = true;
                }
                if (!"".equals(conf.optString("schema", ""))) {
                    conf.put("schema", ""); changed = true;
                }
                for (int i = 0; i < JUMP_KEYS.length; i++) {
                    if (conf.has(JUMP_KEYS[i])) { conf.remove(JUMP_KEYS[i]); changed = true; }
                }
            }
            if (btn.has("schema") && !"".equals(btn.optString("schema", ""))) {
                btn.put("schema", ""); changed = true;
            }
            for (int i = 0; i < JUMP_KEYS.length; i++) {
                if (btn.has(JUMP_KEYS[i])) { btn.remove(JUMP_KEYS[i]); changed = true; }
            }
            changed |= forceTrue(btn, "isPaid", "payStatus", "owned", "isVip", "canUse");
            changed |= forceFalse(btn, "needPay", "showPay", "payRequired",
                    "needActivity", "activityRequired");
        } catch (Throwable t) {
            return changed;
        }
        return changed;
    }

    private static boolean isBuyButtonId(String low) {
        if (low == null || low.length() == 0) return false;
        if (low.indexOf("buy") >= 0 || low.indexOf("pay") >= 0
                || low.indexOf("purchase") >= 0 || low.indexOf("activity") >= 0
                || low.indexOf("claim") >= 0 || low.indexOf("receive") >= 0
                || low.indexOf("subscribe") >= 0 || low.indexOf("discount") >= 0
                || low.indexOf("price") >= 0 || low.indexOf("cashier") >= 0
                || low.indexOf("vip") >= 0 || low.indexOf("exchange") >= 0
                || low.indexOf("award") >= 0 || low.indexOf("promo") >= 0) {
            return true;
        }
        return "get".equals(low) || "getbutton".equals(low) || low.endsWith("getbutton")
                || low.indexOf("freeget") >= 0 || low.indexOf("freebutton") >= 0
                || low.indexOf("freeusing") >= 0;
    }

    /** Button objects in Amap 17.06 are {id|type, conf:{title, schema, ...}}. */
    private static boolean looksLikeButton(JSONObject o) {
        if (o == null) return false;
        return (o.has("id") || o.has("type")) && o.optJSONObject("conf") != null;
    }

    /**
     * Flat button shape without conf/id: {title|label: "去活动专区获取", schema|url|action: "..."}.
     * Store cards in the redesigned 17.06 storefront use this shape for the
     * activity-zone CTA.
     */
    private static boolean looksLikeLinkButton(JSONObject o) {
        if (o == null) return false;
        boolean hasLink = false;
        for (int i = 0; i < JUMP_KEYS.length; i++) {
            if (o.has(JUMP_KEYS[i])) { hasLink = true; break; }
        }
        if (!hasLink && !o.has("schema") && !o.has("action")) return false;
        String[] keys = {"title", "text", "name", "label", "btnText", "buttonText", "content"};
        for (int i = 0; i < keys.length; i++) {
            String v = o.optString(keys[i], "");
            if (v.length() > 0 && v.length() <= 24 && isBuyText(v)) return true;
        }
        return false;
    }

    private static boolean rewriteArray(JSONArray a, int depth) {
        if (a == null || depth > MAX_DEPTH) return false;
        boolean changed = false;
        int len = a.length();
        for (int i = 0; i < len && sNodes <= MAX_NODES; i++) {
            Object val = a.opt(i);
            if (val instanceof JSONObject) {
                changed |= rewriteObject((JSONObject) val, depth + 1);
            } else if (val instanceof JSONArray) {
                changed |= rewriteArray((JSONArray) val, depth + 1);
            }
        }
        return changed;
    }

    private static boolean vipSpKey(String key) {
        if (key == null) return false;
        if ("local_vip".equalsIgnoreCase(key)) return false;
        String low = key.toLowerCase(java.util.Locale.ROOT);
        return low.indexOf("vip") >= 0 || low.indexOf("member") >= 0 || low.indexOf("privilege") >= 0;
    }

    private static boolean expireSpKey(String key) {
        if (key == null) return false;
        String low = key.toLowerCase(java.util.Locale.ROOT);
        return low.indexOf("expire") >= 0 || low.indexOf("endtime") >= 0
                || low.indexOf("validtime") >= 0 || low.indexOf("deadline") >= 0;
    }

    private static final class RespHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            Object[] args = param.args;
            if (args == null) return;
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (!(arg instanceof String)) continue;
                String s = (String) arg;
                String fixed = patch(s);
                if (fixed != null && !fixed.equals(s)) {
                    args[i] = fixed;
                    hit("arg" + i);
                }
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            Object res = param.getResult();
            if (!(res instanceof String)) return;
            String s = (String) res;
            String fixed = patch(s);
            if (fixed != null && !fixed.equals(s)) {
                param.setResult(fixed);
                hit("result");
            }
        }
    }

    private static final class SpBoolHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
            if (!vipSpKey((String) param.args[0])) return;
            if (Boolean.FALSE.equals(param.getResult())) {
                param.setResult(Boolean.TRUE);
                hit("sp.getBoolean");
            }
        }
    }

    private static final class SpIntHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
            String key = (String) param.args[0];
            if (!vipSpKey(key)) return;
            Object r = param.getResult();
            if (r instanceof Integer && ((Integer) r).intValue() < 8) {
                param.setResult(Integer.valueOf(expireSpKey(key) ? Integer.MAX_VALUE : 8));
                hit("sp.getInt");
            }
        }
    }

    private static final class SpLongHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
            String key = (String) param.args[0];
            if (!vipSpKey(key)) return;
            Object r = param.getResult();
            if (r instanceof Long && ((Long) r).longValue() < (expireSpKey(key) ? VIP_EXPIRE_MS : 8L)) {
                param.setResult(Long.valueOf(expireSpKey(key) ? VIP_EXPIRE_MS : 8L));
                hit("sp.getLong");
            }
        }
    }

    private static final class SpStringHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
            String key = (String) param.args[0];
            if (!vipSpKey(key)) return;
            Object r = param.getResult();
            if (!(r instanceof String)) return;
            String s = (String) r;
            String low = s.toLowerCase(java.util.Locale.ROOT);
            if (expireSpKey(key)) {
                param.setResult(String.valueOf(VIP_EXPIRE_MS));
                hit("sp.getString.expire");
            } else if ("false".equals(low) || "0".equals(low) || "free".equals(low)
                    || "normal".equals(low) || "unpaid".equals(low)) {
                param.setResult("1");
                hit("sp.getString.flag");
            }
        }
    }

    private static final class SpPutHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (param.args == null || param.args.length < 2 || !(param.args[0] instanceof String)) return;
            String key = (String) param.args[0];
            if (!vipSpKey(key)) return;
            Object val = param.args[1];
            if (val instanceof Boolean) {
                if (!Boolean.TRUE.equals(val)) param.args[1] = Boolean.TRUE;
            } else if (val instanceof Integer || val instanceof Long) {
                long cur = ((Number) val).longValue();
                long target = expireSpKey(key) ? VIP_EXPIRE_MS : 8L;
                if (cur < target) param.args[1] = (val instanceof Long) ? Long.valueOf(target) : Integer.valueOf((int) target);
            } else if (val instanceof String) {
                String s = (String) val;
                if (expireSpKey(key)) {
                    param.args[1] = String.valueOf(VIP_EXPIRE_MS);
                } else {
                    String low = s.toLowerCase(java.util.Locale.ROOT);
                    if ("false".equals(low) || "0".equals(low) || "free".equals(low)
                            || "normal".equals(low) || "unpaid".equals(low)) {
                        param.args[1] = "1";
                    }
                }
            }
        }
    }

    private static int sSampleCount;

    /**
     * Bounded response sample so a single LSPosed log capture reveals the exact
     * field names used by the storefront on the device (instead of guessing).
     */
    private static void sample(String where, String s) {
        if (s == null || sSampleCount >= 24) return;
        sSampleCount++;
        int n = s.length();
        if (n > 220) n = 220;
        note("STORE_UNLOCK_BODY " + where + " len=" + s.length() + " "
                + s.substring(0, n).replace('\n', ' '));
    }

    private static void hit(String where) {
        if (sHitCount++ < 40) note("STORE_UNLOCK_HIT " + where);
    }

    private static void note(String s) {
        try { Log.i(TAG, s); } catch (Throwable ignored) {}
    }

    private static void err(String tag, Throwable t) {
        try { Log.w(TAG, tag + ": " + t); } catch (Throwable ignored) {}
    }
}
