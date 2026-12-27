package com.dsh.amapskinhook;

import org.json.JSONArray;
import org.json.JSONObject;

public class StoreUnlockTest {
    public static void main(String[] args) throws Exception {
        String traffic = "{\"code\":0,\"data\":{\"roads\":[{\"speed\":42,\"status\":\"smooth\"},{\"speed\":18,\"status\":\"slow\"}],\"ts\":1766640000}}";
        if (StoreUnlock.patch(traffic) != null) throw new AssertionError("traffic must not change");
        System.out.println("traffic unchanged: true");

        String detail = "{\"code\":\"1\",\"data\":{\"skuInfo\":{\"skuId\":\"203008912010\",\"skuName\":\"水豚噜噜\"},"
                + "\"assetDetails\":{\"owned\":false,\"ownedForever\":false,\"expired\":true,"
                + "\"rightsCheckRes\":{\"checkPassed\":false,\"rightsType\":\"pay\"}},"
                + "\"buttonInfo\":[{\"type\":\"buyButton\",\"conf\":{\"title\":\"¥25.00购买\",\"schema\":\"amapuri://skin/detail?id=844\"}}],"
                + "\"guessLike\":[{\"skuId\":\"999\"}],\"recommendList\":[{\"title\":\"猜你喜欢\"}]}}";
        String r1 = StoreUnlock.patch(detail);
        if (r1 == null) throw new AssertionError("store detail must be patched");
        JSONObject d = new JSONObject(r1).getJSONObject("data");
        JSONObject a = d.getJSONObject("assetDetails");
        if (!a.getBoolean("owned") || !a.getBoolean("ownedForever") || a.getBoolean("expired")) {
            throw new AssertionError("ownership not unlocked");
        }
        JSONObject rights = a.getJSONObject("rightsCheckRes");
        if (!rights.getBoolean("checkPassed") || !"forever".equals(rights.getString("rightsType"))) {
            throw new AssertionError("rights not unlocked");
        }
        JSONArray btns = d.getJSONArray("buttonInfo");
        JSONObject b0 = btns.getJSONObject(0);
        // Shape must match the ORIGINAL AmapSkinHook.forceOwned() ownedButton:
        // {"id":"ownedButton","conf":{"title":"立即使用","schema":""}}.
        if (!"ownedButton".equals(b0.optString("id", ""))
                || !"立即使用".equals(b0.getJSONObject("conf").getString("title"))
                || !"".equals(b0.getJSONObject("conf").getString("schema"))) {
            throw new AssertionError("button not converted properly: " + btns);
        }
        if (d.has("guessLike") || d.has("recommendList")) throw new AssertionError("feed not removed");
        System.out.println("store detail unlocked + feed removed: true");

        String vip = "{\"data\":{\"userVipInfo\":{\"isVip\":false,\"vipLevel\":0,\"vipExpireTime\":0,\"memberType\":\"NORMAL\"}}}";
        String r2 = StoreUnlock.patch(vip);
        if (r2 == null) throw new AssertionError("vip must be patched");
        JSONObject vi = new JSONObject(r2).getJSONObject("data").getJSONObject("userVipInfo");
        if (!vi.getBoolean("isVip") || vi.getInt("vipLevel") < 8 || vi.getLong("vipExpireTime") < 4102444800000L) {
            throw new AssertionError("vip not patched");
        }
        System.out.println("vip patched: true");

        // Amap 17.06 activity-package page: "去活动专区获取" button + membership state.
        String activity = "{\"code\":0,\"data\":{\"title\":\"懒羊羊\",\"vipStatus\":false,\"memberStatus\":\"NORMAL\","
                + "\"buttonInfo\":[{\"type\":\"activityButton\",\"conf\":{\"title\":\"去活动专区获取\","
                + "\"schema\":\"amapuri://activity/zone?id=9\"}}]}}";
        String r4 = StoreUnlock.patch(activity);
        if (r4 == null) throw new AssertionError("activity page must be patched");
        JSONObject ad = new JSONObject(r4).getJSONObject("data");
        JSONObject ab = ad.getJSONArray("buttonInfo").getJSONObject(0);
        if (!"ownedButton".equals(ab.optString("id", ""))
                || !"立即使用".equals(ab.getJSONObject("conf").getString("title"))
                || !"".equals(ab.getJSONObject("conf").getString("schema"))) {
            throw new AssertionError("activity button not converted: " + ab);
        }
        if (!ad.getBoolean("vipStatus")) {
            throw new AssertionError("vipStatus not forced: " + ad.opt("vipStatus"));
        }
        System.out.println("activity button + vipStatus patched: true");

        // Exact hook path: notifyResponse carries an already-parsed JSONObject.
        JSONObject body = new JSONObject("{\"data\":{\"owned\":false,\"isVip\":false,\"payStatus\":0}}");
        if (!StoreUnlock.patchJsonObject(body)) throw new AssertionError("JSONObject body must be patched");
        JSONObject bd = body.getJSONObject("data");
        if (!bd.getBoolean("owned") || !bd.getBoolean("isVip")) {
            throw new AssertionError("JSONObject entitlement not unlocked: " + bd);
        }
        System.out.println("JSONObject body patched: true");

        // Final-stage chain: runs AFTER AmapSkinHook.forceOwned()/rewriteResponses().
        // Reproduces the two screenshots: "去活动专区获取" + "¥25.00购买" + VIP label.
        if (StoreUnlock.patchFinal(traffic) != null) {
            throw new AssertionError("final stage must not touch traffic responses");
        }
        String page = "{\"code\":\"1\",\"result\":\"true\",\"data\":{"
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
        String rf = StoreUnlock.patchFinal(page);
        if (rf == null) throw new AssertionError("final stage must patch the store page");
        JSONObject fd = new JSONObject(rf).getJSONObject("data");
        JSONObject exp = fd.getJSONObject("expData");
        JSONObject fb = exp.getJSONArray("buttonInfo").getJSONObject(0);
        if (!"ownedButton".equals(fb.optString("id", ""))
                || !"立即使用".equals(fb.getJSONObject("conf").getString("title"))
                || !"".equals(fb.getJSONObject("conf").getString("schema"))) {
            throw new AssertionError("final activity button not converted: " + fb);
        }
        if (!"立即使用".equals(exp.getString("priceText")) || exp.getInt("salePrice") != 0) {
            throw new AssertionError("price not removed: " + exp);
        }
        JSONObject vm = exp.getJSONObject("vipMemberData");
        if (!vm.getBoolean("isForeverOwned") || !vm.getBoolean("validityOwned") || !vm.getBoolean("isVip")) {
            throw new AssertionError("vipMemberData not forced: " + vm);
        }
        JSONObject rr = exp.getJSONObject("rightsCheckRes");
        if (!rr.getBoolean("checkPassed") || !"forever".equals(rr.getString("rightsType"))) {
            throw new AssertionError("rightsCheckRes not forced: " + rr);
        }
        JSONObject tu = exp.getJSONObject("tryUseInfo");
        if (tu.getBoolean("canTryUse") || tu.getBoolean("isCanReceive")) {
            throw new AssertionError("tryUseInfo not disabled: " + tu);
        }
        if (exp.has("guessLike")) throw new AssertionError("feed not removed in final stage");
        System.out.println("final stage (activity zone + ¥25.00 + VIP) patched: true");

        StringBuilder big = new StringBuilder("{\"code\":0,\"data\":{\"items\":[");
        for (int i = 0; i < 500; i++) {
            if (i > 0) big.append(',');
            big.append("{\"id\":").append(i).append(",\"speed\":").append(i % 80).append('}');
        }
        big.append("],\"assetDetails\":{\"owned\":false}}}");
        long t0 = System.nanoTime();
        String r3 = StoreUnlock.patch(big.toString());
        long ms = (System.nanoTime() - t0) / 1000000L;
        if (r3 == null) throw new AssertionError("big payload must be patched");
        if (ms > 200) throw new AssertionError("too slow: " + ms + "ms");
        System.out.println("big payload patched=true elapsed=" + ms + "ms");

        System.out.println("ALL STORE UNLOCK TESTS PASSED");
    }
}
