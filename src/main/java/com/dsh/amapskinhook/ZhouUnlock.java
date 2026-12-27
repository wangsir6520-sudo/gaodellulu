package com.dsh.amapskinhook;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;

/**
 * Exact-ID-only local entitlement refinement for the "周同学主题皮肤" store
 * item (Amap 17.06.0.2020, verified from a live store response):
 *   data.resourceList[i] = {
 *     itemId: 101003851010, productType: 34,
 *     productDetail: { itemId: 101003851010, name: "周同学主题皮肤",
 *                      sku: [{skuId: 201003851010}] },
 *     assetDetail: { owned: false, ownedForever: false, expired: false,
 *                    resourceID: "800", resourceType: 4,
 *                    rightsCheckRes: {checkPassed: true, rightsType: "none"},
 *                    detail: { bundleRule: "...\"resourceId\":\"chouchou\"..." } },
 *     expData: { owned: false, isPaid: false,
 *                vipMemberData: { isForeverOwned: false, validityOwned: false } }
 *   }
 *
 * Called from ShopOwned's single rewriteResponses AFTER hook so hook order is
 * deterministic and the original raw body still reaches forceOwned() untouched.
 *
 * The "周同学" concert hall response has a distinct four-section shape:
 *   data = {voiceData[6], carLogData[6], skinData[1], digitalData[1]}
 * whose entries carry a top-level "unLock":false padlock plus productData.
 * Structural gating on all four keys + (unLock, productData) per entry unlocks
 * every chapter safely without any name-based matching.
 *
 * Name-based or chapter-based fuzzy matching is deliberately absent: search
 * placeholders and recommendation copy on "我的" / skin-detail pages often
 * mention "周同学" or chapter titles, and touching those responses caused the
 * page to flash and close. Only the exact itemId / skuId / resourceID+type /
 * chouchou bundleRule or the exact four-section concert payload are accepted.
 */
public final class ZhouUnlock {
    private static final String TAG = "AmapSkinLab";
    private static final String ITEM_ID = "101003851010";
    private static final String SKU_ID = "201003851010";
    private static final String RESOURCE_ID = "800";
    private static final String BUNDLE_KEY = "chouchou";
    private static final int MAX_DEPTH = 12;
    private static final int MAX_NODES = 6000;

    /** Exact IDs of the six 周同学 典藏车标 (completeCarID / carlogoID / skuID). */
    private static final String[] ZHOU_CARLOGO_IDS = {
            "5900194", "158411167", "201005096003",
            "5100261", "162012004", "201005096004",
            "5200242", "191400523", "201005096005",
            "7000015", "188001442", "201005096006",
            "5100262", "188301511", "201005096008",
            "5100263", "188301523", "201005096007"
    };

    private static int sNodes;

    private ZhouUnlock() {}

    /** Cheap pre-filter: non-Chouchou traffic pays only a few indexOf calls. */
    public static boolean looksLikeZhou(String s) {
        if (s == null || s.length() < 16) return false;
        return s.indexOf(ITEM_ID) >= 0
                || s.indexOf(SKU_ID) >= 0
                || s.indexOf("\"chouchou\"") >= 0
                || (s.indexOf("\"resourceID\":\"800\"") >= 0
                    && s.indexOf("\"resourceType\":4") >= 0)
                || (s.indexOf("\"voiceData\"") >= 0
                    && s.indexOf("\"carLogData\"") >= 0
                    && s.indexOf("\"skinData\"") >= 0
                    && s.indexOf("\"digitalData\"") >= 0);
    }

    public static String patch(String s) {
        if (!looksLikeZhou(s)) return null;
        try {
            sNodes = 0;
            char c = s.charAt(0);
            while (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                s = s.substring(1);
                if (s.length() == 0) return null;
                c = s.charAt(0);
            }
            if (c != '{' && c != '[') return null;
            int[] hits = new int[1];
            if (c == '{') {
                JSONObject root = new JSONObject(s);
                patchScene(root, hits);
                walk(root, 0, hits);
                if (hits[0] > 0) {
                    note("ZHOU_UNLOCK patched entries=" + hits[0]);
                    return root.toString();
                }
            } else {
                JSONArray root = new JSONArray(s);
                walkArray(root, 0, hits);
                if (hits[0] > 0) {
                    note("ZHOU_UNLOCK patched entries=" + hits[0]);
                    return root.toString();
                }
            }
        } catch (Throwable t) {
            err("ZHOU_UNLOCK_PATCH_ERROR " + t);
        }
        return null;
    }

