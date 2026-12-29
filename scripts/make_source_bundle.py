"""Assemble a clean, secret-free source bundle for GitHub upload."""
import json
import os
import shutil
import zipfile

ROOT = r"C:/Users/汪功臣/WorkBuddy/2026-12-25-08-26-19/work"
B = os.path.join(ROOT, "github_bundle")
ZIP_PATH = r"D:/Users/Desktop/高德噜噜_源码_2.0.7.zip"


def cp(src, dst):
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    shutil.copy2(src, dst)


ACTIVE = ["LuluUi", "LocalAssets", "ShopOwned", "NativeStore", "EntryCleaner", "ZhouUnlock", "FrameRateUnlock"]
LEGACY = ["ExactHooks", "HookProbe", "HookSpec", "LocalVip", "StoreUnlock", "VipBridge"]
SCRIPTS = [
    "build_ui_local.sh", "repack_local.py", "fix_dex038.py",
    "apply_patch_ui.py", "set_version.py", "test_local_assets.py",
    "localize_assets.py", "apply_patch.py", "apply_patch_local.py",
    "make_source_bundle.py", "github_publish.py",
]


def trim(o):
    if isinstance(o, dict):
        return {k: trim(v) for k, v in o.items()}
    if isinstance(o, list):
        return [trim(v) for v in o]
    if isinstance(o, str) and len(o) > 180 and o.startswith("http"):
        return ""
    return o


def main():
    os.makedirs(B, exist_ok=True)
    for n in ACTIVE:
        cp(os.path.join(ROOT, "java_src/com/dsh/amapskinhook", n + ".java"),
           os.path.join(B, "src/main/java/com/dsh/amapskinhook", n + ".java"))
    for n in LEGACY:
        cp(os.path.join(ROOT, "java_src/com/dsh/amapskinhook", n + ".java"),
           os.path.join(B, "src/legacy/java/com/dsh/amapskinhook", n + ".java"))
    tdir = os.path.join(ROOT, "test_src/com/dsh/amapskinhook")
    for f in os.listdir(tdir):
        if f.endswith(".java"):
            cp(os.path.join(tdir, f),
               os.path.join(B, "src/test/java/com/dsh/amapskinhook", f))
    sdir = os.path.join(ROOT, "java_stubs")
    for b, _, fs in os.walk(sdir):
        for f in fs:
            rel = os.path.relpath(os.path.join(b, f), sdir)
            cp(os.path.join(b, f), os.path.join(B, "src/test_stubs", rel))
    for f in SCRIPTS:
        src = os.path.join(ROOT, f)
        if f == "build_ui_local.sh":
            s = open(src, encoding="utf-8").read()
            s = s.replace("--ks-pass pass:123456",
                          "--ks-pass pass:${SIGN_KEY_PASS:?set SIGN_KEY_PASS}")
            s = s.replace("--key-pass pass:123456", "--key-pass pass:${SIGN_KEY_PASS}")
            dst = os.path.join(B, "scripts", f)
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            with open(dst, "w", encoding="utf-8", newline="\n") as fo:
                fo.write(s)
        else:
            cp(src, os.path.join(B, "scripts", f))
    cp(os.path.join(ROOT, "local_assets/local_assets.json"),
       os.path.join(B, "assets/local_assets.json"))
    for name in ("zhou_chapters.json", "zhou_act.json",
                 "zhou_logo_detail_raw.json", "carlogo_deny_resp.json"):
        d = json.load(open(os.path.join(ROOT, "local_assets", name), encoding="utf-8"))
        out = json.dumps(trim(d), ensure_ascii=False, separators=(",", ":"))
        dst = os.path.join(B, "samples", name)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        with open(dst, "w", encoding="utf-8", newline="\n") as fo:
            fo.write(out)
        print("sample", name, len(out))
    files = []
    for b, _, fs in os.walk(B):
        for f in fs:
            p = os.path.join(b, f)
            files.append((p, os.path.relpath(p, B).replace("\\", "/")))
    with zipfile.ZipFile(ZIP_PATH, "w", zipfile.ZIP_DEFLATED) as z:
        for p, rel in sorted(files, key=lambda x: x[1]):
            z.write(p, "amap-lulu-lsposed/" + rel)
    print("ZIP", ZIP_PATH, os.path.getsize(ZIP_PATH), "files", len(files))


if __name__ == "__main__":
    main()
