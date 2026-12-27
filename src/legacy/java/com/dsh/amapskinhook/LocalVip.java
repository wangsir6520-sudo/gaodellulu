package com.dsh.amapskinhook;

import android.util.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Member;
import java.util.Iterator;

/**
 * Local VIP entitlement + splash hardening for AmapSkinLab 2.0.4.
 * All work is guarded by cheap substring checks so non-VIP traffic pays
 * only a few indexOf() calls instead of a full JSON parse.
 */
public final class LocalVip {
    private static final String TAG = "AmapSkinLab";
    private static final long VIP_EXPIRE_MS = 4102444800000L; // 2100-01-01T00:00:00Z
    private static final int MAX_DEPTH = 10;
    private static final int MAX_NODES = 6000;

    // Only unambiguous VIP markers. Generic skin/asset keys such as "owned",
    // "assetDetails" or "skuInfo" are deliberately excluded so VIP rewriting
    // cannot corrupt the skin payloads handled by AmapSkinHook.
    private static final String[] VIP_MARKERS = {
            "vipMemberData", "isVip", "vipLevel", "vipType", "vipExpireTime",
            "memberType", "vip", "Vip", "VIP",
            "member", "Member", "MEMBER", "privilege", "Privilege"
    };

    private static final String[] PREF_KEYS = {
            "vip", "Vip", "VIP", "member", "Member", "is_vip", "vip_level",
            "vip_type", "vip_expire", "vipMemberData", "user_vip", "amap_vip"
    };

    private static final String[] SPLASH_CLASSES = {
            "com.autonavi.minimap.splashscreen.ajx.NativesModuleSplashScreen",
            "com.autonavi.minimap.RealTimeSplashFetcherV2",
            "com.autonavi.minimap.RealTimeSplashFetcher",
            "com.autonavi.minimap.splashscreen.SplashManager",
            "com.autonavi.minimap.splashscreen.SplashActivity"
    };

    private static final String[] SPLASH_METHODS = {
            "getLinkageMsg", "getCurrentLinkageMsg", "setSplashTransitionListener",
            "setSplashTransitionReady", "storeBlueBarWidgetView",
            "getSplashData", "getSplashInfo", "getAdInfo", "hasSplash",
            "showSplash"
    };

    private static int sNodes;

    private LocalVip() {}

    public static void install(ClassLoader cl, Config cfg) {
        if (cl == null || cfg == null) {
            err("LOCAL_VIP_INSTALL_SKIPPED null cl/cfg", null);
            return;
        }
        boolean localVip = true;
        try {
            java.lang.reflect.Field f = Config.class.getDeclaredField("localVip");
            localVip = f.getBoolean(cfg);
        } catch (Throwable ignored) {}
        boolean killSplash = true;
        try {
            java.lang.reflect.Field f = Config.class.getDeclaredField("killSplash");
            killSplash = f.getBoolean(cfg);
        } catch (Throwable ignored) {}
        try {
            // Chain the final-stage rewrite onto the original module's chain as
            // early as possible; install() is idempotent.
            VipBridge.install();
            note("LOCAL_VIP install localVip=" + localVip + " killSplash=" + killSplash);
            if (localVip) {
                hookVipResponses(cl);
                hookVipPrefs(cl);
                note("LOCAL_VIP installed");
            }
            if (killSplash) {
                hookSplashHard(cl);
                // 16.20 compatibility layer removed: the 17.06 mainline must not
                // install any short-name splash / AJX probe hooks.
                note("SPLASH_HARDEN installed");
            }
        } catch (Throwable t) {
            err("LOCAL_VIP_INSTALL_ERROR", t);
        }
    }

    private static void hookVipResponses(ClassLoader cl) {
        Class<?> host = findClass("com.autonavi.minimap.ajx3.modules.net.ModuleRequest", cl);
        if (host != null) {
            XC_MethodHook hook = new RespHook();
            hookSafely(host, "notifyJs", hook);
            hookSafely(host, "notifyResponse", hook);
            hookSafely(host, "binaryFetch", hook);
        }
        Class<?> cb = findClass("com.autonavi.minimap.ajx3.modules.net.ModuleRequest$AjxCallback", cl);
        if (cb != null) {
            XC_MethodHook hook = new RespHook();
            hookSafely(cb, "onSuccess", hook);
            hookSafely(cb, "onFail", hook);
            hookSafely(cb, "callback", hook);
        }
    }