    /**
     * Concert activity config carries the map padlocks: taskList[i].status
     * (3 = locked / expired, 2 = current active chapter), userDataInfo.currTimes
     * and progressInfo/popupInfo. Exact structural gate on taskList +
     * progressInfo + btnSkuList plus the activity title prevents any other
     * response from being touched.
     */
    public static String patchAct(String s) {
        if (s == null || s.length() < 100
                || s.indexOf("\"taskList\"") < 0
                || s.indexOf("\"progressInfo\"") < 0
                || s.indexOf("\"btnSkuList\"") < 0
                || s.indexOf("\u5468\u540c\u5b66") < 0) return null;
        try {
            JSONObject root = new JSONObject(s);
            JSONObject data = root.optJSONObject("data");
            if (data == null || !data.has("taskList") || !data.has("progressInfo")) return null;
            JSONObject act = data.optJSONObject("actInfo");
            if (act == null || act.optString("title", "").indexOf("\u5468\u540c\u5b66") < 0) {
                return null;
            }
            boolean changed = false;
            JSONArray tasks = data.optJSONArray("taskList");
            if (tasks != null) {
                for (int i = 0; i < tasks.length(); i++) {
                    JSONObject t = tasks.optJSONObject(i);
                    if (t == null) continue;
                    if (t.optInt("status", -1) != 4) {
                        t.put("status", 4);
                        changed = true;
                    }
                    JSONObject u = t.optJSONObject("userDataInfo");
                    if (u != null) {
                        int total = u.optInt("totalTimes", 1);
                        if (u.optInt("currTimes", -1) < total) {
                            u.put("currTimes", total);
                            changed = true;
                        }
                    }
                }
            }
            JSONObject prog = data.optJSONObject("progressInfo");
            if (prog != null) {
                int total = prog.optInt("totalTimes", 14);
                if (prog.optInt("currTimes", -1) != total) {
                    prog.put("currTimes", total);
                    changed = true;
                }
                String title = prog.optString("title", "");
                String want = "\u5df2\u89e3\u9501" + total + "/" + total + "\u4e2a\u9636\u6bb5";
                if (!want.equals(title)) {
                    prog.put("title", want);
                    changed = true;
                }
            }
            JSONObject popup = data.optJSONObject("popupInfo");
            if (popup != null) {
                int total = popup.optInt("totalTimes", 6);
                if (popup.optInt("currTimes", -1) != total) {
                    popup.put("currTimes", total);
                    changed = true;
                }
                if (popup.optInt("taskStatus", -1) != 3) {
                    popup.put("taskStatus", 3);
                    changed = true;
                }
            }
            // Each reward's bonusInfo.status = 1 means "not obtained".
            if (tasks != null) {
                for (int i = 0; i < tasks.length(); i++) {
                    JSONObject t = tasks.optJSONObject(i);
                    if (t == null) continue;
                    JSONArray bc = t.optJSONArray("bonusConf");
                    if (bc == null) continue;
                    for (int j = 0; j < bc.length(); j++) {
                        JSONObject b = bc.optJSONObject(j);
                        if (b == null) continue;
                        JSONObject bi = b.optJSONObject("bonusInfo");
                        if (bi != null && bi.optInt("status", -1) != 2) {
                            bi.put("status", 2);
                            changed = true;
                        }
                    }
                }
            }
            JSONArray skus = data.optJSONArray("btnSkuList");
            if (skus != null && skus.length() > 0) {
                data.put("btnSkuList", new JSONArray());
                changed = true;
            }
            if (changed) {
                note("ZHOU_UNLOCK act tasks unlocked");
                return root.toString();
            }
        } catch (Throwable t) {
            err("ZHOU_UNLOCK_ACT_ERROR " + t);
        }
        return null;
    }

    /**
     * Exact structural gate for the 周同学 concert payload. All four sections
     * must be present and every touched entry must carry both "unLock" and
     * "productData"; no title or chapter-name matching is used.
     */
    private static boolean isChouchouScene(JSONObject root) {
        JSONObject data = root.optJSONObject("data");
        return data != null
                && data.has("voiceData") && data.has("carLogData")
                && data.has("skinData") && data.has("digitalData");
    }

