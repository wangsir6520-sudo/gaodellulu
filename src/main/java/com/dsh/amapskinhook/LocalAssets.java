package com.dsh.amapskinhook;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.util.Iterator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Path A - local asset manifest injection.
 *
 * This class registers NO Xposed hook and never touches a response body. It is
 * invoked exactly once at the tail of SkinModule.onPackageReady(), INSIDE the
 * com.autonavi.minimap process. That matters: the module runs with the target
 * app's uid, so it can read its own external files dir and clear its own private
 * state file even when adb shell has no root.
 *
 * Manifest lookup order:
 *   1. /sdcard/Android/data/com.autonavi.minimap/files/local_assets.json
 *      (app-specific external dir: writable by "adb push", readable by 高德
 *      without any storage permission or root)
 *   2. /sdcard/local_assets/local_assets.json
 *   3. /data/user/0/com.autonavi.minimap/files/local_assets/local_assets.json
 *      (the original root-only path, kept for compatibility)
 *
 * The manifest's "inject" section is copied verbatim into the static JSONObject
 * fields of the ORIGINAL AmapSkinHook (pending / voiceInfoById / laneInfoById /
 * digitalInfoById). The original hook chain then discovers these assets as if
 * the server had delivered them. No original DEX byte is changed and the
 * forceOwned() early-return red line is untouched.
 *
 * Optional top-level "clear_pin_once": a one-shot token. When it changes, the
 * in-memory "active" state is emptied and the persisted pin files are deleted,
 * which is what "清 active pin" does without root. A marker file records the
 * applied token so a user's later skin choice is NOT wiped on every launch.
 */
public final class LocalAssets {

    private static final String TAG = "AmapSkinLab";
    private static final String DIR =
            "/data/user/0/com.autonavi.minimap/files";
    private static final String STATE = DIR + "/.amap_skin_lsp_state.json";
    private static final String LAST_PRODUCT = DIR + "/.amap_skin_lsp_last_product.json";
    private static final String MARKER = DIR + "/local_assets/.pin_cleared_token";
    private static final String[] MANIFESTS = {
            "/sdcard/Android/data/com.autonavi.minimap/files/local_assets.json",
            "/sdcard/local_assets/local_assets.json",
            DIR + "/local_assets/local_assets.json"
    };
    private static final String HOOK_CLASS = "com.dsh.amapskinhook.AmapSkinHook";
    private static final String MODULE_PKG = "com.dsh.amapskinhook";
    private static final String FILE_NAME = "local_assets.json";
    private static final String BUNDLED_ENTRY = "assets/local_assets.json";

    /** Whitelist: only these static JSONObject fields may be written. */
    private static final String[] TARGETS = {
            "pending", "voiceInfoById", "laneInfoById", "digitalInfoById"
    };

    /**
     * Whitelist of static JSONObject fields that MAY be nullified, kept as an
     * optional kill switch only. It is NOT applied by default any more.
     *
     * Reason: makeLuluLaneEntry() reads laneInfoById at its first statement
     * inside a catchall-protected try block. Setting the field to null makes
     * that method return null, so injectInventory() stops injecting the
     * "04111111100007739002" lulu lane entry into every data.list lane array.
     * That used to be enabled to remove the forced default lulu lane, but it
     * also removed the lulu lane-level skin from the 车道级 tab entirely.
     * The forced default is now handled by keepSkin=false + pin clear, so the
     * lane entry injection is restored. Only a manifest that explicitly lists
     * "nullify":["laneInfoById"] turns it off again (debugging / A-B switch).
     */
    private static final String[] NULLIFY = {"laneInfoById"};

    private static boolean sSignalled;
    private static boolean sRetried;

    private LocalAssets() {}

