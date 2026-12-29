package com.dsh.amapskinhook;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;

/** JVM test for the native (non-AJX) store channel refinement. */
public final class NativeStoreTest {

    private static int checks;

    private static void ok(boolean b, String label) {
        checks++;
        if (!b) throw new AssertionError("FAIL: " + label);
        System.out.println("PASS " + label);
    }

    /** Mirrors a real /ws/user/shopping_mall/product/detail body. */
    private static final String DETAIL =
            "{\"code\":1,\"result\":\"true\",\"data\":{"
            + "\"productType\":1000,"
            + "\"skuInfo\":{\"skuId\":203002627005,\"price\":1500,"
            + "\"originalPrice\":5800,\"priceFormat\":\"15.00\","
            + "\"originalPriceFormat\":\"58.00\","
            + "\"priceInfo\":{\"priceFormat\":\"15.00\",\"originalPriceFormat\":\"58.00\"}},"
            + "\"assetDetails\":{\"owned\":false,\"ownedForever\":false,"
            + "\"rightsCheckRes\":{\"checkPassed\":false,\"rightsType\":\"none\"}},"
            + "\"expData\":{\"isPaid\":true,\"isViewPaid\":true,"
            + "\"buySchema\":\"amapuri://order/UserLevelConfirmOrderNew?data=x\","
            + "\"needJoin\":true,"
            + "\"activityButton\":{\"btnText\":\"\",\"needJoin\":true},"
            + "\"vipMemberData\":{\"isForeverOwned\":false,\"validityOwned\":false,"
            + "\"isVipMember\":false},"
            + "\"abBusinessData\":{\"abJumpSchema\":\"amapuri://asset/detail/V3?showPayDialog=true\"}},"
            + "\"cardData\":{\"needJoin\":true}}}";