    private static void patchScene(JSONObject root, int[] hits) {
        if (!isChouchouScene(root)) return;
        JSONObject data = root.optJSONObject("data");
        String[] sections = {"voiceData", "carLogData", "skinData", "digitalData"};
        for (int s = 0; s < sections.length; s++) {
            JSONArray arr = data.optJSONArray(sections[s]);
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.optJSONObject(i);
                if (e == null || !e.has("unLock") || !e.has("productData")) continue;
                if (unlockSceneEntry(e)) hits[0]++;
            }
        }
    }

    private static boolean unlockSceneEntry(JSONObject entry) {
        boolean changed = setBool(entry, "unLock", true);
        JSONObject pd = entry.optJSONObject("productData");
        if (pd == null) return changed;
        JSONObject ad = pd.optJSONObject("assetDetail");
        if (ad != null) changed |= unlockAssetDetail(ad);
        JSONObject exp = pd.optJSONObject("expData");
        if (exp != null) changed |= unlockExpData(exp);
        return changed;
    }

    private static boolean unlockAssetDetail(JSONObject ad) {
        if (ad == null) return false;
        boolean changed = false;
        changed |= setBool(ad, "owned", true);
        changed |= setBool(ad, "ownedForever", true);
        changed |= setBool(ad, "expired", false);
        JSONObject rights = ad.optJSONObject("rightsCheckRes");
        if (rights != null) {
            changed |= setBool(rights, "checkPassed", true);
            if (!"forever".equals(rights.optString("rightsType", ""))) {
                rights.put("rightsType", "forever");
                changed = true;
            }
        }
        return changed;
    }

    private static boolean unlockExpData(JSONObject exp) {
        if (exp == null) return false;
        boolean changed = false;
        changed |= setBool(exp, "owned", true);
        changed |= setBool(exp, "foreverOwned", true);
        changed |= setBool(exp, "validityOwned", true);
        changed |= setBool(exp, "isPaid", true);
        changed |= setBool(exp, "isViewPaid", true);
        if (exp.has("buySchema") && exp.optString("buySchema", "").length() > 0) {
            exp.put("buySchema", "");
            changed = true;
        }
        Object status = exp.opt("status");
        if (status instanceof Number && ((Number) status).intValue() < 1) {
            exp.put("status", 1);
            changed = true;
        }
        JSONObject vip = exp.optJSONObject("vipMemberData");
        if (vip != null) {
            changed |= setBool(vip, "isForeverOwned", true);
            changed |= setBool(vip, "validityOwned", true);
            changed |= setBool(vip, "isVipMemberProduct", true);
            changed |= setBool(vip, "isVipProduct", true);
        }
        return changed;
    }

    private static void walk(JSONObject o, int depth, int[] hits) {
        if (o == null || depth > MAX_DEPTH || ++sNodes > MAX_NODES) return;
        if (isZhouEntry(o) || isZhouAssetDetail(o)) {
            if (unlockEntry(o)) hits[0]++;
        }
        Iterator<String> it = o.keys();
        while (it.hasNext() && sNodes <= MAX_NODES) {
            String key = it.next();
            Object val;
            try { val = o.opt(key); } catch (Throwable ignored) { continue; }
            if (val instanceof JSONObject) {
                walk((JSONObject) val, depth + 1, hits);
            } else if (val instanceof JSONArray) {
                walkArray((JSONArray) val, depth + 1, hits);
            }
        }
    }

    private static void walkArray(JSONArray a, int depth, int[] hits) {
        if (a == null || depth > MAX_DEPTH) return;
        for (int i = 0; i < a.length() && sNodes <= MAX_NODES; i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) walk((JSONObject) v, depth + 1, hits);
            else if (v instanceof JSONArray) walkArray((JSONArray) v, depth + 1, hits);
        }
    }

    /** Exact-ID store entry that owns productDetail/assetDetail/expData. */
    private static boolean isZhouEntry(JSONObject o) {
        if (!o.has("assetDetail") && !o.has("productDetail")) return false;
        if (ITEM_ID.equals(o.optString("itemId", ""))) return true;
        if (SKU_ID.equals(o.optString("skuId", ""))) return true;
        JSONObject pd = o.optJSONObject("productDetail");
        if (pd != null) {
            if (ITEM_ID.equals(pd.optString("itemId", ""))) return true;
            JSONArray sku = pd.optJSONArray("sku");
            if (sku != null) {
                for (int i = 0; i < sku.length(); i++) {
                    JSONObject s = sku.optJSONObject(i);
                    if (s != null && SKU_ID.equals(s.optString("skuId", ""))) return true;
                }
            }
        }
        JSONObject ad = o.optJSONObject("assetDetail");
        return ad != null && isZhouAssetDetail(ad);
    }

    /** Exact-ID standalone assetDetail (product-detail / use-state response). */
    private static boolean isZhouAssetDetail(JSONObject ad) {
        if (ad == null) return false;
        if (RESOURCE_ID.equals(ad.optString("resourceID", ""))
                && ad.optInt("resourceType", -1) == 4) return true;
        JSONObject detail = ad.optJSONObject("detail");
        return detail != null && (detail.optString("bundleRule", "").indexOf("chouchou") >= 0
                || BUNDLE_KEY.equals(detail.optString("resourceId", "")));
    }

    private static boolean unlockEntry(JSONObject entry) {
        boolean changed = false;
        JSONObject ad = entry.optJSONObject("assetDetail");
        if (ad != null && isZhouAssetDetail(ad)) {
            changed |= setBool(ad, "owned", true);
            changed |= setBool(ad, "ownedForever", true);
            changed |= setBool(ad, "expired", false);
            JSONObject rights = ad.optJSONObject("rightsCheckRes");
            if (rights != null) {
                changed |= setBool(rights, "checkPassed", true);
                if (!"forever".equals(rights.optString("rightsType", ""))) {
                    rights.put("rightsType", "forever");
                    changed = true;
                }
            }
        }
        JSONObject exp = entry.optJSONObject("expData");
        if (exp != null) {
            changed |= setBool(exp, "owned", true);
            changed |= setBool(exp, "isPaid", true);
            Object status = exp.opt("status");
            if (status instanceof Number && ((Number) status).intValue() < 1) {
                exp.put("status", 1);
                changed = true;
            }
            JSONObject vip = exp.optJSONObject("vipMemberData");
            if (vip != null) {
                changed |= setBool(vip, "isForeverOwned", true);
                changed |= setBool(vip, "validityOwned", true);
                changed |= setBool(vip, "isVipMember", true);
                changed |= setBool(vip, "isVipMemberProduct", true);
                changed |= setBool(vip, "isVipProduct", true);
            }
        }
        if (ad == null && entry.has("owned") && isZhouAssetDetail(entry)) {
            changed |= setBool(entry, "owned", true);
            changed |= setBool(entry, "ownedForever", true);
            changed |= setBool(entry, "expired", false);
            JSONObject rights = entry.optJSONObject("rightsCheckRes");
            if (rights != null) {
                changed |= setBool(rights, "checkPassed", true);
                if (!"forever".equals(rights.optString("rightsType", ""))) {
                    rights.put("rightsType", "forever");
                    changed = true;
                }
            }
        }
        return changed;
    }

    /** Preserve the original JSON value type of every patched flag. */
    private static boolean setBool(JSONObject o, String key, boolean want) {
        Object cur = o.opt(key);
        if (cur instanceof Boolean) {
            if (want == Boolean.TRUE.equals(cur)) return false;
            o.put(key, want);
            return true;
        }
        if (cur instanceof Number) {
            int v = ((Number) cur).intValue();
            if ((want && v == 1) || (!want && v == 0)) return false;
            o.put(key, want ? 1 : 0);
            return true;
        }
        if (cur instanceof String) {
            String s = (String) cur;
            boolean isTrue = "true".equalsIgnoreCase(s) || "1".equals(s)
                    || "owned".equalsIgnoreCase(s) || "ownedforever".equalsIgnoreCase(s);
            if (want == isTrue) return false;
            o.put(key, want ? "true" : "false");
            return true;
        }
        o.put(key, want);
        return true;
    }

    /**
     * Local allow for /ws/aos/personal/digital/set when the server rejects
     * the Chouchou digital/voice activation with code 95 (missing VIP token).
     * Called only inside the short request window from NativeStore.patch(),
     * so ordinary error responses are never touched.
     */
    public static String patchSet(String body) {
        if (body == null || body.length() > 400 || body.charAt(0) != '{') return null;
        if (body.indexOf("\"code\":95") < 0 || body.indexOf("\"result\":false") < 0
                || body.indexOf("\"gsId\"") < 0 || body.indexOf("\"version\"") < 0) return null;
        try {
            JSONObject o = new JSONObject(body);
            if (o.optInt("code", -1) != 95 || !Boolean.FALSE.equals(o.opt("result"))) return null;
            o.put("code", 1);
            o.put("result", true);
            o.put("message", "Successful");
            if (o.opt("data") == null || JSONObject.NULL.equals(o.opt("data"))) {
                o.put("data", new JSONObject());
            }
            note("ZHOU_UNLOCK digital/set allowed code 95 -> 1");
            return o.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Local allow for /ws/user/vassets/use when the server rejects the
     * Chouchou asset activation with code "100000" ("code is not 1").
     * Strictly gated to the setup request window by NativeStore.patch().
     */
    public static String patchUse(String body) {
        if (body == null || body.length() > 400 || body.charAt(0) != '{') return null;
        if (body.indexOf("\"code\":\"100000\"") < 0
                || body.indexOf("code is not 1") < 0
                || body.indexOf("\"result\":\"false\"") < 0
                || body.indexOf("\"gsId\"") < 0) return null;
        try {
            JSONObject o = new JSONObject(body);
            if (!"100000".equals(o.optString("code", ""))
                    || !"false".equals(o.optString("result", ""))) return null;
            o.put("code", "1");
            o.put("result", "true");
            o.put("message", "Successful");
            if (o.opt("data") == null || JSONObject.NULL.equals(o.opt("data"))) {
                o.put("data", new JSONObject());
            }
            note("ZHOU_UNLOCK vassets/use allowed code 100000 -> 1");
            return o.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isZhouCarLogoId(String id) {
        if (id == null || id.length() == 0) return false;
        for (int i = 0; i < ZHOU_CARLOGO_IDS.length; i++) {
            if (ZHOU_CARLOGO_IDS[i].equals(id)) return true;
        }
        return false;
    }

    private static boolean looksLikeZhouCarLogo(String s) {
        if (s == null || s.length() < 100 || s.indexOf("\"assetInfo\"") < 0) return false;
        for (int i = 0; i < ZHOU_CARLOGO_IDS.length; i++) {
            if (s.indexOf(ZHOU_CARLOGO_IDS[i]) >= 0) return true;
        }
        return false;
    }

    private static boolean isZhouCarLogoAsset(JSONObject ai) {
        if (ai == null) return false;
        if (isZhouCarLogoId(ai.optString("skuID", ""))
                || isZhouCarLogoId(ai.optString("resourceID", ""))) return true;
        JSONObject det = ai.optJSONObject("detail");
        return det != null && (isZhouCarLogoId(String.valueOf(det.opt("carlogoID")))
                || isZhouCarLogoId(String.valueOf(det.opt("completeCarID"))));
    }

    /**
     * Product-detail response for one of the six 周同学 典藏车标:
     *   data.assetInfo = { skuID, resourceID, owned:false,
     *     buttonInfo:[{id:"openActivity", title:"去活动专区获取"},
     *                 {id:"ownedButton", title:"立即使用"}],
     *     expData:{skuConfig:{items:{assets:{owned:false}}}},
     *     detail:{carlogoID, completeCarID} }
     * The renderer gives openActivity priority over ownedButton regardless of
     * array order, so it shows "去活动专区获取", and dropping the entry leaves
     * the button bar blank. Convert the openActivity slot into an ownedButton
     * slot (same array length, ownedButton conf) so the detail page offers
     * "立即使用" and issues carLogo/is_used. forceOwned() never runs on this
     * body: it requires data.assetDetails + data.skuInfo, not data.assetInfo.
     */
    public static String patchAssetInfo(String s) {
        if (!looksLikeZhouCarLogo(s)) return null;
        try {
            JSONObject root = new JSONObject(s);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            JSONObject ai = data.optJSONObject("assetInfo");
            if (!isZhouCarLogoAsset(ai)) return null;
            boolean changed = false;
            changed |= setBool(ai, "owned", true);
            changed |= setBool(ai, "ownedForever", true);
            changed |= setBool(ai, "expired", false);
            JSONObject rights = ai.optJSONObject("rightsCheckRes");
            if (rights != null) {
                changed |= setBool(rights, "checkPassed", true);
                if (!"forever".equals(rights.optString("rightsType", ""))) {
                    rights.put("rightsType", "forever");
                    changed = true;
                }
            }
            JSONArray btns = ai.optJSONArray("buttonInfo");
            if (btns != null && btns.length() > 0) {
                boolean hasOwned = false;
                for (int i = 0; i < btns.length(); i++) {
                    JSONObject b = btns.optJSONObject(i);
                    if (b != null && "ownedButton".equals(b.optString("id", ""))) {
                        hasOwned = true;
                    }
                }
                for (int i = 0; i < btns.length(); i++) {
                    JSONObject b = btns.optJSONObject(i);
                    if (b == null || !"openActivity".equals(b.optString("id", ""))) continue;
                    b.put("id", "ownedButton");
                    JSONObject conf = new JSONObject();
                    conf.put("title", "\u7acb\u5373\u4f7f\u7528");
                    conf.put("schema", "");
                    b.put("conf", conf);
                    changed = true;
                }
                if (!hasOwned) {
                    JSONObject ownedBtn = new JSONObject();
                    ownedBtn.put("id", "ownedButton");
                    JSONObject conf = new JSONObject();
                    conf.put("title", "\u7acb\u5373\u4f7f\u7528");
                    conf.put("schema", "");
                    ownedBtn.put("conf", conf);
                    btns.put(ownedBtn);
                    changed = true;
                }
            }
            if (changed) {
                note("ZHOU_UNLOCK carlogo assetInfo unlocked id=" + ai.optString("resourceID", "")
                        + " sku=" + ai.optString("skuID", ""));
                return root.toString();
            }
        } catch (Throwable t) {
            err("ZHOU_UNLOCK_CARLOGO_ASSET_ERROR " + t);
        }
        return null;
    }

    /**
     * /ws/user/vassets/carLogo/is_used returns code=1/result=true for a
     * 周同学 车标 but data.used=0, data.is_used=false, logo_status=3 because
     * the server holds no entitlement record. The original module also emits
     * IGNORED_FREE_CARLOGO for logo_id=158411167... (absent from pending),
     * so it never rewrites this denial. Flip the three denial flags while
     * preserving logo_info so the client can commit the chosen car logo.
     */
    public static String patchCarLogoUse(String body) {
        if (body == null || body.length() < 60 || body.length() > 8000
                || body.charAt(0) != '{' || body.indexOf("\"logo_info\"") < 0
                || body.indexOf("\"is_used\"") < 0) return null;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            JSONObject info = data.optJSONObject("logo_info");
            if (info == null) return null;
            String id = info.optString("id", "");
            if (id.length() == 0) id = info.optString("logoId", "");
            if (!isZhouCarLogoId(id)) return null;
            Object used = data.opt("used");
            Object isUsed = data.opt("is_used");
            boolean denied = (used instanceof Number && ((Number) used).intValue() == 0)
                    || Boolean.FALSE.equals(isUsed)
                    || "0".equals(String.valueOf(used))
                    || "false".equals(String.valueOf(isUsed))
                    || info.optInt("logo_status", 0) == 3;
            if (!denied) return null;
            setBool(data, "used", true);
            setBool(data, "is_used", true);
            if (info.has("logo_status")) info.put("logo_status", 1);
            root.put("code", 1);
            root.put("result", true);
            note("ZHOU_UNLOCK carLogo/is_used allowed id=" + id
                    + " name=" + info.optString("name", ""));
            return root.toString();
        } catch (Throwable t) {
            err("ZHOU_UNLOCK_CARLOGO_USE_ERROR " + t);
        }
        return null;
    }

    private static void note(String s) {
        try { Log.i(TAG, s); } catch (Throwable ignored) {}
    }

    private static void err(String s) {
        try { Log.w(TAG, s); } catch (Throwable ignored) {}
    }
}
