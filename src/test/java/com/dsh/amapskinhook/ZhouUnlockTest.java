package com.dsh.amapskinhook;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/** JVM test for the Chouchou (周同学) entitlement refinement. */
public final class ZhouUnlockTest {

    private static int checks;

    private static void ok(boolean b, String label) {
        checks++;
        if (!b) throw new AssertionError("FAIL: " + label);
        System.out.println("PASS " + label);
    }

    private static String readCapture() throws Exception {
        String[] candidates = {
                "local_assets/dump_now/resp_2.json",
                "work/local_assets/dump_now/resp_2.json",
                "C:/Users/汪功臣/WorkBuddy/2026-12-25-08-26-19/work/local_assets/dump_now/resp_2.json"
        };
        for (int i = 0; i < candidates.length; i++) {
            File f = new File(candidates[i]);
            if (f.isFile()) {
                java.nio.charset.Charset cs = java.nio.charset.Charset.forName("UTF-8");
                return new String(java.nio.file.Files.readAllBytes(f.toPath()), cs);
            }
        }
        return null;
    }

    private static String readSceneCapture() throws Exception {
        String[] candidates = {
                "local_assets/zhou_chapters.json",
                "work/local_assets/zhou_chapters.json",
                "C:/Users/汪功臣/WorkBuddy/2026-12-25-08-26-19/work/local_assets/zhou_chapters.json"
        };
        for (int i = 0; i < candidates.length; i++) {
            File f = new File(candidates[i]);
            if (f.isFile()) {
                java.nio.charset.Charset cs = java.nio.charset.Charset.forName("UTF-8");
                return new String(java.nio.file.Files.readAllBytes(f.toPath()), cs);
            }
        }
        return null;
    }

    private static String readActCapture() throws Exception {
        String[] candidates = {
                "local_assets/zhou_act.json",
                "work/local_assets/zhou_act.json",
                "C:/Users/汪功臣/WorkBuddy/2026-12-25-08-26-19/work/local_assets/zhou_act.json"
        };
        for (int i = 0; i < candidates.length; i++) {
            File f = new File(candidates[i]);
            if (f.isFile()) {
                java.nio.charset.Charset cs = java.nio.charset.Charset.forName("UTF-8");
                return new String(java.nio.file.Files.readAllBytes(f.toPath()), cs);
            }
        }
        return null;
    }

    private static String readNamedCapture(String name) throws Exception {
        String[] candidates = {
                "samples/" + name,
                "local_assets/" + name,
                "work/local_assets/" + name,
                "C:/Users/汪功臣/WorkBuddy/2026-12-25-08-26-19/work/local_assets/" + name,
                "C:/Users/汪功臣/WorkBuddy/2026-12-25-08-26-19/work/" + name
        };
        for (int i = 0; i < candidates.length; i++) {
            File f = new File(candidates[i]);
            if (f.isFile()) {
                java.nio.charset.Charset cs = java.nio.charset.Charset.forName("UTF-8");
                return new String(java.nio.file.Files.readAllBytes(f.toPath()), cs);
            }
        }
        return null;
    }

    private static JSONObject findItem(JSONObject root, String itemId) {
        JSONObject data = root.optJSONObject("data");
        if (data == null) return null;
        JSONArray list = data.optJSONArray("resourceList");
        if (list == null) list = data.optJSONArray("data");
        if (list == null) return null;
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item != null && itemId.equals(item.optString("itemId", ""))) return item;
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        ok(!ZhouUnlock.looksLikeZhou("{\"data\":{\"foo\":1}}"),
                "unrelated payload rejected by cheap pre-filter");
        ok(ZhouUnlock.patch("{\"data\":{\"foo\":1}}") == null,
                "unrelated payload left untouched");

        String raw = readCapture();
        ok(raw != null && raw.indexOf("101003851010") > 0,
                "real 17.06 store capture contains 周同学 item");

        JSONObject before = new JSONObject(raw);
        String patched = ZhouUnlock.patch(raw);
        ok(patched != null, "real 17.06 store capture patched");
        JSONObject after = new JSONObject(patched);

