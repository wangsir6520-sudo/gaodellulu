package com.dsh.amapskinhook;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Executable simulation of the enhancement hook chain on a desktop JVM.
 *
 * Verifies the exact contract that must hold on device:
 *   1) VipBridge installs ONLY on AmapSkinHook (never on host network classes).
 *   2) The AFTER callback actually reaches StoreUnlock.patchFinal().
 *   3) It rewrites the 17.06 store payload even when forceOwned() would have
 *      early-returned (data.assetDetails.owned == true).
 *   4) Non-store traffic is untouched.
 *   5) StoreUnlock.install() registers only the 5 SharedPreferences hooks.
 */
public class ChainTest {
    private static int checks;

    private static void ok(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        checks++;
        System.out.println("PASS " + msg);
    }

    private static XC_MethodHook.MethodHookParam param(Object result, Object[] args) {
        XC_MethodHook.MethodHookParam p = new XC_MethodHook.MethodHookParam();
        p.result = result;
        p.args = args;
        return p;
    }

    private static void fireAfter(XC_MethodHook cb, XC_MethodHook.MethodHookParam p) throws Exception {
        Method m = XC_MethodHook.class.getDeclaredMethod(
                "afterHookedMethod", XC_MethodHook.MethodHookParam.class);
        m.setAccessible(true);
        m.invoke(cb, p);
    }