    public static void install() {
        try {
            // AmapSkinHook lives in the module's own class loader (classes2.dex),
            // NOT in the target app's classLoader. Use our own loader.
            Class<?> hook = Class.forName(HOOK_CLASS, false,
                    LocalAssets.class.getClassLoader());

            // No context-free nullify here: the lulu lane-level skin must be
            // injected by the original makeLuluLaneEntry()/injectInventory()
            // chain so it shows up in the 车道级 tab. The optional nullify
            // kill switch is now manifest-driven (applyNullify below) and is
            // off by default, so the cold-start window keeps the injection.
            File f = resolveManifest();
            if (f == null) {
                info("LOCAL_ASSETS no manifest in any candidate path");
                scheduleRetry();
                return;
            }
            String text = readAll(f);
            if (text == null || text.length() < 2) {
                warn("LOCAL_ASSETS empty manifest");
                return;
            }
            // An older external manifest pushed before frame_rate existed wins
            // over the bundled copy. Merge the bundled frame_rate section when
            // the external one lacks it, so trial builds stay self-contained.
            text = mergeBundledFrameRate(text);
            // Store-page owned refinement. AFTER hook on the module's own
            // rewriteResponses(); forceOwned() has already consumed the raw
            // body, so the owned==true early-return red line is untouched.
            ShopOwned.install(text);
            // Native (non-AJX) store channel: 商品详情 / 语音包 / 车标 / 车道级
            // pages render straight from the AOS body and never reach
            // rewriteResponses(). Install the AFTER hook on the host's own
            // response accessor as soon as its ClassLoader is available.
            ClassLoader host = hostLoader();
            if (host != null) {
                NativeStore.install(host, text);
                EntryCleaner.install(host);
                FrameRateUnlock.install(host, text);
            } else {
                // onPackageReady() runs before the host Application is attached;
                // neither the callback thread's context loader nor
                // ActivityThread.currentApplication() can resolve a host class
                // that early. The deferred retry is idempotent for every other
                // step, so reuse it instead of leaving this layer uninstalled.
                info("NATIVE_STORE loader not ready yet");
                scheduleRetry();
            }
            JSONObject root = new JSONObject(text);
            JSONObject inject = root.optJSONObject("inject");
            if (inject == null) {
                info("LOCAL_ASSETS manifest has no inject section");
                return;
            }

            String token = root.optString("clear_pin_once", "");
            if (token.length() > 0) clearPinOnce(hook, token);

            int n = injectFrom(text, hook);
            int z = applyNullify(root, hook);
            info("LOCAL_ASSETS loaded n=" + n + " nullified=" + z
                    + " from " + f.getAbsolutePath());
            if (n > 0) signal("SKIN_LOCAL_ASSETS: 已加载本地资产 " + n + " 项");
        } catch (Throwable t) {
            // Never let a bad manifest affect the original hook chain.
            warn("LOCAL_ASSETS_ERROR " + t);
        }
    }

    /**
     * Resolve the manifest for ANY phone, with no adb and no root.
     *
     * Order:
     *   1. Host app-specific external files dir (Context.getExternalFilesDir) -
     *      resolves the real /storage/emulated/N/Android/data/... path on every
     *      vendor, multi-user profile and work profile automatically.
     *   2. Legacy fixed candidate paths (kept so an adb-pushed override or a
     *      root-placed manifest still wins over the bundled copy).
     *   3. Bundled fallback: assets/local_assets.json inside the module APK is
     *      released into the host's own private files dir. This runs with the
     *      host uid, so writing there needs no storage permission and no su.
     *
     * That makes a plain "install APK + enable module in LSPosed" sufficient
     * on a fresh device; adb becomes an optional debugging/override channel.
     */
    private static File resolveManifest() {
        File ext = externalManifest();
        if (ext != null && ext.isFile() && ext.canRead()) {
            info("LOCAL_ASSETS external manifest " + ext.getAbsolutePath());
            return ext;
        }
        for (int i = 0; i < MANIFESTS.length; i++) {
            File f = new File(MANIFESTS[i]);
            if (f.isFile() && f.canRead()) {
                info("LOCAL_ASSETS external manifest " + f.getAbsolutePath());
                return f;
            }
        }
        String text = bundledManifest();
        if (text == null || text.length() < 2) {
            warn("LOCAL_ASSETS bundled manifest unavailable");
            return null;
        }
        File dest = ext != null ? ext : new File(DIR + "/local_assets/" + FILE_NAME);
        try {
            File dir = dest.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            writeAll(dest, text);
        } catch (Throwable t) {
            warn("LOCAL_ASSETS_RELEASE_ERROR " + t);
        }
        if (dest.isFile() && dest.canRead()) {
            info("LOCAL_ASSETS released bundled manifest -> " + dest.getAbsolutePath());
            return dest;
        }
        return null;
    }