        JSONObject item = findItem(after, "101003851010");
        ok(item != null, "周同学 product entry located");
        JSONObject ad = item.optJSONObject("assetDetail");
        ok(ad != null && ad.optBoolean("owned") && ad.optBoolean("ownedForever")
                && !ad.optBoolean("expired"),
                "assetDetail owned/ownedForever true, expired false");
        JSONObject rights = ad.optJSONObject("rightsCheckRes");
        ok(rights != null && rights.optBoolean("checkPassed")
                && "forever".equals(rights.optString("rightsType")),
                "rightsCheckRes checkPassed true / rightsType forever");
        JSONObject exp = item.optJSONObject("expData");
        ok(exp != null && exp.optBoolean("owned") && exp.optBoolean("isPaid"),
                "expData owned/isPaid true");
        JSONObject vip = exp.optJSONObject("vipMemberData");
        ok(vip != null && vip.optBoolean("isForeverOwned")
                && vip.optBoolean("validityOwned") && vip.optBoolean("isVipMember"),
                "vipMemberData entitlement flags forced true");

        JSONObject otherBefore = findItem(before, "103008912010");
        JSONObject otherAfter = findItem(after, "103008912010");
        if (otherBefore != null && otherAfter != null) {
            JSONObject b = otherBefore.optJSONObject("assetDetail");
            JSONObject a = otherAfter.optJSONObject("assetDetail");
            ok(b != null && a != null
                    && b.optBoolean("owned") == a.optBoolean("owned")
                    && b.optBoolean("ownedForever") == a.optBoolean("ownedForever"),
                    "other products are not modified");
        } else {
            ok(true, "other products are not modified (no control item in capture)");
        }

        String standalone = "{\"code\":1,\"data\":{\"owned\":false,"
                + "\"ownedForever\":false,\"expired\":true,"
                + "\"resourceID\":\"800\",\"resourceType\":4,"
                + "\"rightsCheckRes\":{\"checkPassed\":false,\"rightsType\":\"none\"},"
                + "\"detail\":{\"bundleRule\":\"[{\\\"data\\\":{\\\"resourceId\\\":\\\"chouchou\\\"}}]\"}}}";
        String fixed = ZhouUnlock.patch(standalone);
        ok(fixed != null, "standalone chouchou assetDetail patched");
        JSONObject sad = new JSONObject(fixed).optJSONObject("data");
        ok(sad.optBoolean("owned") && sad.optBoolean("ownedForever")
                && !sad.optBoolean("expired")
                && "forever".equals(sad.optJSONObject("rightsCheckRes").optString("rightsType")),
                "standalone assetDetail flags refined");

        // Regression: "我的" / skin-detail / search-placeholder responses often
        // mention "周同学" or chapter titles without the exact itemId. They MUST
        // pass through completely untouched (no JSON reserialization).
        String fuzzy = "{\"code\":1,\"data\":{\"searchPlaceHolders\":"
                + "[\"周同学全景音乐导航\",\"告白巡礼\",\"梦想序章\"],"
                + "\"voiceList\":[{\"name\":\"周同学·告白巡礼\",\"owned\":false,"
                + "\"rightsCheckRes\":{\"checkPassed\":false,\"rightsType\":\"none\"}}]}}";
        ok(!ZhouUnlock.looksLikeZhou(fuzzy), "fuzzy name/chapter payload rejected");
        ok(ZhouUnlock.patch(fuzzy) == null, "我的/详情/搜索占位响应完全不改写");

