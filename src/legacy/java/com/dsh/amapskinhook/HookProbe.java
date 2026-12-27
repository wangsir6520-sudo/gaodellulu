package com.dsh.amapskinhook;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;

/**
 * Structured response sampler used to derive exact hook fields from a real device.
 *
 * It never writes to disk and stops after a fixed number of lines, so it cannot
 * reintroduce the synchronous-IO stutter previously seen when using skins.
 * Output format (logcat tag AmapSkinLab):
 *     VIP_PROBE &lt;where&gt; &lt;json.path&gt;=&lt;value&gt;
 */
public final class HookProbe {
    private static final String TAG = "AmapSkinLab";
    private static final int MAX_LINES = 60;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_NODES = 3000;

    private static final String[] INTEREST = {
            "vip", "member", "owned", "pay", "rights", "button", "privilege",
            "expire", "level", "status", "sku", "asset", "feed", "guess",
            "activity", "schema", "title", "conf"
    };

    private static int sLines;
    private static int sNodes;

    private HookProbe() {}

    public static void sample(String where, String s) {
        if (s == null || s.length() < 12 || sLines >= MAX_LINES) return;
        if (s.indexOf('{') < 0 && s.indexOf('[') < 0) return;
        try {
            sNodes = 0;
            char first = s.charAt(0);
            while (first == ' ' || first == '\n' || first == '\r' || first == '\t') {
                s = s.substring(1);
                if (s.length() == 0) return;
                first = s.charAt(0);
            }
            if (first == '{') {
                walkObject(new JSONObject(s), "", 0, where);
            } else if (first == '[') {
                walkArray(new JSONArray(s), "", 0, where);
            }
        } catch (Throwable ignored) {
            // Sampling must never affect the host response path.
        }
    }

    /** Sample an already-parsed object; zero extra JSON parsing on the hot path. */
    public static void sampleObject(JSONObject o, String where) {
        if (o == null || sLines >= MAX_LINES) return;
        try {
            sNodes = 0;
            walkObject(o, "", 0, where);
        } catch (Throwable ignored) {}
    }

    /** Sample an already-parsed array; zero extra JSON parsing on the hot path. */
    public static void sampleArray(JSONArray a, String where) {
        if (a == null || sLines >= MAX_LINES) return;
        try {
            sNodes = 0;
            walkArray(a, "", 0, where);
        } catch (Throwable ignored) {}
    }

    /** Report which exact host classes exist; used once HookSpec is filled. */
    public static void probeClasses(String[] names, ClassLoader cl) {
        if (names == null || cl == null) return;
        for (int i = 0; i < names.length; i++) {
            boolean hit;
            try {
                Class.forName(names[i], false, cl);
                hit = true;
            } catch (Throwable t) {
                hit = false;
            }
            log("VIP_PROBE class=" + names[i] + " hit=" + hit);
        }
    }

    /** Log store / membership request URLs seen by the original fetch hook. */
    public static void noteUrl(String options) {
        if (options == null || sLines >= MAX_LINES) return;
        try {
            String u = new JSONObject(options).optString("url", "");
            if (u.length() == 0) return;
            String low = u.toLowerCase(java.util.Locale.ROOT);
            if (low.indexOf("vip") < 0 && low.indexOf("member") < 0
                    && low.indexOf("product") < 0 && low.indexOf("rights") < 0
                    && low.indexOf("mall") < 0 && low.indexOf("skin") < 0
                    && low.indexOf("pay") < 0 && low.indexOf("vassets") < 0) return;
            log("VIP_PROBE url=" + clip(u));
        } catch (Throwable ignored) {}
    }

    private static void walkObject(JSONObject o, String path, int depth, String where) {
        if (o == null || depth > MAX_DEPTH || ++sNodes > MAX_NODES || sLines >= MAX_LINES) return;
        Iterator<String> it = o.keys();
        while (it.hasNext() && sLines < MAX_LINES) {
            String key = it.next();
            Object val;
            try { val = o.opt(key); } catch (Throwable t) { continue; }
            String p = path.length() == 0 ? key : path + "." + key;
            if (interesting(key)) emit(where, p, val);
            if (val instanceof JSONObject) {
                walkObject((JSONObject) val, p, depth + 1, where);
            } else if (val instanceof JSONArray) {
                walkArray((JSONArray) val, p, depth + 1, where);
            } else if (val instanceof String) {
                String str = (String) val;
                if (str.length() > 8 && (str.charAt(0) == '{' || str.charAt(0) == '[')) {
                    try {
                        if (str.charAt(0) == '{') walkObject(new JSONObject(str), p + "$", depth + 1, where);
                        else walkArray(new JSONArray(str), p + "$", depth + 1, where);
                    } catch (Throwable ignored) {}
                }
            }
        }
    }

    private static void walkArray(JSONArray a, String path, int depth, String where) {
        if (a == null || depth > MAX_DEPTH || sLines >= MAX_LINES) return;
        int len = a.length();
        for (int i = 0; i < len && sNodes <= MAX_NODES && sLines < MAX_LINES; i++) {
            sNodes++;
            String p = path + "[" + i + "]";
            Object val = a.opt(i);
            if (val instanceof JSONObject) {
                walkObject((JSONObject) val, p, depth + 1, where);
            } else if (val instanceof JSONArray) {
                walkArray((JSONArray) val, p, depth + 1, where);
            } else if (interesting(path)) {
                emit(where, p, val);
            }
        }
    }

    private static boolean interesting(String key) {
        if (key == null) return false;
        String low = key.toLowerCase(java.util.Locale.ROOT);
        for (int i = 0; i < INTEREST.length; i++) {
            if (low.indexOf(INTEREST[i]) >= 0) return true;
        }
        return false;
    }

    private static void emit(String where, String path, Object val) {
        String text;
        if (val == null || val == JSONObject.NULL) text = "null";
        else if (val instanceof String) text = clip((String) val);
        else text = String.valueOf(val);
        log("VIP_PROBE " + where + " " + path + "=" + text);
    }

    private static String clip(String s) {
        if (s.length() <= 80) return s;
        return s.substring(0, 80) + "...";
    }

    private static void log(String s) {
        try { Log.i(TAG, s); } catch (Throwable ignored) {}
        sLines++;
    }
}
