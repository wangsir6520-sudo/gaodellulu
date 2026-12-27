package com.dsh.amapskinhook;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Store-page ownership refinement.
 *
 * The ORIGINAL AmapSkinHook (classes.dex, byte-identical to the 2.0 baseline)
 * only neutralises the "use a paid resource" failure responses:
 *   - carLogo/is_used  -> code 13023 rewritten to success, active.logo committed
 *   - theme/voice/resource/info -> exp_data voice object marked owned
 *   - vassets/use (resourceType=41) -> ACTIVATED_PAID_LANE
 * and forceOwned() rewrites a PRODUCT DETAIL response, but ONLY when the body
 * contains BOTH "assetDetails" and "skuInfo" (plus "expData").
 *
 * The 语音包 / 车标 / 车道级 entry pages use combinedChildBySkuId and other
 * shopping_mall list shapes which do NOT contain that pair. forceOwned() returns
 * immediately, so those pages still render "付费 / 去活动专区获取". That is exactly
 * the "只有皮肤页进入是直接使用" symptom.
 *
 * Insertion point is the proven-safe one: an AFTER hook on the module's own
 * rewriteResponses(String). forceOwned() has already consumed the ORIGINAL raw
 * body, so its "assetDetails.owned == true -> immediate return" red line cannot
 * be triggered by us. We only refine the OUTPUT JSON before it reaches JS.
 *
 * No before-hook, no AosResponse/getResponseBodyString/notifyResponse/fetch
 * patching, no classes.dex byte changed. Rules live in the manifest's
 * "shop_owned" section, so tuning needs only an adb push (or a bundled
 * manifest update), never a rebuild.
 */
public final class ShopOwned {

    private static final String TAG = "AmapSkinLab";
    private static final String DUMP_DIR =
            "/sdcard/Android/data/com.autonavi.minimap/files/resp_dump";

    /** Narrow gate: only store/asset responses are ever considered. */
    private static final String[] STORE_MARKERS = {
            "assetDetails", "skuInfo", "expData", "buttonInfo",
            "exp_data", "logo_info", "combinedChildBySkuId", "shopping_mall",
            "rightsCheckRes", "vipMemberData", "tryUseInfo"
    };

    /** Keys forceOwned() itself sets true; safe to normalise anywhere in a store body. */
    private static final String[] DEFAULT_TRUE_KEYS = {
            "owned", "ownedForever", "checkPassed", "isForeverOwned", "validityOwned"
    };
    /** Keys forceOwned() itself clears; plus generic paid / activity-zone flags. */
    private static final String[] DEFAULT_FALSE_KEYS = {
            "expired", "isPaid", "isViewPaid", "canTryUse", "isCanReceive",
            "needJoin", "isVipMemberExclusiveBuyProduct", "isVipExclusiveBuyProduct"
    };
    /** Formatted price strings: the native/AJX button renders ¥ + priceFormat. */
    private static final Set<String> PRICE_STR = toSet(new String[]{
            "priceFormat", "originalPriceFormat", "discountPriceFormat"
    });
    /** Order-jump schemas: leave them set and the button opens the pay page. */
    private static final Set<String> CLEAR_KEYS = toSet(new String[]{
            "buySchema", "abJumpSchema"
    });

    private static boolean sInstalled;
    private static Set<String> sTrueKeys = toSet(DEFAULT_TRUE_KEYS);
    private static Set<String> sFalseKeys = toSet(DEFAULT_FALSE_KEYS);
    private static boolean sDump = false;
    private static boolean sInjectButton = true;
    private static boolean sZeroPrice = true;
    private static boolean sClearSchema = true;
    private static int sDumpLimit = 8;
    private static int sDumpCount;

    private ShopOwned() {}