    public static void main(String[] args) throws Exception {
        String out = NativeStore.patch(DETAIL);
        ok(out != null, "native detail response is patched");
        JSONObject d = new JSONObject(out).optJSONObject("data");

        // RED LINE: forceOwned() early-returns on assetDetails.owned == true.
        JSONObject ad = d.optJSONObject("assetDetails");
        ok(!ad.optBoolean("owned") && !ad.optBoolean("ownedForever"),
                "RED LINE assetDetails.owned stays false");
        ok(ad.optJSONObject("rightsCheckRes").optBoolean("checkPassed")
                && "forever".equals(ad.optJSONObject("rightsCheckRes").optString("rightsType")),
                "rightsCheckRes normalised (no owned write)");

        JSONObject sku = d.optJSONObject("skuInfo");
        ok(sku.optInt("price") == 0 && sku.optInt("originalPrice") == 0,
                "numeric price / originalPrice zeroed");
        ok("0.00".equals(sku.optString("priceFormat"))
                && "0.00".equals(sku.optString("originalPriceFormat")),
                "formatted price strings zeroed");
        JSONObject pi = sku.optJSONObject("priceInfo");
        ok("0.00".equals(pi.optString("priceFormat"))
                && "0.00".equals(pi.optString("originalPriceFormat")),
                "nested priceInfo strings zeroed");

        JSONObject exp = d.optJSONObject("expData");
        ok(!exp.optBoolean("isPaid") && !exp.optBoolean("isViewPaid")
                && !exp.optBoolean("needJoin"),
                "paid / activity flags cleared");
        ok("".equals(exp.optString("buySchema")),
                "order schema cleared");
        ok(!exp.optJSONObject("activityButton").optBoolean("needJoin"),
                "nested activityButton.needJoin cleared");
        ok(!d.optJSONObject("cardData").optBoolean("needJoin"),
                "cardData.needJoin cleared");
        ok("".equals(exp.optJSONObject("abBusinessData").optString("abJumpSchema")),
                "abJumpSchema cleared");

        JSONObject vip = exp.optJSONObject("vipMemberData");
        ok(vip.optBoolean("isForeverOwned") && vip.optBoolean("validityOwned")
                && vip.optBoolean("isVipMember"),
                "entitlement flags normalised");

        JSONArray bi = exp.optJSONArray("buttonInfo");
        ok(bi != null && bi.length() == 1
                && "ownedButton".equals(bi.optJSONObject(0).optString("id")),
                "expData gains ownedButton");
        JSONObject conf = bi.optJSONObject(0).optJSONObject("conf");
        ok(conf != null && "\u7acb\u5373\u4f7f\u7528".equals(conf.optString("title")),
                "ownedButton title = 立即使用");

        ok(NativeStore.patch(out) == null, "patch is idempotent (no second rewrite)");

        // No store marker -> never parsed, never touched.
        ok(NativeStore.patch("{\"code\":1,\"data\":{\"route\":{\"owned\":false}}}") == null,
                "non-store response untouched");
        ok(NativeStore.patch("not json") == null, "non-json returns null");
        ok(NativeStore.patch("") == null, "empty body returns null");
        ok(NativeStore.patch(null) == null, "null body returns null");

        // Array roots are walked too.
        String arr = "[{\"skuInfo\":{\"price\":990},\"expData\":{"
                + "\"isPaid\":true,\"vipMemberData\":{}}}]";
        String arrOut = NativeStore.patch(arr);
        ok(arrOut != null, "array-root store response patched");
        JSONArray ja = new JSONArray(arrOut);
        ok(ja.optJSONObject(0).optJSONObject("skuInfo").optInt("price") == 0
                && !ja.optJSONObject(0).optJSONObject("expData").optBoolean("isPaid"),
                "array-root nested fields rewritten");

        // The forbidden keys must never be writable through config either.
        java.lang.reflect.Field f = NativeStore.class.getDeclaredField("FORBIDDEN");
        f.setAccessible(true);
        java.util.Set<?> forbidden = (java.util.Set<?>) f.get(null);
        ok(forbidden.contains("owned") && forbidden.contains("ownedForever"),
                "owned / ownedForever are in the forbidden set");

        // /ws/user/theme/voice/resource/info: grant download rights for ANY
        // voice ID (not just 1075 in pending.voiceId), without assetDetails.
        String voiceInfo = "{\"code\":1,\"data\":{"
                + "\"ip_info\":{\"id\":407,\"src_code\":\"407\","
                + "\"download\":{\"url\":\"https://voiceip.amap.com/v/407.zip\","
                + "\"md5\":\"abc\"}},"
                + "\"exp_data\":{\"owned\":true,\"isPaid\":true,\"status\":1,"
                + "\"buy_schema\":\"amapuri://order/UserLevelConfirmOrderNew?data=x\","
                + "\"can_download_resource_in_mobile_net\":false,"
                + "\"not_login_can_use\":true,\"expired\":false,"
                + "\"sku_info\":{\"original_price\":990,\"discount_price\":990},"
                + "\"rightsCheckRes\":{\"rightsType\":\"none\",\"checkPassed\":true}},"
                + "\"abBusinessData\":{\"abJumpSchema\":\"amapuri://asset/detail/V3?showPayDialog=true\"}}}";
        String voiceOut = NativeStore.patch(voiceInfo);
        ok(voiceOut != null, "voice resource/info response is patched");
        JSONObject vd = new JSONObject(voiceOut).optJSONObject("data");
        JSONObject vexp = vd.optJSONObject("exp_data");
        ok(vexp.optBoolean("owned") && vexp.optBoolean("isPaid")
                && vexp.optInt("status") == 1,
                "voice exp_data grants owned / isPaid / status=1");
        ok(vexp.optBoolean("can_download_resource_in_mobile_net")
                && vexp.optBoolean("not_login_can_use")
                && !vexp.optBoolean("expired"),
                "voice download permissions enabled");
        ok("forever".equals(vexp.optString("rightsType"))
                && vexp.optBoolean("checkPassed")
                && "forever".equals(vexp.optJSONObject("rightsCheckRes").optString("rightsType"))
                && vexp.optJSONObject("rightsCheckRes").optBoolean("checkPassed"),
                "voice rightsCheckRes normalised");
        ok("https://voiceip.amap.com/v/407.zip".equals(
                vd.optJSONObject("ip_info").optJSONObject("download").optString("url")),
                "voice download URL preserved (ip_info.download.url)");
        ok("".equals(vexp.optString("buy_schema"))
                && "".equals(vd.optJSONObject("abBusinessData").optString("abJumpSchema")),
                "voice cashdesk schemas cleared");
        JSONObject vsku = vexp.optJSONObject("sku_info");
        ok(vsku.optInt("original_price") == 0 && vsku.optInt("discount_price") == 0,
                "voice sku_info prices zeroed");
        ok(NativeStore.patch(voiceOut) == null, "voice patch is idempotent");

        // Paid voices (e.g. 407 / 凯蒂猫) return download.url = "" on
        // voice/resource/info, while the real URL was shipped in the store
        // list response. Harvest it and fill only when download_version matches.
        String listWithUrl = "{\"data\":{\"resourceList\":[{\"ip_info\":{\"id\":407,"
                + "\"download\":{\"download_version\":\"1747372573609\","
                + "\"url\":\"https:\\/\\/voiceip.amap.com\\/voiceip\\/voiceip\\/publish\\/amap\\/V2.1.0\\/407\\/20250516144613\\/407_1747372573609.zip\"}}}]}}";
        NativeStore.patch(listWithUrl);
        String emptyUrl = "{\"code\":1,\"data\":{"
                + "\"ip_info\":{\"id\":407,\"src_code\":\"407\","
                + "\"download\":{\"download_version\":\"1747372573609\",\"url\":\"\"}},"
                + "\"exp_data\":{\"owned\":false,\"isPaid\":false,\"status\":1,"
                + "\"can_download_resource_in_mobile_net\":false,"
                + "\"rightsCheckRes\":{\"rightsType\":\"none\"}}}}";
        String fillOut = NativeStore.patch(emptyUrl);
        ok(fillOut != null, "voice info with empty download.url patched");
        ok(("https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/407/"
                + "20250516144613/407_1747372573609.zip").equals(
                        new JSONObject(fillOut).optJSONObject("data")
                                .optJSONObject("ip_info").optJSONObject("download")
                                .optString("url")),
           "empty download.url filled from server-seen URL");
        ok(new JSONObject(fillOut).optJSONObject("data").optJSONObject("exp_data")
                .optBoolean("can_download_resource_in_mobile_net"),
                "filled voice still gets download permission");

        // Startup AssetUsingSyncService revert: redirect 123 -> pinned voice.
        ok(NativeStore.redirectDefaultVoiceUse("{\"url\":\"$aos.m5$/ws/user/vassets/use\","
                + "\"body\":\"resourceType=2&resourceID=123\"}") == null,
                "no redirect without a persisted pin");
        Field pinField = NativeStore.class.getDeclaredField("sPinnedVoice");
        pinField.setAccessible(true);
        pinField.set(null, new JSONObject("{\"id\":\"888\",\"name\":\"周同学全景音乐导航语音\"}"));
        Field loadedField = NativeStore.class.getDeclaredField("sPinLoadedAt");
        loadedField.setAccessible(true);
        loadedField.setLong(null, System.currentTimeMillis());
        String reverted = "{\"url\":\"$aos.m5$/ws/user/vassets/use\","
                + "\"body\":\"resourceType=2&resourceID=123\"}";
        String redirected = NativeStore.redirectDefaultVoiceUse(reverted);
        ok(redirected != null && redirected.contains("resourceID=888")
                && !redirected.contains("resourceID=123"),
                "startup revert to 123 redirected to pinned 888");
        ok(NativeStore.redirectDefaultVoiceUse("{\"url\":\"/ws/user/vassets/use\","
                + "\"body\":\"resourceType=41&resourceID=123\"}") == null,
                "non-voice resource untouched");
        ok(NativeStore.redirectDefaultVoiceUse("{\"url\":\"/ws/user/vassets/use\","
                + "\"body\":\"resourceType=2&resourceID=888\"}") == null,
                "already-pinned voice use untouched");
        String digitalCur = "{\"code\":1,\"data\":{\"current\":{"
                + "\"resourceId\":\"xiaogaolaoshi\",\"resourceType\":100,"
                + "\"originInfo\":{\"name\":\"小高老师\",\"digital_id\":\"xiaogaolaoshi\","
                + "\"voice\":{\"id\":123,\"name\":\"小高老师\"}}},\"used\":[]}}";
        String curOut = NativeStore.patch(digitalCur);
        ok(curOut != null, "digital current-use header patched");
        JSONObject oi = new JSONObject(curOut).optJSONObject("data")
                .optJSONObject("current").optJSONObject("originInfo");
        ok(oi.optJSONObject("voice").optInt("id") == 888
                && "周同学全景音乐导航语音".equals(oi.optString("name")),
                "header shows pinned voice instead of 小高老师");
        ok(NativeStore.patch(curOut) == null, "digital current-use patch is idempotent");

        // Cold-start "我的 -> 我的语音包" state: three independent回退 sources.
        String simple = "{\"code\":\"1\",\"data\":{\"list\":["
                + "{\"resourceID\":\"101\",\"resourceType\":4,\"usingTime\":1},"
                + "{\"resourceID\":\"123\",\"resourceType\":2,\"usingTime\":2}]}}";
        String simpleOut = NativeStore.patch(simple);
        ok(simpleOut != null
                && "888".equals(new JSONObject(simpleOut).optJSONObject("data")
                        .optJSONArray("list").optJSONObject(1).optString("resourceID")),
                "using/simple active voice 123 -> pinned 888");
        ok(NativeStore.patch(simpleOut) == null, "using/simple patch is idempotent");
        String nav = "{\"code\":1,\"data\":{\"personalizedNav\":{\"ownedList\":[{"
                + "\"id\":\"xiaogaolaoshi\",\"image\":\"https://x/xiaogaolaoshi/1024.png\","
                + "\"mainTitle\":\"语音包\",\"subTitle\":\"小高老师\",\"resourceType\":2}]}}}";
        String navOut = NativeStore.patch(nav);
        ok(navOut != null, "personalizedNav card patched");
        JSONObject card = new JSONObject(navOut).optJSONObject("data")
                .optJSONObject("personalizedNav").optJSONArray("ownedList")
                .optJSONObject(0);
        ok("jayvoice".equals(card.optString("id"))
                && "\u5468\u540c\u5b66\u9886\u822a\u5458".equals(card.optString("subTitle"))
                && card.optString("image").contains("zhoutx1024"),
                "我的语音包 card shows 周同学领航员");
        ok(NativeStore.patch(navOut) == null, "personalizedNav patch is idempotent");
        String usingGet = "{\"code\":1,\"data\":{\"digital_id\":\"xiaogaolaoshi\","
                + "\"digital_type\":\"pgc\",\"name\":\"小高老师\","
                + "\"detail_image\":\"https://x/xiaogaolaoshi/1024.png\","
                + "\"voice\":{\"id\":123,\"name\":\"小高老师\"}}}";
        String usingOut = NativeStore.patch(usingGet);
        ok(usingOut != null, "using/get pilot patched");
        JSONObject ud = new JSONObject(usingOut).optJSONObject("data");
        ok("jayvoice".equals(ud.optString("digital_id"))
                && "\u5468\u540c\u5b66\u9886\u822a\u5458".equals(ud.optString("name"))
                && ud.optJSONObject("voice").optInt("id") == 888,
                "using/get shows 周同学领航员 + 888");
        ok(NativeStore.patch(usingOut) == null, "using/get patch is idempotent");
        pinField.set(null, null);

        // using/simple resourceType=6 must report the module's chosen carlogo
        // (state active.logo) instead of the server-side default (胖虎).
        NativeStore.sActiveLogoOverride = new JSONObject("{\"id\":162012004,"
                + "\"name\":\"周同学|晴空序曲\",\"logo_status\":1,\"logo_type\":3,"
                + "\"resource\":\"https://popular-car.amap.com/carlogo/amap/sunny.zip?ver=1\","
                + "\"resource_version\":\"abc123\","
                + "\"list_logo\":\"https://vassets.amap.com/list.png\","
                + "\"dynamic_img\":\"https://vassets.amap.com/dyn.gif\","
                + "\"route_type\":[{\"route\":0},{\"route\":2},{\"route\":3},"
                + "{\"route\":7},{\"route\":11},{\"route\":12}]}");
        String simpleCar = "{\"code\":\"1\",\"data\":{\"list\":["
                + "{\"resourceID\":\"101\",\"resourceType\":4,\"usingTime\":1},"
                + "{\"resourceID\":\"888\",\"resourceType\":2,\"usingTime\":2},"
                + "{\"resourceID\":\"24200117\",\"resourceType\":6,\"is3D\":true,"
                + "\"carlogoInfo\":{\"0\":{\"id\":24200117,\"name\":\"我不是胖虎导航车标\"},"
                + "\"11\":{\"id\":24200117,\"name\":\"我不是胖虎导航车标\"}},"
                + "\"detail\":{\"id\":888888,\"name\":\"我不是胖虎导航车标\","
                + "\"completeCarID\":888888,\"carlogoID\":24200117,"
                + "\"extra\":{\"carlogoID\":24200117,\"carLogoResource\":{"
                + "\"resource\":\"https://popular-car.amap.com/carlogo/amap/panghu.zip\"}}}}]}}";
        String simpleCarOut = NativeStore.patch(simpleCar);
        ok(simpleCarOut != null, "using/simple carlogo entry patched");
        JSONObject carItem = new JSONObject(simpleCarOut).optJSONObject("data")
                .optJSONArray("list").optJSONObject(2);
        ok("162012004".equals(carItem.optString("resourceID")),
                "using/simple carlogo resourceID -> active logo");
        JSONObject ci0 = carItem.optJSONObject("carlogoInfo").optJSONObject("0");
        JSONObject ci12 = carItem.optJSONObject("carlogoInfo").optJSONObject("12");
        ok(ci0 != null && ci0.optInt("id") == 162012004
                && "https://popular-car.amap.com/carlogo/amap/sunny.zip?ver=1"
                        .equals(ci0.optString("resource")),
                "using/simple carlogoInfo rebuilt from active.logo");
        ok(ci12 != null && ci12.optInt("id") == 162012004,
                "using/simple carlogoInfo route_type keys covered");
        JSONObject carDet = carItem.optJSONObject("detail");
        ok(carDet.optInt("carlogoID") == 162012004
                && carDet.optInt("completeCarID") == 5100261
                && "周同学|晴空序曲".equals(carDet.optString("name")),
                "using/simple carlogo detail id / completeCarID / name aligned");
        JSONObject carRes = carDet.optJSONObject("extra")
                .optJSONObject("carLogoResource");
        ok("https://popular-car.amap.com/carlogo/amap/sunny.zip?ver=1"
                        .equals(carRes.optString("resource"))
                && "abc123".equals(carRes.optString("md5"))
                && "https://vassets.amap.com/list.png".equals(carRes.optString("listLogo")),
                "using/simple carlogo detail resource/md5/listLogo aligned");
        ok(NativeStore.patch(simpleCarOut) == null, "using/simple carlogo patch idempotent");
        NativeStore.sActiveLogoOverride = null;

        System.out.println("ALL NATIVE STORE TESTS PASSED (" + checks + " checks)");
    }
}
