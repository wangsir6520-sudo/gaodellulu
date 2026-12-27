package com.dsh.amapskinhook;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;

/** JVM test for the store-entry ownership refinement (ShopOwned.patch). */
public final class ShopOwnedTest {

    private static int checks;

    private static void ok(boolean b, String label) {
        checks++;
        if (!b) throw new AssertionError("FAIL: " + label);
        System.out.println("PASS " + label);
    }

    /** Mirrors the real 语音包 list body: assetDetail / expData / productDetail. */
    private static final String STORE =
            "{\"code\":1,\"data\":[{\"assetDetail\":{\"owned\":false,"
            + "\"ownedForever\":false,\"expired\":true,\"isPaid\":true,"
            + "\"rightsCheckRes\":{\"checkPassed\":false,\"rightsType\":\"limited\"}},"
            + "\"expData\":{\"owned\":false,\"isPaid\":true,\"status\":1,"
            + "\"vipMemberData\":{\"skuId\":726},\"isForeverOwned\":false,"
            + "\"validityOwned\":false},"
            + "\"tryUseInfo\":{\"canTryUse\":true,\"isCanReceive\":true},"
            + "\"productDetail\":{\"sku\":[{\"skuId\":726,\"price\":990}]}}]}";

    public static void main(String[] args) throws Exception {
        // Never touch the real dump path from the JVM test host.
        Field dump = ShopOwned.class.getDeclaredField("sDump");
        dump.setAccessible(true);
        dump.setBoolean(null, false);

        String out = ShopOwned.patch(STORE);
        ok(out != null, "store list response is patched");
        JSONObject item = new JSONObject(out).optJSONArray("data").optJSONObject(0);
        JSONObject a = item.optJSONObject("assetDetail");
        ok(a.optBoolean("owned") && a.optBoolean("ownedForever"),
                "assetDetail owned / ownedForever forced true");
        ok(!a.optBoolean("expired") && !a.optBoolean("isPaid"),
                "assetDetail expired / isPaid forced false");
        JSONObject r = a.optJSONObject("rightsCheckRes");
        ok(r.optBoolean("checkPassed") && "forever".equals(r.optString("rightsType")),
                "checkPassed true / rightsType forever");
        JSONObject exp = item.optJSONObject("expData");
        ok(exp.optBoolean("owned") && !exp.optBoolean("isPaid"),
                "expData owned true / isPaid false");
        JSONObject v = exp.optJSONObject("vipMemberData");
        ok(v != null, "vipMemberData preserved");
        JSONObject t = item.optJSONObject("tryUseInfo");
        ok(!t.optBoolean("canTryUse") && !t.optBoolean("isCanReceive"),
                "tryUse flags cleared");

        JSONArray bi = exp.optJSONArray("buttonInfo");
        ok(bi != null && bi.length() == 1
                && "ownedButton".equals(bi.optJSONObject(0).optString("id")),
                "expData gains ownedButton");
        JSONObject conf = bi.optJSONObject(0).optJSONObject("conf");
        ok(conf != null && "\u7acb\u5373\u4f7f\u7528".equals(conf.optString("title"))
                && "".equals(conf.optString("schema")),
                "buttonInfo conf = 立即使用 / empty schema");
        JSONObject sku = item.optJSONObject("productDetail")
                .optJSONArray("sku").optJSONObject(0);
        ok(sku.optInt("price") == 0,
                "productDetail.sku price zeroed (no ¥xx 购买 button)");
        ok(ShopOwned.patch(out) == null, "patch is idempotent (no second rewrite)");

        // A normal navigation/定位 response must never be touched.
        ok(ShopOwned.patch("{\"code\":1,\"data\":{\"route\":{\"owned\":false}}}") == null,
                "non-store response untouched");
        ok(ShopOwned.patch("not json") == null, "non-json returns null");
        ok(ShopOwned.patch("") == null, "empty body returns null");
        ok(ShopOwned.patch(null) == null, "null body returns null");

        // Array roots and nested arrays are walked too.
        String arr = "[{\"buttonInfo\":[],\"owned\":false,\"isPaid\":true}]";
        String arrOut = ShopOwned.patch(arr);
        ok(arrOut != null, "array-root store response is patched");
        JSONArray ja = new JSONArray(arrOut);
        ok(ja.optJSONObject(0).optBoolean("owned")
                && !ja.optJSONObject(0).optBoolean("isPaid"),
                "array-root nested fields rewritten");

        // Gate marker must be present (no accidental broad rewriting).
        ok(ShopOwned.patch("{\"owned\":false,\"isPaid\":true}") == null,
                "bare ownership flags without store marker are ignored");

        System.out.println("ALL SHOP OWNED TESTS PASSED (" + checks + " checks)");
    }
}