    /** Host's app-specific external dir, resolved by the framework (no hard-coded sdcard). */
    private static File externalManifest() {
        try {
            Context ctx = appContext();
            if (ctx == null) return null;
            File d = ctx.getExternalFilesDir(null);
            if (d == null) return null;
            return new File(d, FILE_NAME);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * onPackageReady() runs before the host Application is attached, so
     * ActivityThread.currentApplication() can still be null at that point.
     * Retry once on the main looper: every step here is idempotent (put
     * overwrite, token-gated pin clear, one-shot Toast), so a second pass is
     * safe and cannot disturb the original hook chain.
     */
    private static void scheduleRetry() {
        if (sRetried) return;
        sRetried = true;
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                public void run() {
                    info("LOCAL_ASSETS deferred retry (Application ready)");
                    install();
                }
            }, 2500);
        } catch (Throwable t) {
            warn("LOCAL_ASSETS_RETRY_ERROR " + t);
        }
    }

    /**
     * If the selected manifest has no frame_rate section, copy the one from the
     * module's bundled manifest. Official builds ship no frame_rate section at
     * all, so this is a no-op for them; trial builds stay enabled even when a
     * stale external manifest without the section is present on the device.
     */
    private static String mergeBundledFrameRate(String text) {
        try {
            JSONObject root = new JSONObject(text);
            if (root.has("frame_rate")) return text;
            String bundled = bundledManifest();
            if (bundled == null) {
                // onPackageReady() runs before the Application exists, so the
                // module APK is not reachable yet. Retry once on the main
                // looper (every install step is idempotent) and merge then.
                info("LOCAL_ASSETS bundled not ready, retry for frame_rate merge");
                scheduleRetry();
                return text;
            }
            JSONObject fr = new JSONObject(bundled).optJSONObject("frame_rate");
            if (fr == null) return text;
            root.put("frame_rate", fr);
            info("LOCAL_ASSETS merged bundled frame_rate");
            return root.toString();
        } catch (Throwable t) {
            warn("LOCAL_ASSETS_MERGE_FR_ERROR " + t);
            return text;
        }
    }
    /** Read the manifest shipped inside the module APK itself. */
    private static String bundledManifest() {
        // Route 1: framework AssetManager via createPackageContext (no path guessing).
        InputStream in = null;
        try {
            Context ctx = appContext();
            if (ctx != null) {
                Context mine = ctx.createPackageContext(MODULE_PKG, 0);
                in = mine.getAssets().open(FILE_NAME);
                String s = readStream(in);
                if (s != null && s.length() > 2) {
                    info("LOCAL_ASSETS bundled via package context");
                    return s;
                }
            } else {
                warn("LOCAL_ASSETS no app context yet (expected on early boot)");
            }
        } catch (Throwable t) {
            warn("LOCAL_ASSETS_BUNDLED_CTX_ERROR " + t);
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }

        // Route 2: module APK sourceDir + ZipFile (works when package context is hidden).
        ZipFile zf = null;
        InputStream zin = null;
        try {
            Context ctx = appContext();
            if (ctx == null) return null;
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(MODULE_PKG, 0);
            if (ai == null || ai.sourceDir == null) {
                warn("LOCAL_ASSETS no module sourceDir");
                return null;
            }
            zf = new ZipFile(ai.sourceDir);
            ZipEntry e = zf.getEntry(BUNDLED_ENTRY);
            if (e == null) {
                warn("LOCAL_ASSETS no bundled entry in " + ai.sourceDir);
                return null;
            }
            zin = zf.getInputStream(e);
            String s = readStream(zin);
            if (s != null && s.length() > 2) {
                info("LOCAL_ASSETS bundled via sourceDir " + ai.sourceDir);
                return s;
            }
            return null;
        } catch (Throwable t) {
            warn("LOCAL_ASSETS_BUNDLED_ERROR " + t);
            return null;
        } finally {
            if (zin != null) try { zin.close(); } catch (Throwable ignored) {}
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
        }
    }

    private static String readStream(InputStream in) {
        if (in == null) return null;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static Context appContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            return (Context) at.getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Resolve the HOST app ClassLoader (the module's own loader cannot see
     * com.amap.bundle.aosservice.response.AosResponse). On LSPosed the
     * callback thread's context loader is normally the host PathClassLoader;
     * the Application's loader is the reliable fallback. Verified by trying
     * to load the AOS response class itself, and never by guessing a path.
     * Returning null is safe: the deferred retry calls install() again.
     */
    private static volatile ClassLoader sHostLoader;

    /** Stash the host ClassLoader from SkinModule.onPackageReady's lpparam. */
    public static void setHostLoader(ClassLoader cl) {
        if (cl != null) sHostLoader = cl;
    }

    private static ClassLoader hostLoader() {
        final String probe = "com.amap.bundle.aosservice.response.AosResponse";
        try {
            ClassLoader early = sHostLoader;
            if (early != null && early.loadClass(probe) != null) return early;
        } catch (Throwable ignored) {}
        try {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            if (cl != null && cl.loadClass(probe) != null) return cl;
        } catch (Throwable ignored) {}
        try {
            Context ctx = appContext();
            if (ctx != null) {
                ClassLoader cl = ctx.getClassLoader();
                if (cl != null && cl.loadClass(probe) != null) return cl;
            }
        } catch (Throwable ignored) {}
        // AmapSkinHook is loaded by the host ClassLoader at handleLoadPackage
        // time, and ModuleRequest is already hooked by the original 2.0 chain.
        // Use that pair as an early probe so EntryCleaner is installed before
        // the first home tool response arrives (~1.3 s before Application ready).
        try {
            ClassLoader cl = Class.forName(
                    "com.dsh.amapskinhook.AmapSkinHook").getClassLoader();
            if (cl != null && cl.loadClass(
                    "com.autonavi.minimap.ajx3.modules.net.ModuleRequest") != null) {
                return cl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * One-shot equivalent of "清 active pin", executed inside the 高德 process.
     * ensureLoaded() has already populated the static "active" field by the time
     * onPackageReady() runs, so deleting the file alone is not enough.
     */
    private static void clearPinOnce(Class<?> hook, String token) {
        try {
            File dir = new File(DIR + "/local_assets");
            if (!dir.isDirectory()) dir.mkdirs();
            File mark = new File(MARKER);
            String done = readAll(mark);
            if (done != null && token.equals(done.trim())) {
                info("LOCAL_ASSETS pin already cleared for " + token);
                return;
            }
            Field f = hook.getDeclaredField("active");
            f.setAccessible(true);
            f.set(null, new JSONObject());
            boolean a = new File(STATE).delete();
            boolean b = new File(LAST_PRODUCT).delete();
            writeAll(mark, token);
            info("LOCAL_ASSETS pin cleared token=" + token
                    + " state=" + a + " last=" + b);
        } catch (Throwable t) {
            warn("LOCAL_ASSETS_PIN_ERROR " + t);
        }
    }

    /** Core injection, package-visible so JVM tests can drive it without adb. */
    static int injectFrom(String text, Class<?> hook) {
        JSONObject root;
        try {
            root = new JSONObject(text);
        } catch (Throwable t) {
            warn("LOCAL_ASSETS_JSON_ERROR " + t);
            return 0;
        }
        JSONObject inject = root.optJSONObject("inject");
        if (inject == null) return 0;
        int n = 0;
        for (int i = 0; i < TARGETS.length; i++) {
            String field = TARGETS[i];
            JSONObject spec = inject.optJSONObject(field);
            if (spec == null) continue;
            JSONObject target = getOrCreate(hook, field);
            if (target == null) continue;
            Iterator<String> keys = spec.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                Object v = spec.opt(k);
                if (v == null || v == JSONObject.NULL) continue;
                try {
                    target.put(k, v);
                    n++;
                } catch (Throwable ignored) {}
            }
        }
        return n;
    }

    /**
     * Apply the optional "nullify" section. Package-visible for JVM tests.
     * Only NULLIFY whitelist members are honoured; everything else is ignored.
     */
    static int applyNullify(JSONObject root, Class<?> hook) {
        org.json.JSONArray arr = root == null ? null : root.optJSONArray("nullify");
        if (arr == null) return 0;
        int n = 0;
        for (int i = 0; i < arr.length(); i++) {
            String name = arr.optString(i, "");
            boolean allowed = false;
            for (int j = 0; j < NULLIFY.length; j++) {
                if (NULLIFY[j].equals(name)) { allowed = true; break; }
            }
            if (!allowed) continue;
            try {
                Field f = hook.getDeclaredField(name);
                f.setAccessible(true);
                f.set(null, null);
                n++;
                info("LOCAL_ASSETS nullified " + name);
            } catch (Throwable t) {
                warn("LOCAL_ASSETS_NULLIFY_ERROR " + name + " " + t);
            }
        }
        return n;
    }

    private static JSONObject getOrCreate(Class<?> hook, String name) {
        try {
            Field f = hook.getDeclaredField(name);
            f.setAccessible(true);
            Object v = f.get(null);
            if (v instanceof JSONObject) return (JSONObject) v;
            JSONObject fresh = new JSONObject();
            f.set(null, fresh);
            return fresh;
        } catch (Throwable t) {
            warn("LOCAL_ASSETS_FIELD_ERROR " + name + " " + t);
            return null;
        }
    }

    private static String readAll(File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static void writeAll(File f, String s) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f);
            out.write(s.getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }

    /** Logging must never be able to break the install path (android.jar stub throws). */
    private static void info(String s) {
        try { Log.i(TAG, s); } catch (Throwable ignored) {}
    }

    private static void warn(String s) {
        try { Log.w(TAG, s); } catch (Throwable ignored) {}
    }

    /** One-shot visible signal in the target process, so no logcat is required. */
    private static void signal(final String msg) {
        if (sSignalled) return;
        sSignalled = true;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app == null) return;
            final android.content.Context ctx = (android.content.Context) app;
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                public void run() {
                    try {
                        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }
}
