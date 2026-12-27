package com.dsh.amapskinhook;

import org.json.JSONObject;

/** JVM stub mirroring the static fields LocalAssets.injectFrom() writes. */
public final class AmapSkinHook {
    public static JSONObject pending = new JSONObject();
    public static JSONObject voiceInfoById = new JSONObject();
    public static JSONObject laneInfoById = new JSONObject();
    public static JSONObject digitalInfoById = new JSONObject();
    /** Not in the whitelist: must never be written by the manifest. */
    public static JSONObject active = new JSONObject();
}
