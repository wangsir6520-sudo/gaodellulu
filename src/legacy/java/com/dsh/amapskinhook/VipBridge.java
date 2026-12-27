package com.dsh.amapskinhook;

import android.util.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Chains the enhancement layer AFTER the original module's proven response
 * rewrite instead of competing with it.
 *
 * AmapSkinHook (classes.dex, untouched) does the real work:
 *   ModuleRequest.fetch  -> onRequestOptions(optionsJson) records the URL
 *   ModuleRequest.notifyJs (8 args, args[3] = raw response body)
 *       -> forceOwned(body) -> rewriteResponses(body)
 *
 * forceOwned() returns immediately when data.assetDetails.owned is true.
 * Any hook that patches the raw AOS body first (AosResponse.getResponseBodyString,
 * notifyJs before-hook, notifyResponse JSONObject, fetch options) sets owned=true
 * early and therefore suppresses the buttonInfo / vipMemberData / rightsCheckRes
 * rewrite. That is exactly the "need to purchase again + VIP not active" regression.
 *
 * So the only safe insertion point is an AFTER hook on the module's own
 * rewriteResponses(String): forceOwned() has already completed with the original
 * raw body, and we only refine the resulting JSON before it reaches JS.
 */
public final class VipBridge {
    private static final String TAG = "AmapSkinLab";
    private static boolean sInstalled;

    private VipBridge() {}

    public static synchronized void install() {
        if (sInstalled) return;
        try {
            Class<?> hook = Class.forName("com.dsh.amapskinhook.AmapSkinHook", false,
                    VipBridge.class.getClassLoader());
            XposedBridge.hookAllMethods(hook, "rewriteResponses", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    // param.args[0] is rewriteResponses() INPUT: forceOwned() has
                    // run, but injectInventory()/withPaidFirst() has NOT yet
                    // cleared the server's isUsing flags. Capture the real
                    // selection before refining the OUTPUT.
                    Object raw = (param.args != null && param.args.length > 0)
                            ? param.args[0] : null;
                    if (raw instanceof String) StoreUnlock.observeOriginal((String) raw);
                    Object r = param.getResult();
                    String target = (r instanceof String) ? (String) r
                            : (r == null && raw instanceof String) ? (String) raw : null;
                    if (target == null) return;
                    String fixed = StoreUnlock.patchFinal(target);
                    if (fixed != null) param.setResult(fixed);
                }
            });
            XposedBridge.hookAllMethods(hook, "onRequestOptions", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object[] a = param.args;
                    if (a != null && a.length > 0 && a[0] instanceof String) {
                        HookProbe.noteUrl((String) a[0]);
                    }
                }
            });
            // The original AmapSkinHook$4 hooks SharedPreferencesImpl$EditorImpl
            // .putString() and calls adjustPreference(). For key currentUseSkin
            // it returns compactSkin(active.skin) - the injected lulu skin -
            // whenever the value carries id=101 or resourceId=default. That
            // pins the CURRENT skin to lulu at the SP layer, independently of
            // any JSON rewrite: the map reads currentUseSkin on every start.
            // Neutralise ONLY that branch, keeping theme_local pinning and
            // KEY_DIGITAL_AVATAR_DATA handling intact.
            try {
                XposedBridge.hookAllMethods(hook, "adjustPreference", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object[] a = param.args;
                        if (a == null || a.length < 2 || !(a[0] instanceof String)
                                || !(a[1] instanceof String)) return;
                        if (!"currentUseSkin".equals(a[0])) return;
                        // Return the caller's own value: forceOwned()'s SP pin
                        // is skipped, so the skin the user picked is persisted.
                        param.setResult(a[1]);
                        signal("SKIN_FIX: 已解除噜噜皮肤占用");
                    }
                });
            } catch (Throwable t) {
                note("VIP_BRIDGE_ADJUST_ERROR " + t);
            }
            // DECISIVE FIX: AmapSkinHook.injectInventory() calls
            // withPaidFirst(list, makeOwnedSkin(), "resourceId", "lulu") on
            // EVERY store response. That puts an isUsing=true lulu entry at
            // index 0 AND wipes isUsing on every other skin, so no matter what
            // the user picks, the renderer falls back to lulu. Undoing it in
            // the AFTER chain depended on a shape gate that the real 17.06
            // payload may never satisfy. Stop the injection at its source:
            // return the caller's own list untouched. This is a module-internal
            // JSON helper, NOT a network response hook, so forceOwned()'s
            // early-return red line is untouched.
            try {
                XposedBridge.hookAllMethods(hook, "withPaidFirst", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object[] a = param.args;
                        if (a == null || a.length < 4 || !(a[0] instanceof org.json.JSONArray)) return;
                        boolean lulu = false;
                        if (a[3] instanceof String) {
                            String idv = (String) a[3];
                            lulu = "lulu".equals(idv) || "shuitunlulu".equals(idv);
                        }
                        if (!lulu && a[1] instanceof org.json.JSONObject) {
                            org.json.JSONObject e = (org.json.JSONObject) a[1];
                            lulu = "lulu".equals(e.optString("resourceId", ""))
                                    || "shuitunlulu".equals(e.optString("resourceId", ""))
                                    || "203008912010".equals(e.optString("skuId", ""));
                        }
                        if (!lulu) return;
                        param.setResult(a[0]);
                        signal("SKIN_FIX: 已停止噜噜皮肤注入");
                    }
                });
            } catch (Throwable t) {
                note("VIP_BRIDGE_INJECT_ERROR " + t);
            }
            // Set only after the core hooks registered: a transient failure in
            // an early install call must be retried by the next idempotent caller.
            sInstalled = true;
            note("VIP_BRIDGE installed");
        } catch (Throwable t) {
            note("VIP_BRIDGE_INSTALL_ERROR " + t);
        }
    }

    private static int sSignals;

    /** Bounded, visible proof that the enhancement chain actually runs on the device. */
    private static void signal(String msg) {
        if (sSignals++ >= 3) return;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app == null) return;
            final Object t = Class.forName("android.widget.Toast")
                    .getMethod("makeText", Class.forName("android.content.Context"),
                            CharSequence.class, int.class)
                    .invoke(null, app, msg, 1);
            Runnable show = new Runnable() {
                @Override public void run() {
                    try {
                        Class.forName("android.widget.Toast").getMethod("show").invoke(t);
                    } catch (Throwable ignored) {}
                }
            };
            try {
                Class<?> looper = Class.forName("android.os.Looper");
                Object main = looper.getMethod("getMainLooper").invoke(null);
                Class<?> handler = Class.forName("android.os.Handler");
                Object h = handler.getConstructor(looper).newInstance(main);
                handler.getMethod("post", Runnable.class).invoke(h, show);
            } catch (Throwable ignored) {
                show.run();
            }
        } catch (Throwable ignored) {}
    }

    /** Diagnostics surfaced in the module's 运行环境 page (no logcat needed). */
    public static String diag() {
        return sInstalled ? "VIP_BRIDGE ON" : "VIP_BRIDGE OFF";
    }

    private static void note(String s) {
        try { Log.i(TAG, s); } catch (Throwable ignored) {}
    }
}