    /** Called once from LocalAssets.install() with the resolved manifest text. */
    public static synchronized void install(String manifestText) {
        configure(manifestText);
        if (sInstalled) return;
        try {
            Class<?> hook = Class.forName("com.dsh.amapskinhook.AmapSkinHook", false,
                    ShopOwned.class.getClassLoader());
            XposedBridge.hookAllMethods(hook, "rewriteResponses", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof String)) {
                            Object[] a = param.args;
                            if (a == null || a.length == 0 || !(a[0] instanceof String)) return;
                            r = a[0];
                        }
                        String s = (String) r;
                        String fixed = patch(s);
                        if (fixed != null) s = fixed;
                        // Exact-ID Chouchou refinement in the same AFTER chain:
                        // single hook keeps ordering deterministic and never
                        // touches non-Chouchou responses (e.g. "我的" / details).
                        String zfixed = ZhouUnlock.patch(s);
                        if (zfixed != null) s = zfixed;
                        String afixed = ZhouUnlock.patchAct(s);
                        if (afixed != null) s = afixed;
                        String cfixed = ZhouUnlock.patchAssetInfo(s);
                        if (cfixed != null) s = cfixed;
                        String ufixed = ZhouUnlock.patchCarLogoUse(s);
                        if (ufixed != null) s = ufixed;
                        if (s != r) param.setResult(s);
                    } catch (Throwable ignored) {}
                }
            });
            sInstalled = true;
            note("SHOP_OWNED installed after rewriteResponses");
        } catch (Throwable t) {
            note("SHOP_OWNED_INSTALL_ERROR " + t);
        }
    }

    private static void configure(String text) {
        if (text == null) return;
        try {
            JSONObject root = new JSONObject(text);
            JSONObject cfg = root.optJSONObject("shop_owned");
            if (cfg == null) return;
            JSONArray t = cfg.optJSONArray("true_keys");
            if (t != null && t.length() > 0) sTrueKeys = toSet(arrayToStrings(t));
            JSONArray f = cfg.optJSONArray("false_keys");
            if (f != null && f.length() > 0) sFalseKeys = toSet(arrayToStrings(f));
            if (cfg.has("dump")) sDump = cfg.optBoolean("dump", true);
            if (cfg.has("inject_button")) sInjectButton = cfg.optBoolean("inject_button", true);
            if (cfg.has("zero_price")) sZeroPrice = cfg.optBoolean("zero_price", true);
            if (cfg.has("clear_schema")) sClearSchema = cfg.optBoolean("clear_schema", true);
            if (cfg.has("dump_limit")) sDumpLimit = cfg.optInt("dump_limit", 8);
        } catch (Throwable t) {
            note("SHOP_OWNED_CONFIG_ERROR " + t);
        }
    }

    /** Package-visible for JVM tests. Returns a new body, or null when unchanged. */
    static String patch(String body) {
        if (body == null || body.length() < 8) return null;
        char c = body.charAt(0);
        if (c != '{' && c != '[') return null;
        boolean store = false;
        for (int i = 0; i < STORE_MARKERS.length; i++) {
            if (body.indexOf(STORE_MARKERS[i]) >= 0) { store = true; break; }
        }
        if (!store) return null;
        if (sDump) dump(body);
        try {
            Object root = (c == '[') ? new JSONArray(body) : new JSONObject(body);
            int n = walk(root);
            if (n == 0) return null;
            String out = root.toString();
            if (out.equals(body)) return null;
            note("SHOP_OWNED patched keys=" + n + " len=" + out.length());
            return out;
        } catch (Throwable t) {
            note("SHOP_OWNED_PATCH_ERROR " + t);
            return null;
        }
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
                if (sTrueKeys.contains(k) && Boolean.FALSE.equals(v)) {
                    j.put(k, true);
                    n++;
                } else if (sFalseKeys.contains(k) && Boolean.TRUE.equals(v)) {
                    j.put(k, false);
                    n++;
                } else if ("rightsType".equals(k) && v instanceof String
                        && !"forever".equals(v)) {
                    j.put(k, "forever");
                    n++;
                } else if (sZeroPrice && "price".equals(k) && v instanceof Number
                        && ((Number) v).doubleValue() > 0) {
                    // The detail page renders ¥xx 购买 from productDetail.sku[0].price
                    // (cents), independently of owned / buttonInfo. Zero it so
                    // the entry becomes free instead of showing a pay button.
                    j.put(k, 0);
                    n++;
                } else if (sZeroPrice && PRICE_STR.contains(k) && v instanceof String
                        && !isZeroString((String) v)) {
                    j.put(k, "0.00");
                    n++;
                } else if (sClearSchema && CLEAR_KEYS.contains(k)
                        && v instanceof String && ((String) v).length() > 0) {
                    j.put(k, "");
                    n++;
                }
                n += walk(v);
            }
            // The store LIST response carries expData (owned/isPaid/vipMemberData)
            // but NO buttonInfo, so the detail page falls back to "¥xx 购买" or
            // "去活动专区获取". forceOwned() normally injects buttonInfo but only
            // runs for the assetDetails+skuInfo product-detail shape. Do the same
            // here, on the OUTPUT of rewriteResponses(), for every expData node.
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

    /** Bounded dump of store responses, so the real shape can be inspected by adb. */
    private static void dump(String body) {
        if (sDumpCount >= sDumpLimit) return;
        FileOutputStream out = null;
        try {
            File dir = new File(DUMP_DIR);
            if (!dir.isDirectory()) dir.mkdirs();
            File f = new File(dir, "resp_" + (++sDumpCount) + ".json");
            out = new FileOutputStream(f);
            out.write(body.getBytes("UTF-8"));
            note("SHOP_OWNED dump " + f.getAbsolutePath() + " len=" + body.length());
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean isZeroString(String s) {
        String t = s.trim();
        return t.equals("0") || t.equals("0.0") || t.equals("0.00")
                || t.equals("0.000");
    }

    private static String[] arrayToStrings(JSONArray a) {
        String[] r = new String[a.length()];
        for (int i = 0; i < a.length(); i++) r[i] = a.optString(i, "");
        return r;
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
