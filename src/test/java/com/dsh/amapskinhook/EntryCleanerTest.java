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
        ok(arr.length() == 2, "saojie tool removed (len=" + arr.length() + ")");
        ok("驾车".equals(arr.getJSONObject(0).getString("name")), "first tool preserved");
        ok("代驾".equals(arr.getJSONObject(1).getString("name")), "last tool preserved");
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

        ok(EntryCleaner.isWeatherTempText("3°"), "home weather temp label 3° recognized");
        ok(EntryCleaner.isWeatherTempText("11°"), "two-digit weather temp label recognized");
        ok(!EntryCleaner.isWeatherTempText("3°C") && !EntryCleaner.isWeatherTempText("晴")
                && !EntryCleaner.isWeatherTempText("3° "), "weather match stays exact");

        System.out.println("ALL ENTRY CLEANER TESTS PASSED (" + checks + " checks)");
    }
}