        // Exact four-section concert hall capture: 6 chapters + 6 car logos +
        // 1 skin + 1 digital human, each gated by an unLock padlock flag.
        String sceneRaw = readSceneCapture();
        ok(sceneRaw != null && sceneRaw.indexOf("\"voiceData\"") > 0
                && sceneRaw.indexOf("\"carLogData\"") > 0,
                "real 17.06 concert hall capture loaded");
        String sceneFixed = ZhouUnlock.patch(sceneRaw);
        ok(sceneFixed != null, "concert hall response patched");
        JSONObject sd = new JSONObject(sceneFixed).optJSONObject("data");
        String[] sections = {"voiceData", "carLogData", "skinData", "digitalData"};
        int total = 0;
        for (int s = 0; s < sections.length; s++) {
            JSONArray arr = sd.optJSONArray(sections[s]);
            ok(arr != null, "section " + sections[s] + " present");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.optJSONObject(i);
                total++;
                ok(e.optBoolean("unLock"), sections[s] + "[" + i + "] unLock true");
                JSONObject pd = e.optJSONObject("productData");
                JSONObject scAd = pd == null ? null : pd.optJSONObject("assetDetail");
                ok(scAd != null && scAd.optBoolean("owned")
                        && scAd.optBoolean("ownedForever") && !scAd.optBoolean("expired")
                        && "forever".equals(scAd.optJSONObject("rightsCheckRes")
                                .optString("rightsType")),
                        sections[s] + "[" + i + "] assetDetail rights forever");
                JSONObject scExp = pd == null ? null : pd.optJSONObject("expData");
                ok(scExp != null && scExp.optBoolean("owned"),
                        sections[s] + "[" + i + "] expData owned");
            }
        }
        ok(total == 14, "all 14 concert hall entries unlocked");

        // A payload with only two of the four sections is NOT the concert hall.
        String partial = "{\"code\":1,\"data\":{\"voiceData\":[{\"unLock\":false,"
                + "\"productData\":{}}],\"carLogData\":[]}}";
        ok(ZhouUnlock.patch(partial) == null,
                "partial shape without all four sections is untouched");

        String actRaw = readActCapture();
        ok(actRaw != null && actRaw.indexOf("\"taskList\"") > 0,
                "real 17.06 concert activity capture loaded");
        String actFixed = ZhouUnlock.patchAct(actRaw);
        ok(actFixed != null, "concert activity config patched");
        JSONObject adata = new JSONObject(actFixed).optJSONObject("data");
        {
            JSONArray tasks = adata.optJSONArray("taskList");
            ok(tasks != null && tasks.length() == 6, "6 chapter tasks present");
            for (int i = 0; i < tasks.length(); i++) {
                JSONObject t = tasks.optJSONObject(i);
                ok(t.optInt("status") == 4, "task[" + i + "] status unlocked (4)");
                JSONObject u = t.optJSONObject("userDataInfo");
                ok(u != null && u.optInt("currTimes") == u.optInt("totalTimes"),
                        "task[" + i + "] user progress completed");
            }
            JSONObject prog = adata.optJSONObject("progressInfo");
            ok(prog.optInt("currTimes") == prog.optInt("totalTimes"),
                    "progressInfo completed 14/14");
            JSONObject popup = adata.optJSONObject("popupInfo");
            ok(popup.optInt("currTimes") == popup.optInt("totalTimes")
                    && popup.optInt("taskStatus") == 3,
                    "popupInfo 6-month progress completed");
            JSONArray bc = tasks.optJSONObject(0).optJSONArray("bonusConf");
            ok(bc != null && bc.length() > 0
                    && bc.optJSONObject(0).optJSONObject("bonusInfo").optInt("status") == 2,
                    "bonusInfo rewards marked obtained");
            ok(adata.optJSONArray("btnSkuList").length() == 0,
                    "VIP purchase CTAs removed");
        }
        ok(ZhouUnlock.patchAct(sceneRaw) == null,
                "product payload with no taskList is untouched by patchAct");
        ok(ZhouUnlock.patch(actRaw) == null,
                "activity payload with no voiceData is untouched by patch");

        // Server-side activation denials, gated to the setup/use request window.
        String setDeny = "{\"code\":95,\"message\":\"\",\"describe\":\"\","
                + "\"timestamp\":1798383984,\"version\":\"3.0-246f2880\","
                + "\"gsId\":\"2147835b17983839847053984ea7b0\","
                + "\"data\":null,\"result\":false}";
        String setFixed = ZhouUnlock.patchSet(setDeny);
        ok(setFixed != null, "digital/set code 95 patched");
        JSONObject sj = new JSONObject(setFixed);
        ok(sj.optInt("code") == 1 && Boolean.TRUE.equals(sj.opt("result"))
                && sj.has("data"), "digital/set success flags written");

        String useDeny = "{\"code\":\"100000\",\"message\":\"code is not 1\","
                + "\"timestamp\":\"1798384084\",\"version\":\"3.0-62d4a2a4\","
                + "\"gsId\":\"2147857217983840844257010e5445\","
                + "\"data\":null,\"result\":\"false\"}";
        String useFixed = ZhouUnlock.patchUse(useDeny);
        ok(useFixed != null, "vassets/use code 100000 patched");
        JSONObject uj = new JSONObject(useFixed);
        ok("1".equals(uj.optString("code")) && "true".equals(uj.optString("result"))
                && uj.has("data"), "vassets/use success flags preserve string types");

        ok(ZhouUnlock.patchSet(useDeny) == null,
                "patchSet ignores vassets/use shape");
        ok(ZhouUnlock.patchUse(setDeny) == null,
                "patchUse ignores digital/set shape");
        ok(ZhouUnlock.patchSet("{\"code\":95,\"result\":false}") == null,
                "patchSet requires AOS envelope");
        ok(ZhouUnlock.patchSet("{\"code\":1,\"result\":true,\"data\":{}}") == null,
                "ordinary success response untouched");

        // ---- Car-logo (典藏车标) detail + /ws/user/vassets/carLogo/is_used ----
        String carDetailRaw = readNamedCapture("zhou_logo_detail_raw.json");
        ok(carDetailRaw != null && carDetailRaw.indexOf("\"assetInfo\"") > 0,
                "real 17.06 carlogo product detail capture loaded");
        String carDetailFixed = ZhouUnlock.patchAssetInfo(carDetailRaw);
        ok(carDetailFixed != null, "carlogo assetInfo patched");
        JSONObject ai = new JSONObject(carDetailFixed).optJSONObject("data").optJSONObject("assetInfo");
        ok(ai.optBoolean("owned") && ai.optBoolean("ownedForever")
                && !ai.optBoolean("expired"), "carlogo assetInfo owned");
        JSONArray carBtns = ai.optJSONArray("buttonInfo");
        ok(carBtns.length() == 2
                && "ownedButton".equals(carBtns.optJSONObject(0).optString("id"))
                && "\u7acb\u5373\u4f7f\u7528".equals(
                        carBtns.optJSONObject(0).optJSONObject("conf").optString("title"))
                && !carBtns.optJSONObject(0).optJSONObject("conf").has("messageID")
                && "ownedButton".equals(carBtns.optJSONObject(1).optString("id")),
                "openActivity converted to ownedButton, button bar length preserved");

        String carDenyRaw = readNamedCapture("carlogo_deny_resp.json");
        ok(carDenyRaw != null && carDenyRaw.indexOf("\"logo_info\"") > 0,
                "real 17.06 carLogo/is_used denial capture loaded");
        String carDenyFixed = ZhouUnlock.patchCarLogoUse(carDenyRaw);
        ok(carDenyFixed != null, "carLogo/is_used denial patched");
        JSONObject cj = new JSONObject(carDenyFixed);
        JSONObject cdata = cj.optJSONObject("data");
        ok(cj.optInt("code") == 1 && Boolean.TRUE.equals(cj.opt("result"))
                && cdata.optInt("used") == 1 && cdata.optBoolean("is_used")
                && cdata.optJSONObject("logo_info").optInt("id") == 158411167
                && cdata.optJSONObject("logo_info").optInt("logo_status") == 1,
                "carLogo/is_used denial flags flipped, logo_info preserved");

        // A foreign car logo must NEVER be touched.
        String otherLogo = "{\"code\":1,\"result\":true,\"data\":{\"used\":0,"
                + "\"is_used\":false,\"logo_info\":{\"id\":205601070,\"name\":\"水豚噜噜\"}}}";
        ok(ZhouUnlock.patchCarLogoUse(otherLogo) == null,
                "non-Chouchou carLogo/is_used denial untouched");
        String otherDetail = "{\"code\":1,\"data\":{\"assetInfo\":{\"skuID\":203008912010,"
                + "\"resourceID\":\"205601070\",\"owned\":false,"
                + "\"buttonInfo\":[{\"id\":\"openActivity\",\"conf\":{}}]}}}";
        ok(ZhouUnlock.patchAssetInfo(otherDetail) == null,
                "non-Chouchou carlogo detail untouched");
        ok(ZhouUnlock.patchAssetInfo(carDenyRaw) == null,
                "carLogo/is_used response untouched by patchAssetInfo");
        ok(ZhouUnlock.patchCarLogoUse(carDetailRaw) == null,
                "carlogo detail untouched by patchCarLogoUse");

        System.out.println("ALL ZHOU UNLOCK TESTS PASSED (" + checks + " checks)");
    }
}
