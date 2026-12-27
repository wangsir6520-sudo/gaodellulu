package com.dsh.amapskinhook;

import org.json.JSONObject;

public class LocalVipTest {
    public static void main(String[] args) throws Exception {
        String traffic = "{\"code\":0,\"data\":{\"roads\":[{\"speed\":42,\"status\":\"smooth\"},{\"speed\":18,\"status\":\"slow\"}],\"ts\":1766640000}}";
        String r1 = LocalVip.patchVip(traffic);
        System.out.println("traffic unchanged: " + (r1 == null));
        if (r1 != null) throw new AssertionError("traffic payload must not be modified");

        String vip = "{\"code\":0,\"data\":{\"vipMemberData\":{\"isVip\":false,\"vipLevel\":0,\"vipType\":\"free\",\"vipExpireTime\":0,\"memberType\":\"NORMAL\"}}}";
        String r2 = LocalVip.patchVip(vip);
        System.out.println("vip patched: " + r2);
        if (r2 == null) throw new AssertionError("vip payload must be patched");
        JSONObject d = new JSONObject(r2).getJSONObject("data").getJSONObject("vipMemberData");
        if (!d.getBoolean("isVip") || d.getInt("vipLevel") < 8 || d.getLong("vipExpireTime") < 4102444800000L
                || !"VIP".equals(d.getString("memberType"))) {
            throw new AssertionError("vip fields not correctly rewritten");
        }

        // Skin asset responses must not be touched by LocalVip (AmapSkinHook owns them).
        String asset = "{\"data\":{\"assetDetails\":{\"rightsCheckRes\":{\"owned\":false,\"ownedForever\":false},\"skuInfo\":{\"price\":12}}}}";
        String r3 = LocalVip.patchVip(asset);
        System.out.println("skin asset untouched: " + (r3 == null));
        if (r3 != null) throw new AssertionError("skin asset payload must not be modified by LocalVip");

        StringBuilder big = new StringBuilder("{\"code\":0,\"data\":{\"items\":[");
        for (int i = 0; i < 500; i++) {
            if (i > 0) big.append(',');
            big.append("{\"id\":").append(i).append(",\"speed\":").append(i % 80).append('}');
        }
        big.append("],\"vipMemberData\":{\"isVip\":false}}}");
        long t0 = System.nanoTime();
        String r4 = LocalVip.patchVip(big.toString());
        long ms = (System.nanoTime() - t0) / 1000000L;
        System.out.println("big payload patched=" + (r4 != null) + " elapsed=" + ms + "ms");
        if (r4 == null) throw new AssertionError("big payload vip part must be patched");
        if (ms > 200) throw new AssertionError("patch too slow: " + ms + "ms");

        System.out.println("ALL TESTS PASSED");
    }
}
