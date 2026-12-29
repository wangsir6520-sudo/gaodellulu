package com.dsh.amapskinhook;

/** JVM tests for GitHub release version comparison and response parsing. */
public final class LuluUiUpdateTest {

    private static int checks;

    private static void ok(boolean b, String label) {
        checks++;
        if (!b) throw new AssertionError("FAIL: " + label);
    }

    public static void main(String[] args) {
        ok(LuluUi.isNewer("2.0.6", "2.0.5"), "patch bump is newer");
        ok(LuluUi.isNewer("2.1.0", "2.0.9"), "minor bump is newer");
        ok(LuluUi.isNewer("3.0.0", "2.9.9"), "major bump is newer");
        ok(!LuluUi.isNewer("2.0.5", "2.0.5"), "equal is not newer");
        ok(!LuluUi.isNewer("2.0.4", "2.0.5"), "older is not newer");
        ok(!LuluUi.isNewer("v2.0.5", "2.0.5"), "v prefix normalizes");
        ok(!LuluUi.isNewer(null, "2.0.5"), "null remote is not newer");
        ok(LuluUi.isNewer("2.0.5.1", "2.0.5"), "fourth segment is newer");

        String json = "{\"tag_name\":\"v2.0.6\",\"html_url\":\"https://github.com/wangsir6520-sudo/gaodellulu/releases/tag/v2.0.6\","
                + "\"body\":\"fix splash\","
                + "\"assets\":[{\"name\":\"amap-lulu-source-2.0.6.zip\",\"browser_download_url\":\"https://example.com/src.zip\"},"
                + "{\"name\":\"2.0.6.apk\",\"browser_download_url\":\"https://example.com/2.0.6.apk\"}]}";
        String[] rel = LuluUi.parseRelease(json);
        ok(rel != null, "parseRelease returns result");
        ok("2.0.6".equals(rel[0]), "tag stripped of v");
        ok(rel[1].endsWith("/v2.0.6"), "release html url");
        ok("https://example.com/2.0.6.apk".equals(rel[2]), "exact version APK preferred");
        ok("fix splash".equals(rel[3]), "release notes");

        String[] fallback = LuluUi.parseRelease(
                "{\"tag_name\":\"v2.0.7\",\"assets\":[{\"name\":\"other.apk\",\"browser_download_url\":\"https://example.com/other.apk\"}]}");
        ok("https://example.com/other.apk".equals(fallback[2]), "fallback to any APK asset");
        ok("".equals(fallback[3]), "missing body becomes empty notes");
        ok(LuluUi.parseRelease("null") == null, "invalid JSON returns null");
        ok(LuluUi.parseRelease(null) == null, "null response returns null");

        System.out.println("ALL LULU UPDATE TESTS PASSED (" + checks + " checks)");
    }
}
