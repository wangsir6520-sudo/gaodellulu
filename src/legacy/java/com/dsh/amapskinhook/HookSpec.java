package com.dsh.amapskinhook;

/**
 * Exact hook targets derived from static analysis of
 * Amap_V17.06.0.2020_android_C3060_(Build2612101125Ua75L1LDE7-64).apk
 * (8 DEX, method_ids / field_ids / string_ids indexed).
 *
 * Verified signatures:
 *   ModuleRequest.notifyJs(JsFunctionCallback, I, I, J, I, String, String)
 *   ModuleRequest.notifyJs(JsFunctionCallback, I, I, String, String, I, String, String)
 *   ModuleRequest.notifyResponse(JsFunctionCallback, I, JSONObject, String, I, String)
 *   ModuleRequest.binaryFetch(String, String, JsFunctionCallback)
 *   ModuleRequest$AjxCallback.onSuccess(AosResponse)
 *   AosResponse.getResponseBodyString() -> String
 *   AosResponse.getResponseBodyData()    -> byte[]
 *   JsFunctionCallback.callback(Object[]) -> Object
 *
 * Only these JSON field literals actually exist in the host DEX strings:
 * owned, isPaid, isVip, expireTime, payStatus. The rest of the store page
 * (activity-zone buttons, VIP labels, "猜你喜欢") is server-driven A2UI
 * payload.
 *
 * IMPORTANT (regression note): hooking AosResponse.getResponseBodyString or
 * notifyResponse / fetch / notifyJs BEFORE the original module is WRONG.
 * AmapSkinHook.forceOwned() early-returns on assetDetails.owned == true, so
 * pre-patching the raw body suppresses its buttonInfo / vipMemberData /
 * rightsCheckRes rewrite. All enhancement rewriting now runs as an AFTER hook
 * on AmapSkinHook.rewriteResponses() (see VipBridge). The constants below are
 * kept as a verified static-analysis reference for diagnostics only.
 */
public final class HookSpec {
    public static final String TARGET_PKG = "com.autonavi.minimap";

    /** AJX request/response dispatcher; verified present in classes6.dex. */
    public static final String[] AJX_REQUEST_CLASSES = {
            "com.autonavi.minimap.ajx3.modules.net.ModuleRequest",
            "com.autonavi.minimap.ajx3.modules.net.ModuleRequest$AjxCallback"
    };

    public static final String[] AJX_RESPONSE_METHODS = {
            "notifyJs", "notifyResponse", "binaryFetch", "fetch", "formatMockData"
    };

    /** Generic AOS network response — the exact place where every JSON body passes. */
    public static final String AOS_RESPONSE_CLASS = "com.amap.bundle.aosservice.response.AosResponse";
    public static final String[] AOS_BODY_METHODS = {
            "getResponseBodyString", "getResponseBodyData"
    };

    /** notifyResponse carries an already-parsed JSONObject body. */
    public static final String AJX_DISPATCH_CLASS = "com.autonavi.minimap.ajx3.modules.net.ModuleRequest";
    public static final String AJX_DISPATCH_METHOD = "notifyResponse";

    public static final String[] SP_IMPL_CLASSES = {
            "android.app.SharedPreferencesImpl",
            "android.app.SharedPreferencesImpl$EditorImpl"
    };

    public static final String[] SP_READ_METHODS = {
            "getBoolean", "getInt", "getLong", "getString"
    };

    public static final String[] SP_WRITE_METHODS = {
            "putBoolean", "putInt", "putLong", "putString"
    };

    /** Exact entitlement field literals present in the host DEX. */
    public static final String[] EXACT_FIELD_PATHS = {
            "owned", "isPaid", "isVip", "expireTime", "payStatus"
    };

    /** Exact host classes probed at install time for diagnostics. */
    public static final String[] VIP_STATE_CLASSES = {
            AOS_RESPONSE_CLASS, AJX_DISPATCH_CLASS
    };

    public static final String[] VIP_STATE_METHODS = AOS_BODY_METHODS;

    private HookSpec() {}
}