    private static void hookVipPrefs(ClassLoader cl) {
        Class<?> editor = findClass("android.app.SharedPreferencesImpl$EditorImpl", cl);
        if (editor == null) return;
        XC_MethodHook hook = new PrefHook();
        hookSafely(editor, "putString", hook);
        hookSafely(editor, "putBoolean", hook);
        hookSafely(editor, "putInt", hook);
        hookSafely(editor, "putLong", hook);
    }

    private static void hookSplashHard(ClassLoader cl) {
        XC_MethodHook hook = new SplashHook();
        for (int i = 0; i < SPLASH_CLASSES.length; i++) {
            Class<?> c = findClass(SPLASH_CLASSES[i], cl);
            if (c == null) continue;
            for (int j = 0; j < SPLASH_METHODS.length; j++) {
                hookSafely(c, SPLASH_METHODS[j], hook);
            }
        }
    }

    private static void hookSafely(Class<?> c, String name, XC_MethodHook hook) {
        try {
            XposedBridge.hookAllMethods(c, name, hook);
        } catch (Throwable ignored) {
            // Method may not exist on this Amap build; keep hardening the rest.
        }
    }

    private static Class<?> findClass(String name, ClassLoader cl) {
        try {
            return XposedHelpers.findClass(name, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Cheap pre-filter used before any JSON allocation. */
    public static boolean looksLikeVipPayload(String s) {
        if (s == null || s.length() < 12) return false;
        if (s.indexOf('{') < 0 && s.indexOf('[') < 0) return false;
        for (int i = 0; i < VIP_MARKERS.length; i++) {
            if (s.indexOf(VIP_MARKERS[i]) >= 0) return true;
        }
        return false;
    }

    private static boolean looksLikeVipKey(String key) {
        if (key == null) return false;
        String lower = key.toLowerCase(java.util.Locale.ROOT);
        return lower.indexOf("vip") >= 0
                || lower.indexOf("member") >= 0
                || lower.indexOf("privilege") >= 0
                || lower.indexOf("paystatus") >= 0
                || lower.indexOf("paystate") >= 0
                || lower.indexOf("subscribe") >= 0;
    }

    private static boolean looksLikeExpireKey(String key) {
        if (key == null) return false;
        String lower = key.toLowerCase(java.util.Locale.ROOT);
        return lower.indexOf("expire") >= 0
                || lower.indexOf("endtime") >= 0
                || lower.indexOf("validtime") >= 0
                || lower.indexOf("deadline") >= 0;
    }

    /** Rewrite VIP/membership fields in a response string; returns null when unchanged. */
    public static String patchVip(String s) {
        if (!looksLikeVipPayload(s)) return null;
        try {
            sNodes = 0;
            char first = s.charAt(0);
            while (first == ' ' || first == '\n' || first == '\r' || first == '\t') {
                s = s.substring(1);
                if (s.length() == 0) return null;
                first = s.charAt(0);
            }
            if (first == '{') {
                JSONObject root = new JSONObject(s);
                if (rewriteObject(root, false, 0)) {
                    return root.toString();
                }
            } else if (first == '[') {
                JSONArray root = new JSONArray(s);
                if (rewriteArray(root, false, 0)) {
                    return root.toString();
                }
            }
        } catch (Throwable t) {
            err("LOCAL_VIP_PATCH_ERROR", t);
        }
        return null;
    }

    private static boolean rewriteObject(JSONObject o, boolean vipContext, int depth) {
        if (o == null || depth > MAX_DEPTH || ++sNodes > MAX_NODES) return false;
        boolean changed = false;
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            if (sNodes > MAX_NODES) break;
            String key = it.next();
            Object val;
            try {
                val = o.opt(key);
            } catch (Throwable t) {
                continue;
            }
            if (val == null || val == JSONObject.NULL) continue;

            boolean childVip = vipContext || looksLikeVipKey(key)
                    || "vipMemberData".equalsIgnoreCase(key);

            if (val instanceof JSONObject) {
                JSONObject sub = (JSONObject) val;
                if (childVip && "vipMemberData".equalsIgnoreCase(key)) {
                    changed |= forceVipObject(sub);
                }
                if (rewriteObject(sub, childVip, depth + 1)) changed = true;
            } else if (val instanceof JSONArray) {
                if (rewriteArray((JSONArray) val, childVip, depth + 1)) changed = true;
            } else if (val instanceof String) {
                String str = (String) val;
                if (str.length() > 8 && str.charAt(0) == '{' && looksLikeVipPayload(str)) {
                    try {
                        JSONObject sub = new JSONObject(str);
                        if (rewriteObject(sub, childVip, depth + 1)) {
                            o.put(key, sub.toString());
                            changed = true;
                        }
                    } catch (Throwable ignored) {}
                } else if (childVip && (looksLikeVipKey(key) || looksLikeExpireKey(key))) {
                    String nv = vipString(str, key);
                    if (!nv.equals(str)) {
                        o.put(key, nv);
                        changed = true;
                    }
                }
            } else if (childVip && looksLikeVipKey(key)) {
                Object nv = vipValue(val, key);
                if (nv != null && !nv.equals(val)) {
                    try {
                        o.put(key, nv);
                        changed = true;
                    } catch (Throwable ignored) {}
                }
            }
        }
        return changed;
    }

    private static boolean rewriteArray(JSONArray a, boolean vipContext, int depth) {
        if (a == null || depth > MAX_DEPTH) return false;
        boolean changed = false;
        int len = a.length();
        for (int i = 0; i < len && sNodes <= MAX_NODES; i++) {
            Object val = a.opt(i);
            if (val instanceof JSONObject) {
                if (rewriteObject((JSONObject) val, vipContext, depth + 1)) changed = true;
            } else if (val instanceof JSONArray) {
                if (rewriteArray((JSONArray) val, vipContext, depth + 1)) changed = true;
            }
        }
        return changed;
    }

    private static boolean forceVipObject(JSONObject o) {
        boolean changed = false;
        try {
            // Preserve the original JSON value type of each field: a type flip
            // (e.g. String "free" -> int 8) makes some Amap builds drop the payload.
            changed |= setVipFlag(o, "isVip");
            changed |= setVipFlag(o, "ownedForever");
            changed |= setVipLevel(o, "vipLevel");
            changed |= setVipLevel(o, "level");
            changed |= setVipLevel(o, "vipType");
            Object memberType = o.opt("memberType");
            if (memberType instanceof String) {
                if (!"VIP".equals(memberType)) { o.put("memberType", "VIP"); changed = true; }
            } else if (memberType == null || memberType == JSONObject.NULL) {
                o.put("memberType", "VIP"); changed = true;
            } else if (o.optInt("memberType", 0) < 8) {
                o.put("memberType", 8); changed = true;
            }
            changed |= setVipExpire(o, "vipExpireTime");
            changed |= setVipExpire(o, "expireTime");
            changed |= setVipExpire(o, "endTime");
        } catch (Throwable ignored) {}
        return changed;
    }

    private static boolean setVipFlag(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v instanceof Boolean) {
            if (!Boolean.TRUE.equals(v)) { o.put(key, Boolean.TRUE); return true; }
            return false;
        }
        if (v instanceof Number) {
            if (((Number) v).longValue() < 1) { o.put(key, 1); return true; }
            return false;
        }
        if (v instanceof String) {
            if (!"1".equals(v) && !"true".equalsIgnoreCase((String) v)) {
                o.put(key, "1"); return true;
            }
            return false;
        }
        o.put(key, Boolean.TRUE);
        return true;
    }

    private static boolean setVipLevel(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v instanceof String) {
            String s = (String) v;
            if ("VIP".equalsIgnoreCase(s) || "8".equals(s)) return false;
            if (s.length() > 0 && Character.isDigit(s.charAt(0))) {
                try {
                    if (Integer.parseInt(s.trim()) >= 8) return false;
                } catch (Throwable ignored) {}
            }
            o.put(key, "8");
            return true;
        }
        if (v instanceof Boolean) {
            o.put(key, 8);
            return true;
        }
        if (v == null || v == JSONObject.NULL || ((Number) v).longValue() < 8) {
            o.put(key, 8);
            return true;
        }
        return false;
    }