    private static boolean truthyCheck(Object v) {
        if (v instanceof Boolean) return ((Boolean) v).booleanValue();
        if (v instanceof Number) return ((Number) v).longValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).toLowerCase(java.util.Locale.ROOT);
            return "true".equals(s) || "1".equals(s);
        }
        return false;
    }

    private static JSONObject findById(JSONArray a, String id) {
        for (int i = 0; i < a.length(); i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject && id.equals(((JSONObject) v).optString("resourceId", "")))
                return (JSONObject) v;
        }
        return null;
    }

    private static void fireBefore(XC_MethodHook cb, XC_MethodHook.MethodHookParam p) throws Exception {
        Method m = XC_MethodHook.class.getDeclaredMethod(
                "beforeHookedMethod", XC_MethodHook.MethodHookParam.class);
        m.setAccessible(true);
        m.invoke(cb, p);
    }

    private static final String TRAFFIC =
            "{\"code\":0,\"data\":{\"roads\":[{\"speed\":42,\"status\":\"smooth\"}],\"ts\":1766640000}}";

    /** Mirrors the 17.06 store payload AFTER AmapSkinHook.forceOwned/rewriteResponses. */
    private static final String STORE_PAGE =
            "{\"code\":\"1\",\"result\":\"true\",\"data\":{"
            + "\"skuInfo\":{\"skuId\":\"203008912010\",\"skuName\":\"水豚噜噜\"},"
            + "\"assetDetails\":{\"owned\":true,\"ownedForever\":true,\"expired\":false},"
            + "\"expData\":{"
            + "\"vipMemberData\":{\"isForeverOwned\":false,\"validityOwned\":false,\"isVip\":false},"
            + "\"rightsCheckRes\":{\"checkPassed\":false,\"rightsType\":\"pay\"},"
            + "\"tryUseInfo\":{\"canTryUse\":true,\"isCanReceive\":true},"
            + "\"priceText\":\"¥25.00购买\",\"salePrice\":2500,"
            + "\"buttonInfo\":[{\"type\":\"activityButton\",\"conf\":{\"title\":\"去活动专区获取\","
            + "\"schema\":\"amapuri://activity/zone?id=9\"}}],"
            + "\"guessLike\":[{\"skuId\":\"999\"}]}}}";

    private static void assertStoreUnlocked(String out, String label) throws Exception {
        ok(out != null, label + ": AFTER chain produced a result");
        JSONObject exp = new JSONObject(out).getJSONObject("data").getJSONObject("expData");
        JSONObject btn = exp.getJSONArray("buttonInfo").getJSONObject(0);
        ok("ownedButton".equals(btn.optString("id", "")), label + ": buttonInfo.id -> ownedButton");
        ok("ownedButton".equals(btn.getString("type")), label + ": buttonInfo.type -> ownedButton");
        JSONObject conf = btn.getJSONObject("conf");
        ok("立即使用".equals(conf.getString("title")), label + ": button title -> 立即使用");
        // Original forceOwned() builds an ownedButton with an EMPTY schema; the
        // A2UI front-end runs the local "use" flow instead of jumping to the
        // activity zone. A leftover activity schema is the failure symptom.
        ok("".equals(conf.optString("schema", "")),
                label + ": activity-zone schema cleared (local use flow)");
        ok((("立即使用".equals(exp.getString("priceText")))
                || "0".equals(exp.getString("priceText"))) && exp.getInt("salePrice") == 0,
                label + ": price removed");
        JSONObject vm = exp.getJSONObject("vipMemberData");
        ok(vm.getBoolean("isForeverOwned") && vm.getBoolean("validityOwned") && vm.getBoolean("isVip"),
                label + ": vipMemberData forced");
        JSONObject rr = exp.getJSONObject("rightsCheckRes");
        ok(rr.getBoolean("checkPassed") && "forever".equals(rr.getString("rightsType")),
                label + ": rightsCheckRes forced");
        JSONObject tu = exp.getJSONObject("tryUseInfo");
        ok(!tu.getBoolean("canTryUse") && !tu.getBoolean("isCanReceive"),
                label + ": tryUseInfo disabled");
        ok(!exp.has("guessLike"), label + ": 猜你喜欢 removed");
    }

    public static void main(String[] args) throws Exception {
        XposedBridge.clearHooks();

        // ---- 1. VipBridge installs on the ORIGINAL module class only ----
        VipBridge.install();
        List<XposedBridge.HookRecord> recs = new ArrayList<XposedBridge.HookRecord>(XposedBridge.getHooks());
        ok(recs.size() == 4, "VipBridge registered exactly 4 hooks (got " + recs.size() + ")");
        for (XposedBridge.HookRecord r : recs) {
            ok(r.clazz != null && "com.dsh.amapskinhook.AmapSkinHook".equals(r.clazz.getName()),
                    "hook target is original AmapSkinHook only: " + r);
        }
        boolean hasRewrite = false, hasOptions = false, hasAdjust = false, hasInject = false;
        XC_MethodHook rewriteCb = null, optionsCb = null, adjustCb = null, injectCb = null;
        for (XposedBridge.HookRecord r : recs) {
            if ("rewriteResponses".equals(r.methodName)) { hasRewrite = true; rewriteCb = r.callback; }
            if ("onRequestOptions".equals(r.methodName)) { hasOptions = true; optionsCb = r.callback; }
            if ("adjustPreference".equals(r.methodName)) { hasAdjust = true; adjustCb = r.callback; }
            if ("withPaidFirst".equals(r.methodName)) { hasInject = true; injectCb = r.callback; }
        }
        ok(hasRewrite, "AFTER hook on rewriteResponses registered");
        ok(hasOptions, "BEFORE hook on onRequestOptions registered");
        ok(hasAdjust, "BEFORE hook on adjustPreference registered (SP-layer pin)");
        ok(hasInject, "BEFORE hook on withPaidFirst registered (stop lulu injection)");

        // ---- 1b. SP-layer pin neutralised for currentUseSkin only ----
        String userSkin = "{\"resourceId\":\"203008912099\",\"id\":\"777\",\"name\":\"other\"}";
        XC_MethodHook.MethodHookParam pA = param(null,
                new Object[]{"currentUseSkin", userSkin});
        fireBefore(adjustCb, pA);
        ok(userSkin.equals(pA.getResult()),
                "currentUseSkin: adjustPreference returns the user's own value");
        ok(userSkin.equals(pA.args[1]), "currentUseSkin: args left untouched");
        String themeLocal = "some_other_theme";
        XC_MethodHook.MethodHookParam pB = param(null,
                new Object[]{"theme_local", themeLocal});
        fireBefore(adjustCb, pB);
        ok(pB.getResult() == null,
                "theme_local: original keep/pin behaviour preserved");
        XC_MethodHook.MethodHookParam pC = param(null,
                new Object[]{"KEY_DIGITAL_AVATAR_DATA", "{}"});
        fireBefore(adjustCb, pC);
        ok(pC.getResult() == null, "digital avatar handling preserved");

        // ---- 1c. lulu injection stopped at the source ----
        JSONArray realList = new JSONArray();
        realList.put(new JSONObject().put("resourceId", "other_skin").put("isUsing", true));
        JSONObject luluEntry = new JSONObject().put("resourceId", "lulu").put("isUsing", true);
        XC_MethodHook.MethodHookParam pI = param(null,
                new Object[]{realList, luluEntry, "resourceId", "lulu"});
        fireBefore(injectCb, pI);
        ok(realList == pI.getResult(),
                "lulu injection: returns the caller's own list untouched");
        ok(truthyCheck(realList.getJSONObject(0).opt("isUsing")),
                "lulu injection: server isUsing survives (not wiped)");
        ok(realList.length() == 1, "lulu injection: no extra entry at index 0");
        JSONArray logoList = new JSONArray();
        logoList.put(new JSONObject().put("resourceId", "logo_x"));
        XC_MethodHook.MethodHookParam pI2 = param(null,
                new Object[]{logoList, new JSONObject().put("resourceId", "logo_free"),
                        "resourceId", "logo_free"});
        fireBefore(injectCb, pI2);
        ok(pI2.getResult() == null,
                "non-lulu withPaidFirst (logo/lane/voice) left to the original module");

        // Idempotency: LocalVip.install() and StoreUnlock.install() call it again.
        VipBridge.install();
        ok(XposedBridge.getHooks().size() == 4, "VipBridge.install() is idempotent");

        // ---- 2. AFTER chain rewrites the store payload ----
        XC_MethodHook.MethodHookParam p1 = param(STORE_PAGE, new Object[]{STORE_PAGE});
        fireAfter(rewriteCb, p1);
        assertStoreUnlocked((String) p1.getResult(), "AFTER(result)");

        // ---- 3. Traffic responses are untouched ----
        XC_MethodHook.MethodHookParam p2 = param(TRAFFIC, new Object[]{TRAFFIC});
        fireAfter(rewriteCb, p2);
        ok(TRAFFIC.equals(p2.getResult()), "AFTER leaves non-store traffic byte-identical");

        // ---- 4. Fallback branch: rewriteResponses returned null ----
        XC_MethodHook.MethodHookParam p3 = param(null, new Object[]{STORE_PAGE});
        fireAfter(rewriteCb, p3);
        assertStoreUnlocked((String) p3.getResult(), "AFTER(result==null fallback)");

        // ---- 5. onRequestOptions probe never mutates args ----
        String url = "https://m.amap.com/ws/asset/detail?skuId=203008912010";
        XC_MethodHook.MethodHookParam p4 = param(null, new Object[]{url});
        fireBefore(optionsCb, p4);
        ok(url.equals(p4.args[0]), "onRequestOptions probe is read-only");

        // ---- 5b. REAL device shape with a server-side selection signal ----
        // args[0] = rewriteResponses INPUT (server truth, lulu not yet injected).
        // result  = rewriteResponses OUTPUT (lulu at index 0, every other
        //           isUsing replaced by Integer 0 by withPaidFirst).
        String preInject = "{\"code\":0,\"data\":{\"skinList\":["
                + "{\"resourceId\":\"other_skin\",\"skuId\":\"203008912099\",\"isUsing\":true,"
                + "\"owned\":false,\"status\":1,\"needPay\":true,\"isLocked\":true},"
                + "{\"resourceId\":\"free_skin\",\"skuId\":\"203008912088\",\"isUsing\":false,"
                + "\"owned\":true,\"status\":1}]}}";
        String postInject = "{\"code\":0,\"data\":{\"skinList\":["
                + "{\"resourceId\":\"lulu\",\"skuId\":\"203008912010\",\"isUsing\":true,"
                + "\"owned\":true,\"ownedForever\":true,\"expired\":false,\"status\":4},"
                + "{\"resourceId\":\"other_skin\",\"skuId\":\"203008912099\",\"isUsing\":0,"
                + "\"owned\":false,\"status\":1,\"needPay\":true,\"isLocked\":true},"
                + "{\"resourceId\":\"free_skin\",\"skuId\":\"203008912088\",\"isUsing\":0,"
                + "\"owned\":true,\"status\":1}]}}";
        XC_MethodHook.MethodHookParam p5 = param(postInject, new Object[]{preInject});
        fireAfter(rewriteCb, p5);
        String sout = (String) p5.getResult();
        ok(sout != null, "real shape: AFTER chain produced a result");
        JSONArray list = new JSONObject(sout).getJSONObject("data").getJSONArray("skinList");
        JSONObject lulu = findById(list, "lulu");
        JSONObject other = findById(list, "other_skin");
        JSONObject free = findById(list, "free_skin");
        ok(lulu != null && other != null && free != null,
                "real shape: all three entries preserved");
        ok(!truthyCheck(lulu.opt("isUsing")), "real shape: injected lulu isUsing cleared");
        ok(!"lulu".equals(list.getJSONObject(0).optString("resourceId", "")),
                "real shape: injected lulu moved off index 0");
        ok(truthyCheck(other.opt("isUsing")), "real shape: server-selected skin isUsing restored");
        ok(other.opt("isUsing") instanceof Integer,
                "real shape: isUsing keeps Integer type from withPaidFirst (no type flip)");
        ok(!truthyCheck(free.opt("isUsing")), "real shape: unrelated skin isUsing untouched");
        ok(other.getBoolean("owned") && !other.getBoolean("needPay") && !other.getBoolean("isLocked"),
                "real shape: selected skin entitlement unlocked");
        ok(lulu.getInt("status") == 4 && other.getInt("status") == 1 && free.getInt("status") == 1,
                "real shape: status values untouched (no forced status=4)");
        ok("203008912099".equals(other.getString("skuId")),
                "real shape: resource ids untouched");
        ok(sout.length() > postInject.length() - 60 && sout.length() < postInject.length() + 400,
                "real shape: rewrite stays in-place (no wholesale payload replacement)");

        // ---- 5c. NO server selection signal: forced injection must still be undone ----
        // Most likely real-world shape: isUsing is local UI state, so the
        // server list has no truthy isUsing at all. The fix must not depend on
        // observeOriginal() ever finding a selected asset.
        String preNoSel = "{\"code\":0,\"data\":{\"skinList\":["
                + "{\"resourceId\":\"other_skin\",\"skuId\":\"203008912099\",\"isUsing\":false,"
                + "\"owned\":true,\"status\":1},"
                + "{\"resourceId\":\"free_skin\",\"skuId\":\"203008912088\",\"isUsing\":false,"
                + "\"owned\":true,\"status\":1}]}}";
        String postNoSel = "{\"code\":0,\"data\":{\"skinList\":["
                + "{\"resourceId\":\"lulu\",\"skuId\":\"203008912010\",\"isUsing\":true,"
                + "\"owned\":true,\"ownedForever\":true,\"expired\":false,\"status\":4},"
                + "{\"resourceId\":\"other_skin\",\"skuId\":\"203008912099\",\"isUsing\":0,"
                + "\"owned\":true,\"status\":1},"
                + "{\"resourceId\":\"free_skin\",\"skuId\":\"203008912088\",\"isUsing\":0,"
                + "\"owned\":true,\"status\":1}]}}";
        XC_MethodHook.MethodHookParam p5c = param(postNoSel, new Object[]{preNoSel});
        fireAfter(rewriteCb, p5c);
        String cout = (String) p5c.getResult();
        ok(cout != null, "no-signal shape: AFTER chain produced a result");
        JSONArray clist = new JSONObject(cout).getJSONObject("data").getJSONArray("skinList");
        JSONObject clulu = findById(clist, "lulu");
        ok(clulu != null && !truthyCheck(clulu.opt("isUsing")),
                "no-signal shape: injected lulu isUsing cleared without any selection signal");
        ok(!"lulu".equals(clist.getJSONObject(0).optString("resourceId", "")),
                "no-signal shape: injected lulu moved off index 0");
        ok(findById(clist, "other_skin") != null && findById(clist, "free_skin") != null,
                "no-signal shape: original entries intact");
        ok(clulu.getInt("status") == 4,
                "no-signal shape: status untouched");

        // Lulu-only list (user has not chosen another skin) must stay as-is.
        String luluOnly = "{\"code\":0,\"data\":{\"skinList\":["
                + "{\"resourceId\":\"lulu\",\"skuId\":\"203008912010\",\"isUsing\":true,"
                + "\"owned\":true,\"status\":4}]}}";
        XC_MethodHook.MethodHookParam p6 = param(luluOnly, new Object[]{luluOnly});
        fireAfter(rewriteCb, p6);
        if (p6.getResult() != null) {
            JSONArray lo = new JSONObject((String) p6.getResult())
                    .getJSONObject("data").getJSONArray("skinList");
            ok(truthyCheck(lo.getJSONObject(0).opt("isUsing")),
                    "skin list: lulu-only keeps isUsing (conservative)");
        } else {
            ok(true, "skin list: lulu-only untouched (no rewrite)");
        }

        // A POI / navigation array must never be treated as an asset list.
        String poi = "{\"code\":0,\"data\":{\"pois\":["
                + "{\"id\":1,\"name\":\"a\",\"status\":1},{\"id\":2,\"name\":\"b\",\"status\":2}]}}";
        XC_MethodHook.MethodHookParam p7 = param(poi, new Object[]{poi});
        fireAfter(rewriteCb, p7);
        Object r7 = p7.getResult();
        ok(!(r7 instanceof String) || ((String) r7).indexOf("\"isUsing\"") < 0,
                "POI array not mistaken for a skin list");

        // ---- 6. StoreUnlock.install() registers only the 5 SP hooks ----
        XposedBridge.clearHooks();
        StoreUnlock.install(ChainTest.class.getClassLoader(), new Config());
        List<String> methods = new ArrayList<String>();
        for (XposedBridge.HookRecord r : XposedBridge.getHooks()) methods.add(r.methodName);
        ok(methods.size() == 5, "StoreUnlock.install registers 5 hooks (got " + methods + ")");
        for (String forbidden : new String[]{"notifyJs", "notifyResponse", "binaryFetch",
                "fetch", "formatMockData", "getResponseBodyString", "getResponseBodyData",
                "onSuccess", "string"}) {
            ok(!methods.contains(forbidden), "no pre-emptive raw-body hook: " + forbidden);
        }
        // VipBridge is called once more but stays idempotent within this JVM.
        System.out.println("HOOKS=" + methods);

        System.out.println("ALL CHAIN TESTS PASSED (" + checks + " checks)");
    }
}
