#!/usr/bin/env bash
# Restore the tabbed settings UI (首页/扩展/我的 + 使用说明/运行环境/关于/赞赏作者)
# on top of the Path A local-assets build.
#
# Invariants:
#   - classes.dex stays byte-identical to the working 2.0 baseline
#   - classes2.dex = original smali2 tree + LuluUi + LocalAssets + 3 guarded patches
#   - no LocalVip / StoreUnlock / VipBridge / HookProbe / HookSpec / Compat1620
#   - rewriteResponses AFTER hooks are ShopOwned (owned list) + ZhouUnlock
#     (Chouchou entitlement); the original raw body still reaches forceOwned()
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA="tools/jre/jdk-17.0.21.1+2-jre/bin/java.exe"
APKSIGNER="tools/build-tools/android-14/lib/apksigner.jar"
VERSION="${1:-2.0.12-beta}"
# Optional second argument: build into an isolated trial APK without touching
# the desktop delivery (used for A-stage frame-rate trials).
OUT_APK="${2:-D:/Users/Desktop/高德噜噜${VERSION}_增强版.apk}"

if [ -f "$OUT_APK" ]; then
  mkdir -p work/out
  cp "$OUT_APK" "work/out/pre_ui_restore_${VERSION}.apk"
  echo "BACKUP -> work/out/pre_ui_restore_${VERSION}.apk"
fi

# 1. Compile UI layer only (LuluUi + LocalAssets) -> DEX -> smali
rm -rf work/ui_classes work/ui_dex work/ui_smali work/xposed_api_classes
mkdir -p work/ui_classes work/ui_dex work/ui_smali work/xposed_api_classes
# Compile-only Xposed API signatures. These MUST NOT enter the DEX: on a real
# device LSPosed supplies de.robv.android.xposed.* from the framework.
"$JAVA" -cp tools/lib/ecj.jar org.eclipse.jdt.internal.compiler.batch.Main \
  -source 8 -target 8 -nowarn -encoding UTF-8 \
  -cp "tools/lib/android.jar;tools/lib/json.jar" \
  -d work/xposed_api_classes \
  $(find work/java_stubs/de/robv/android/xposed -name "*.java")
"$JAVA" -cp tools/lib/ecj.jar org.eclipse.jdt.internal.compiler.batch.Main \
  -source 8 -target 8 -nowarn -encoding UTF-8 \
  -cp "tools/lib/android.jar;tools/lib/json.jar;work/xposed_api_classes" \
  -d work/ui_classes \
  work/java_src/com/dsh/amapskinhook/LuluUi.java \
  work/java_src/com/dsh/amapskinhook/LocalAssets.java \
  work/java_src/com/dsh/amapskinhook/ShopOwned.java \
  work/java_src/com/dsh/amapskinhook/NativeStore.java \
  work/java_src/com/dsh/amapskinhook/EntryCleaner.java \
  work/java_src/com/dsh/amapskinhook/ZhouUnlock.java \
  work/java_src/com/dsh/amapskinhook/FrameRateUnlock.java
"$JAVA" -cp tools/lib/r8.jar com.android.tools.r8.D8 --min-api 26 \
  --lib tools/lib/android.jar --lib tools/lib/json.jar --lib work/xposed_api_classes \
  --output work/ui_dex $(find work/ui_classes -name "*.class")
"$JAVA" -cp "tools/lib/*" org.jf.baksmali.Main disassemble \
  -o work/ui_smali work/ui_dex/classes.dex

# 2. Original smali2 tree + UI smali + minimal guarded patches
rm -rf work/smali2_ui
cp -r work/smali2_orig work/smali2_ui
cp work/ui_smali/com/dsh/amapskinhook/*.smali \
   work/smali2_ui/com/dsh/amapskinhook/
LULU_VERSION="$VERSION" python work/apply_patch_ui.py

# 3. Assemble classes2.dex and normalize the DEX header to 038
mkdir -p work/classes_out
rm -f work/classes_out/classes2.dex
"$JAVA" -cp "tools/lib/*" org.jf.smali.Main assemble \
  -o work/classes_out/classes2.dex work/smali2_ui
python work/fix_dex038.py classes2.dex

# 4. Repack (original bytes except classes2.dex), sign, sync
python work/set_version.py "$VERSION"
# Official builds keep the frame_rate manifest section (navigation-only fps
# unlock, switchable in the UI). LULU_NO_FRAME_RATE=1 strips it for a fallback build.
LULU_NO_FRAME_RATE="${LULU_NO_FRAME_RATE:-0}" python work/repack_local.py work/out/ui_local_unsigned.apk
"$JAVA" -jar "$APKSIGNER" sign --ks work/sign.jks --ks-pass pass:${SIGN_KEY_PASS:?set SIGN_KEY_PASS} \
  --key-pass pass:${SIGN_KEY_PASS} --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT_APK" work/out/ui_local_unsigned.apk
"$JAVA" -jar "$APKSIGNER" verify --verbose "$OUT_APK"
echo "UI + LOCAL ASSETS BUILD OK -> $OUT_APK"