    private static boolean setVipExpire(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v instanceof String) {
            try {
                if (Long.parseLong(((String) v).trim()) >= VIP_EXPIRE_MS) return false;
            } catch (Throwable ignored) {}
            o.put(key, String.valueOf(VIP_EXPIRE_MS));
            return true;
        }
        if (v == null || v == JSONObject.NULL || !(v instanceof Number)
                || ((Number) v).longValue() < VIP_EXPIRE_MS) {
            o.put(key, VIP_EXPIRE_MS);
            return true;
        }
        return false;
    }

    private static Object vipValue(Object val, String key) {
        if (val instanceof Boolean) {
            return Boolean.TRUE.equals(val) ? null : Boolean.TRUE;
        }
        if (val instanceof Integer || val instanceof Long) {
            long cur = ((Number) val).longValue();
            if (looksLikeExpireKey(key)) {
                return cur < VIP_EXPIRE_MS ? Long.valueOf(VIP_EXPIRE_MS) : null;
            }
            return cur < 8 ? Integer.valueOf(8) : null;
        }
        if (val instanceof Double || val instanceof Float) {
            return Double.valueOf(((Number) val).doubleValue()).longValue() < 8 ? Double.valueOf(8) : null;
        }
        if (val instanceof String) {
            String nv = vipString((String) val, key);
            return nv.equals(val) ? null : nv;
        }
        return null;
    }

    private static String vipString(String s, String key) {
        String low = s.toLowerCase(java.util.Locale.ROOT);
        if (looksLikeExpireKey(key)) return String.valueOf(VIP_EXPIRE_MS);
        if ("true".equals(low) || "1".equals(low) || "vip".equals(low)
                || "owned".equals(low) || "ownedforever".equals(low)) {
            return s;
        }
        if ("false".equals(low) || "0".equals(low) || "normal".equals(low)
                || "free".equals(low) || "unpaid".equals(low) || s.length() == 0) {
            return "1";
        }
        return s;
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
                if (s.length() < 12 || s.indexOf('{') < 0) continue;
                String fixed = patchVip(s);
                if (fixed != null) args[i] = fixed;
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            Object res = param.getResult();
            if (!(res instanceof String)) return;
            String s = (String) res;
            if (s.length() < 12 || s.indexOf('{') < 0) return;
            String fixed = patchVip(s);
            if (fixed != null) param.setResult(fixed);
        }
    }

    private static final class PrefHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            Object[] args = param.args;
            if (args == null || args.length < 2 || !(args[0] instanceof String)) return;
            String key = (String) args[0];
            // Never force the module's own local_vip switch.
            if ("local_vip".equalsIgnoreCase(key)) return;
            String low = key.toLowerCase(java.util.Locale.ROOT);
            boolean vipKey = low.indexOf("vip") >= 0 || low.indexOf("member") >= 0;
            if (!vipKey) return;
            Object val = args[1];
            if (val instanceof Boolean) {
                if (!Boolean.TRUE.equals(val)) args[1] = Boolean.TRUE;
            } else if (val instanceof Integer || val instanceof Long) {
                long cur = ((Number) val).longValue();
                if (looksLikeExpireKey(key)) {
                    args[1] = Long.valueOf(VIP_EXPIRE_MS);
                } else if (cur < 8) {
                    args[1] = Integer.valueOf(8);
                }
            } else if (val instanceof String) {
                String fixed = looksLikeExpireKey(key)
                        ? String.valueOf(VIP_EXPIRE_MS)
                        : vipString((String) val, key);
                args[1] = fixed;
            }
        }
    }

    private static final class SplashHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Member m = param.method;
                if (m == null) return;
                Class<?> ret = m instanceof java.lang.reflect.Method
                        ? ((java.lang.reflect.Method) m).getReturnType()
                        : Void.TYPE;
                if (ret == boolean.class) {
                    param.setResult(Boolean.FALSE);
                } else if (ret == int.class) {
                    param.setResult(Integer.valueOf(0));
                } else if (ret == long.class) {
                    param.setResult(Long.valueOf(0L));
                } else if (ret == void.class) {
                    param.setResult(null);
                } else if (ret == JSONObject.class) {
                    param.setResult(new JSONObject());
                } else if (ret == String.class) {
                    param.setResult("");
                } else {
                    param.setResult(null);
                }
            } catch (Throwable t) {
                err("SPLASH_HARDEN_ERROR", t);
            }
        }
    }

    private static void note(String s) {
        try { Log.i(TAG, s); } catch (Throwable ignored) {}
    }

    private static void err(String tag, Throwable t) {
        try { Log.w(TAG, tag + ": " + t); } catch (Throwable ignored) {}
    }
}
