package com.dsh.amapskinhook;

import org.json.JSONArray;
import org.json.JSONObject;

/** JVM tests for optional home entry pruning (扫街榜 / 探索). */
public final class EntryCleanerTest {

    private static int checks;

    private static void ok(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        ok(EntryCleaner.killSaojie(), "kill_saojie defaults to true");
        ok(EntryCleaner.killExplore(), "kill_explore defaults to true");
        ok(EntryCleaner.killSplashAlimama(), "kill_splash_alimama defaults to true (same as kill_splash)");
        ok(EntryCleaner.killPromoCards(), "kill_promo_cards defaults to true (same as kill_splash)");
        ok(EntryCleaner.killToolsGrid(), "kill_tools_grid defaults to true (same as kill_splash)");
        ok(EntryCleaner.killMineOrders(), "kill_mine_orders defaults to true");
        ok(EntryCleaner.killMineLuluPromo(), "kill_mine_lulu_promo defaults to true");
        ok(EntryCleaner.fixHomeSearch(), "fix_home_search defaults to true");

        String spXml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>"
                + "<map><boolean name=\"kill_saojie\" value=\"false\" />"
                + "<boolean name=\"kill_explore\" value=\"true\" /></map>";
        ok(!EntryCleaner.readBool(spXml, "kill_saojie", true),
                "module SP kill_saojie=false is read");
        ok(EntryCleaner.readBool(spXml, "kill_explore", true),
                "module SP kill_explore=true is read");
        ok(EntryCleaner.readBool(spXml, "kill_bubble", true),
                "missing key keeps default");
        String mirror = "{\"kill_saojie\":false,\"kill_explore\":true}";
        ok(!EntryCleaner.readBool(mirror, "kill_saojie", true),
                "JSON mirror kill_saojie=false is read");
        ok(EntryCleaner.readBool(mirror, "kill_explore", true),
                "JSON mirror kill_explore=true is read");
        String fxXml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>"
                + "<map><boolean name=\"fix_home_search\" value=\"false\" /></map>";
        ok(!EntryCleaner.readBool(fxXml, "fix_home_search", true),
                "module SP fix_home_search=false is read");
        ok(!EntryCleaner.readBool("{\"fix_home_search\":false}", "fix_home_search", true),
                "JSON mirror fix_home_search=false is read");

        String tools = "{\"code\":1,\"result\":true,\"data\":{\"toolsRecommend\":"
                + "{\"data\":{\"default\":["
                + "{\"name\":\"驾车\",\"id\":102,\"schema\":\"amapuri://routePlan/home?t=0\"},"
                + "{\"name\":\"高德扫街榜\",\"id\":483,\"red_dot_key\":\"home_entrance_tool_483\","
                + "\"schema\":\"amapuri://search/general?keyword=%E7%BE%8E%E9%A3%9F&widgetType=saojie_card\"},"
                + "{\"name\":\"代驾\",\"id\":485,\"schema\":\"amapuri://valet/home\"}"
                + "]}}}}";
        String out = EntryCleaner.patch(tools);
        ok(out != null, "toolsRecommend body pruned");
        JSONArray arr = new JSONObject(out).getJSONObject("data")
                .getJSONObject("toolsRecommend").getJSONObject("data")
                .getJSONArray("default");
        ok(arr.length() == 1, "saojie + 代驾 removed (len=" + arr.length() + ")");
        ok("驾车".equals(arr.getJSONObject(0).getString("name")), "only 驾车 kept");
        ok(EntryCleaner.patch(out) == null, "tools pruning is idempotent");

        String card = "{\"code\":\"1\",\"data\":{\"mapBizList\":["
                + "{\"cardName\":\"MainMapCruiseVCard\",\"bizData\":{}},"
                + "{\"cardName\":\"UserAssetsVirtualCard\",\"bizData\":{\"newIcon\":{"
                + "\"name\":\"saojiebangceshi\",\"scheme\":\"amapuri://ajx_landingpage/rankLanding?data=%E9%AB%98%E5%BE%B7%E6%89%AB%E8%A1%97%E6%A6%9C\"}}}]}}";
        String cardOut = EntryCleaner.patch(card);
        ok(cardOut != null, "UserAssetsVirtualCard body pruned");
        JSONArray list = new JSONObject(cardOut).getJSONObject("data").getJSONArray("mapBizList");
        ok(list.length() == 2, "card itself kept");
        ok(!list.getJSONObject(1).getJSONObject("bizData").has("newIcon"),
                "saojie newIcon removed from bizData");
        ok(list.getJSONObject(0).getJSONObject("bizData").length() == 0,
                "unrelated card untouched");

        // Red line: never write owned / price / rights fields.
        String store = "{\"data\":{\"assetDetails\":{\"owned\":false},"
                + "\"toolsRecommend\":{\"data\":{\"default\":["
                + "{\"name\":\"高德扫街榜\",\"id\":483},{\"name\":\"代驾\",\"id\":485}]}}}}";
        String storeOut = EntryCleaner.patch(store);
        ok(storeOut != null, "mixed body pruned");
        ok(!storeOut.contains("高德扫街榜"), "saojie removed from mixed body");
        ok(new JSONObject(storeOut).getJSONObject("data").getJSONObject("assetDetails")
                .getBoolean("owned") == false, "assetDetails.owned untouched (forceOwned red line)");

        String clean = "{\"data\":{\"skuInfo\":{\"price\":2500},\"expData\":{\"isPaid\":true}}}";
        ok(EntryCleaner.patch(clean) == null, "non-entry body unchanged");

        // ---- kill_promo_cards: taxi promo cards dropped from cardList only ----
        String promo = "{\"data\":{\"cardList\":["
                + "{\"cardName\":\"taxi_card\",\"bizData\":{}},"
                + "{\"cardName\":\"MainMapCruiseVCard\",\"bizData\":{}},"
                + "{\"dataKey\":\"taxiqs_market\",\"bizName\":\"TaxiQsMarket\"},"
                + "{\"name\":\"\u6253\u8f66\u5238\",\"dataType\":\"promo\",\"bizData\":{}},"
                + "{\"name\":\"\u9ad8\u5fb7\u987a\u98ce\u8f66\",\"id\":555}"
                + "]}}";
        String promoOut = EntryCleaner.patch(promo);
        ok(promoOut != null, "taxi promo cards pruned");
        JSONArray promoCards = new JSONObject(promoOut).getJSONObject("data")
                .getJSONArray("cardList");
        ok(promoCards.length() == 2, "only taxi cards removed (len=" + promoCards.length() + ")");
        ok("MainMapCruiseVCard".equals(promoCards.getJSONObject(0).getString("cardName")),
                "non-taxi card preserved");
        ok("\u9ad8\u5fb7\u987a\u98ce\u8f66".equals(promoCards.getJSONObject(1).getString("name")),
                "non-card item with name containing taxi-adjacent text preserved");
        ok(EntryCleaner.patch(promoOut) == null, "promo pruning is idempotent");

        // A taxi-looking object outside cardList/mapBizList must never be removed.
        String elsewhere = "{\"data\":{\"otherList\":[{\"cardName\":\"taxi_card\"}]}}";
        ok(EntryCleaner.patch(elsewhere) == null,
                "taxi card outside cardList/mapBizList untouched");

        // ---- kill_tools_grid: only toolsRecommend lists are pruned ----
        String grid = "{\"data\":{\"toolsRecommend\":{\"data\":{\"default\":["
                + "{\"name\":\"\u9a7e\u8f66\",\"id\":102},"
                + "{\"name\":\"\u66f4\u591a\u5de5\u5177\",\"id\":999},"
                + "{\"name\":\"\u9ad8\u5fb7\u626b\u8857\",\"id\":483,\"schema\":\"amapuri://x\"},"
                + "{\"name\":\"\u79d2\u9001\",\"id\":470},"
                + "{\"name\":\"\u8ba2\u9152\u5e97\",\"id\":110},"
                + "{\"name\":\"\u9ad8\u5fb7\u51fa\u884c\u8282\",\"id\":541},"
                + "{\"name\":\"\u987a\u98ce\u8f66\",\"id\":502},"
                + "{\"name\":\"\u516c\u4ea4\u5730\u94c1\",\"id\":103},"
                + "{\"name\":\"\u4ee3\u9a7e\",\"id\":485},"
                + "{\"name\":\"\u79df\u8f66\",\"id\":501},"
                + "{\"name\":\"\u706b\u8f66\u7968\u673a\u7968\",\"id\":505},"
                + "{\"name\":\"\u666f\u70b9\u6e38\u73a9\",\"id\":506},"
                + "{\"name\":\"\u6211\u7684\u5e97\u94fa\",\"id\":507},"
                + "{\"name\":\"\u65c5\u6e38\u5ea6\u5047\",\"id\":508}"
                + "]}},\"other\":[{\"name\":\"\u8ba2\u9152\u5e97\",\"id\":110}]}}";
        String gridOut = EntryCleaner.patch(grid);
        ok(gridOut != null, "home tool grid pruned");
        JSONArray gridTools = new JSONObject(gridOut).getJSONObject("data")
                .getJSONObject("toolsRecommend").getJSONObject("data").getJSONArray("default");
        ok(gridTools.length() == 3, "promo + 6 optional tools removed, 3 core kept (len=" + gridTools.length() + ")");
        String keptName = gridTools.toString();
        ok(keptName.contains("\u9a7e\u8f66") && keptName.contains("\u987a\u98ce\u8f66")
                && keptName.contains("\u516c\u4ea4\u5730\u94c1"), "core tools kept");
        ok(!keptName.contains("\u66f4\u591a\u5de5\u5177") && !keptName.contains("\u79d2\u9001")
                && !keptName.contains("\u8ba2\u9152\u5e97") && !keptName.contains("\u51fa\u884c\u8282")
                && !keptName.contains("\u4ee3\u9a7e") && !keptName.contains("\u79df\u8f66")
                && !keptName.contains("\u706b\u8f66\u7968") && !keptName.contains("\u666f\u70b9\u6e38\u73a9")
                && !keptName.contains("\u6211\u7684\u5e97\u94fa") && !keptName.contains("\u65c5\u6e38\u5ea6\u5047"),
                "promo and optional tools removed");
        JSONArray otherList = new JSONObject(gridOut).getJSONObject("data").getJSONArray("other");
        ok(otherList.length() == 1 && "\u8ba2\u9152\u5e97".equals(otherList.getJSONObject(0).getString("name")),
                "tools outside toolsRecommend untouched");
        ok(EntryCleaner.patch(gridOut) == null, "tool grid pruning is idempotent");

        ok(EntryCleaner.isWeatherTempText("3°"), "home weather temp label 3° recognized");
        ok(EntryCleaner.isWeatherTempText("11°"), "two-digit weather temp label recognized");
        ok(!EntryCleaner.isWeatherTempText("3°C") && !EntryCleaner.isWeatherTempText("晴")
                && !EntryCleaner.isWeatherTempText("3° "), "weather match stays exact");

        System.out.println("ALL ENTRY CLEANER TESTS PASSED (" + checks + " checks)");
    }
}
