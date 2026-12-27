package com.dsh.amapskinhook;

import android.util.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import org.json.JSONObject;

/**
 * Exact hooks derived from the host APK's real method signatures.
 *
 * The previous implementation only inspected String arguments of
 * ModuleRequest.notifyJs / notifyResponse / binaryFetch. Static analysis of
 * Amap 17.06.0.2020 shows the response body actually travels through
 * AosResponse.getResponseBodyString()/getResponseBodyData() and through the
 * JSONObject argument of ModuleRequest.notifyResponse(...), so the old
 * String-only hook never saw the membership / store payloads.
 */
public final class ExactHooks {
    private static final String TAG = "AmapSkinLab";

    private ExactHooks() {}

    public static void install(ClassLoader cl) {
        if (cl == null) return;
        try {
            hookAosBody(cl);
            hookNotifyResponse(cl);
            note("EXACT_HOOKS installed");
        } catch (Throwable t) {
            try { Log.w(TAG, "EXACT_HOOKS_INSTALL_ERROR: " + t); } catch (Throwable ignored) {}
        }
    }

    private static void hookAosBody(ClassLoader cl) {
        Class<?> aos = findClass(HookSpec.AOS_RESPONSE_CLASS, cl);
        if (aos == null) {
            note("EXACT_HOOKS AosResponse missing");
            return;
        }
        for (int i = 0; i < HookSpec.AOS_BODY_METHODS.length; i++) {
            final String name = HookSpec.AOS_BODY_METHODS[i];
            try {
                XposedBridge.hookAllMethods(aos, name, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object r = param.getResult();
                        if (r instanceof String) {
                            String fixed = StoreUnlock.patch((String) r);
                            if (fixed != null) param.setResult(fixed);
                        } else if (r instanceof byte[]) {
                            try {
                                String s = new String((byte[]) r, "UTF-8");
                                String fixed = StoreUnlock.patch(s);
                                if (fixed != null) param.setResult(fixed.getBytes("UTF-8"));
                            } catch (Throwable ignored) {}
                        }
                    }
                });
                note("EXACT_HOOKS " + HookSpec.AOS_RESPONSE_CLASS + "." + name);
            } catch (Throwable ignored) {}
        }
    }

    private static void hookNotifyResponse(ClassLoader cl) {
        Class<?> dispatch = findClass(HookSpec.AJX_DISPATCH_CLASS, cl);
        if (dispatch == null) return;
        try {
            XposedBridge.hookAllMethods(dispatch, HookSpec.AJX_DISPATCH_METHOD, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object[] args = param.args;
                    if (args == null) return;
                    for (int i = 0; i < args.length; i++) {
                        if (args[i] instanceof JSONObject) {
                            if (StoreUnlock.patchJsonObject((JSONObject) args[i])) {
                                note("EXACT_HOOKS notifyResponse JSONObject arg" + i);
                            }
                        }
                    }
                }
            });
            note("EXACT_HOOKS " + HookSpec.AJX_DISPATCH_CLASS + "." + HookSpec.AJX_DISPATCH_METHOD);
        } catch (Throwable ignored) {}
    }

    private static Class<?> findClass(String name, ClassLoader cl) {
        try { return XposedHelpers.findClass(name, cl); } catch (Throwable t) { return null; }
    }

    private static void note(String s) {
        try { Log.i(TAG, s); } catch (Throwable ignored) {}
    }
}
