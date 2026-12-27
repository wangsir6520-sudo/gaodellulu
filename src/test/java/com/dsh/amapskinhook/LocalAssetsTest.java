package com.dsh.amapskinhook;

import de.robv.android.xposed.XposedBridge;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;

/** JVM test for path A: local manifest -> AmapSkinHook static fields. */
public final class LocalAssetsTest {

    private static int checks;

    private static void ok(boolean b, String label) {
        checks++;
        if (!b) throw new AssertionError("FAIL: " + label);
        System.out.println("PASS " + label);
    }

    private static String read(String p) throws Exception {
        FileInputStream in = new FileInputStream(new File(p));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int r;
        while ((r = in.read(b)) > 0) out.write(b, 0, r);
        in.close();
        return new String(out.toByteArray(), "UTF-8");
    }

    public static void main(String[] args) throws Exception {
        String text = read("work/local_assets/local_assets.json");
        int n = LocalAssets.injectFrom(text, AmapSkinHook.class);
        ok(n == 9, "injectFrom returns 9 for the shipped manifest (got " + n + ")");

        JSONObject v = AmapSkinHook.voiceInfoById.optJSONObject("1075");
        ok(v != null, "voiceInfoById[1075] present");
        ok("1075".equals(v.optString("voiceId")), "voiceId preserved");
        ok(v.optString("url").startsWith("https://voiceip.amap.com/voiceip/voiceip/publish/"),
                "resource url injected");
        ok("874d5212d7b23587fd9f653f46b33285".equals(v.optString("md5")),
                "md5 injected");

        JSONObject bundle = AmapSkinHook.pending.optJSONObject("203008912010");
        ok(AmapSkinHook.pending.length() == 7 && bundle != null
                && "158411167".equals(AmapSkinHook.pending
                        .optJSONObject("zhou_logo_dream").optString("carlogoId"))
                && "188301523".equals(AmapSkinHook.pending
                        .optJSONObject("zhou_logo_love").optString("carlogoId")),
                "pending holds the 203008912010 bundle + 6 Chouchou carlogo IDs");
        ok("1075".equals(bundle.optString("voiceId"))
                && "205601070".equals(bundle.optString("carlogoId")),
                "paid voice + carlogo ids activated");
        ok("04111111100007739002".equals(
                bundle.optJSONObject("lane").optString("resourceID")),
                "paid lane resource activated");
        ok(!bundle.has("skin"),
                "bundle has NO skin, so makeOwnedSkin() returns null");
        ok(AmapSkinHook.laneInfoById.has("04111111100007739002"),
                "laneInfoById seeded lane key present before nullify");
        ok(AmapSkinHook.digitalInfoById.length() == 0, "digitalInfoById untouched");
        ok(AmapSkinHook.active.length() == 0,
                "field outside whitelist (active) NOT written");

        // Whitelist enforcement: a manifest trying to write 'active' is ignored.
        String evil = "{\"inject\":{\"active\":{\"pin\":\"lulu\"},"
                + "\"voiceInfoById\":{\"999\":{\"voiceId\":\"999\"}}}}";
        int n2 = LocalAssets.injectFrom(evil, AmapSkinHook.class);
        ok(n2 == 1, "whitelist: only 1 allowed target written (got " + n2 + ")");
        ok(AmapSkinHook.active.length() == 0, "whitelist: active still untouched");
        ok(AmapSkinHook.voiceInfoById.optJSONObject("999") != null,
                "whitelist: allowed voiceInfoById still injected");

        // NULL values are skipped rather than written as JSONObject.NULL.
        int n3 = LocalAssets.injectFrom(
                "{\"inject\":{\"pending\":{\"x\":null,\"y\":{\"a\":1}}}}",
                AmapSkinHook.class);
        ok(n3 == 1, "NULL skipped, real object injected (got " + n3 + ")");
        ok(!AmapSkinHook.pending.has("x"), "pending.x not created from null");
        ok(AmapSkinHook.pending.optJSONObject("y") != null, "pending.y injected");

        // Malformed / non-manifest input must never throw or inject.
        ok(LocalAssets.injectFrom("not json", AmapSkinHook.class) == 0,
                "malformed JSON returns 0");
        ok(LocalAssets.injectFrom("{\"version\":2}", AmapSkinHook.class) == 0,
                "manifest without inject section returns 0");

        // Nullify is OFF by default now: makeLuluLaneEntry() must still read
        // laneInfoById so the 噜噜 lane-level skin is injected again.
        JSONObject root = new JSONObject(text);
        ok(root.optJSONArray("nullify") == null,
                "shipped manifest leaves the lulu lane injection enabled");
        int z = LocalAssets.applyNullify(root, AmapSkinHook.class);
        ok(z == 0, "applyNullify returns 0 without a nullify section (got " + z + ")");
        ok(AmapSkinHook.laneInfoById != null,
                "laneInfoById intact -> makeLuluLaneEntry injects 噜噜 lane");
        ok(AmapSkinHook.pending != null && AmapSkinHook.voiceInfoById != null
                && AmapSkinHook.active != null,
                "no field was touched by default");
        // Optional explicit kill switch: only the whitelisted field is honoured.
        int z2 = LocalAssets.applyNullify(
                new JSONObject("{\"nullify\":[\"laneInfoById\",\"active\",\"pending\",\"cfg\"]}"),
                AmapSkinHook.class);
        ok(z2 == 1, "explicit opt-out nullifies only laneInfoById (got " + z2 + ")");
        ok(AmapSkinHook.active != null && AmapSkinHook.pending != null,
                "whitelist: active/pending still safe");

        // Path A registers NO Xposed hook at all.
        ok(XposedBridge.getHooks().isEmpty(),
                "LocalAssets registered zero Xposed hooks");

        System.out.println("ALL LOCAL ASSETS TESTS PASSED (" + checks + " checks)");
    }
}
