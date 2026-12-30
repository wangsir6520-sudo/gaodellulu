#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
One-shot GitHub publisher for the 高德噜噜 LSPosed source bundle.

Uses only the Python standard library. Performs:
  1. create a public repository (reuses it if it already exists)
  2. commit every file in github_bundle/ in a single Git Data API commit
     (binary-safe, honours README.md as repository description page)
  3. create a GitHub Release for the version tag
  4. attach the source-code ZIP as a downloadable release asset
  5. print repository / release / direct download URLs

Authentication:
  Provide a Fine-grained PAT (Contents: Read/Write, Metadata: Read,
  Administration: Read/Write if the repo does not exist yet) or a Classic PAT
  with the `repo` scope, via GITHUB_TOKEN or --token (never written to disk).

Usage:
  python work/github_publish.py --dry-run
  python work/github_publish.py --token ghp_xxxxxxxx
  GITHUB_TOKEN=ghp_xxxxxxxx python work/github_publish.py
"""

import argparse
import base64
import getpass
import json
import os
import posixpath
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile

API = "https://api.github.com"
UPLOADS = "https://uploads.github.com"
WORK = os.path.dirname(os.path.abspath(__file__))
DEFAULT_BUNDLE = os.path.join(WORK, "github_bundle")
DEFAULT_ZIP = "D:/Users/Desktop/高德噜噜_源码_2.0.11.zip"
DEFAULT_APK = "D:/Users/Desktop/高德噜噜2.0.11_增强版.apk"
DEFAULT_REPO = "gaodellulu"
DEFAULT_TAG = "v2.0.11"


class GitHubError(RuntimeError):
    pass


class Client:
    def __init__(self, token):
        self.token = token
        self.opener = urllib.request.build_opener()
        self.opener.addheaders = [
            ("Accept", "application/vnd.github+json"),
            ("Authorization", "Bearer " + token),
            ("User-Agent", "amap-lulu-publisher/1.0"),
            ("X-GitHub-Api-Version", "2022-11-28"),
        ]

    def request(self, method, url, payload=None, raw=None, content_type=None):
        data = None
        headers = {}
        if raw is not None:
            data = raw
        elif payload is not None:
            data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        if content_type:
            headers["Content-Type"] = content_type
        elif payload is not None:
            headers["Content-Type"] = "application/json; charset=utf-8"
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with self.opener.open(req, timeout=60) as resp:
                text = resp.read().decode("utf-8", errors="replace")
                return json.loads(text) if text.strip() else {}
        except urllib.error.HTTPError as e:
            body = e.read().decode("utf-8", errors="replace")
            raise GitHubError("%s %s -> HTTP %d: %s" % (method, url, e.code, body[:600]))
        except urllib.error.URLError as e:
            raise GitHubError("%s %s -> network error: %s" % (method, url, e.reason))

    def get(self, path):
        return self.request("GET", API + path)

    def post(self, path, payload=None):
        return self.request("POST", API + path, payload=payload)

    def patch(self, path, payload=None):
        return self.request("PATCH", API + path, payload=payload)

    def delete(self, path):
        return self.request("DELETE", API + path)

    def upload(self, url, raw, content_type):
        return self.request("POST", url, raw=raw, content_type=content_type)


def collect_bundle(bundle_dir):
    if not os.path.isdir(bundle_dir):
        raise SystemExit("bundle directory not found: " + bundle_dir)
    files = []
    for root, dirs, names in os.walk(bundle_dir):
        dirs[:] = sorted(d for d in dirs if d not in (".git", "__pycache__"))
        for name in sorted(names):
            if name.endswith((".pyc", ".pyo")):
                continue
            abs_path = os.path.join(root, name)
            rel = os.path.relpath(abs_path, bundle_dir).replace("\\", "/")
            with open(abs_path, "rb") as f:
                content = f.read()
            files.append((rel, content))
    return files


def ensure_zip(zip_path, bundle_dir, files):
    if os.path.isfile(zip_path):
        return zip_path
    parent = os.path.dirname(os.path.abspath(zip_path))
    if parent and not os.path.isdir(parent):
        os.makedirs(parent, exist_ok=True)
    root_name = os.path.basename(bundle_dir.rstrip("/\\"))
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for rel, content in files:
            z.writestr(posixpath.join(root_name, rel), content)
    return zip_path


def ensure_repo(c, repo_name, description):
    try:
        info = c.get("/repos/%s/%s" % (c.owner, repo_name))
        print("[repo] exists: " + info["html_url"])
        return info
    except GitHubError as e:
        if "HTTP 404" not in str(e):
            raise
    payload = {
        "name": repo_name,
        "description": description,
        "private": False,
        "auto_init": True,
        "has_issues": True,
        "has_wiki": False,
    }
    info = c.post("/user/repos", payload)
    print("[repo] created: " + info["html_url"])
    return info


def commit_files(c, repo_name, branch, files, version):
    ref_path = "/repos/%s/%s/git/ref/heads/%s" % (c.owner, repo_name, branch)
    try:
        ref = c.get(ref_path)
        parent_sha = ref["object"]["sha"]
    except GitHubError as e:
        if "HTTP 404" not in str(e):
            raise
        parent_sha = None

    tree_items = []
    for rel, content in files:
        blob = c.post(
            "/repos/%s/%s/git/blobs" % (c.owner, repo_name),
            {"content": base64.b64encode(content).decode("ascii"), "encoding": "base64"},
        )
        tree_items.append({"path": rel, "mode": "100644", "type": "blob", "sha": blob["sha"]})
        print("[blob] %s (%d B)" % (rel, len(content)))

    tree = c.post(
        "/repos/%s/%s/git/trees" % (c.owner, repo_name),
        {"tree": tree_items},
    )
    commit_payload = {
        "message": "Release %s: 版本号升级、冷启动语音不重设、导航 60fps 帧率解锁与顺风车车主页修复" % version,
        "tree": tree["sha"],
    }
    if parent_sha:
        commit_payload["parents"] = [parent_sha]
    commit = c.post("/repos/%s/%s/git/commits" % (c.owner, repo_name), commit_payload)
    if parent_sha:
        c.patch("/repos/%s/%s/git/refs/heads/%s" % (c.owner, repo_name, branch),
                {"sha": commit["sha"], "force": False})
    else:
        c.post(
            "/repos/%s/%s/git/refs" % (c.owner, repo_name),
            {"ref": "refs/heads/" + branch, "sha": commit["sha"]},
        )
    print("[commit] %s (%d files)" % (commit["sha"][:12], len(files)))


def ensure_release(c, repo_name, tag, name, body):
    try:
        rel = c.get("/repos/%s/%s/releases/tags/%s" % (
            c.owner, repo_name, urllib.parse.quote(tag, safe="")))
        print("[release] exists: " + rel["html_url"])
        updated = c.patch("/repos/%s/%s/releases/%d" % (
            c.owner, repo_name, rel["id"]), {"name": name, "body": body})
        print("[release] body/name refreshed")
        return updated
    except GitHubError as e:
        if "HTTP 404" not in str(e):
            raise
    rel = c.post(
        "/repos/%s/%s/releases" % (c.owner, repo_name),
        {
            "tag_name": tag,
            "name": name,
            "body": body,
            "draft": False,
            "prerelease": False,
            "generate_release_notes": False,
        },
    )
    print("[release] created: " + rel["html_url"])
    return rel


def upload_asset(c, repo_name, rel, zip_path, tag):
    # GitHub strips non-ASCII characters from release asset names in download URLs.
    asset_name = "amap-lulu-source-" + tag.lstrip("v") + ".zip"
    stale_names = {asset_name, "_._" + tag.lstrip("v") + ".zip"}
    for old in rel.get("assets", []):
        if old.get("name") in stale_names or not old.get("name", "").isascii():
            c.delete("/repos/%s/%s/releases/assets/%d" % (c.owner, repo_name, old["id"]))
            print("[asset] removed stale " + old.get("name", ""))
    with open(zip_path, "rb") as f:
        raw = f.read()
    url = "%s/repos/%s/%s/releases/%d/assets?name=%s" % (
        UPLOADS, c.owner, repo_name, rel["id"], urllib.parse.quote(asset_name))
    asset = c.upload(url, raw, "application/zip")
    print("[asset] uploaded %s (%d B)" % (asset_name, len(raw)))
    return asset


def upload_apk_asset(c, repo_name, rel, apk_path, tag):
    if not apk_path or not os.path.isfile(apk_path):
        return None
    asset_name = tag.lstrip("v") + ".apk"
    for old in rel.get("assets", []):
        if old.get("name") == asset_name:
            c.delete("/repos/%s/%s/releases/assets/%d" % (c.owner, repo_name, old["id"]))
            print("[apk] removed stale " + asset_name)
    with open(apk_path, "rb") as f:
        raw = f.read()
    url = "%s/repos/%s/%s/releases/%d/assets?name=%s" % (
        UPLOADS, c.owner, repo_name, rel["id"], urllib.parse.quote(asset_name))
    asset = c.upload(url, raw, "application/vnd.android.package-archive")
    print("[apk] uploaded %s (%d B)" % (asset_name, len(raw)))
    return asset


def main():
    ap = argparse.ArgumentParser(description="Publish 高德噜噜 source to GitHub")
    ap.add_argument("--token", default=os.environ.get("GITHUB_TOKEN", ""),
                    help="GitHub PAT (or set GITHUB_TOKEN)")
    ap.add_argument("--repo", default=DEFAULT_REPO)
    ap.add_argument("--tag", default=DEFAULT_TAG)
    ap.add_argument("--bundle", default=DEFAULT_BUNDLE)
    ap.add_argument("--zip", default=DEFAULT_ZIP)
    ap.add_argument("--apk", default=DEFAULT_APK)
    ap.add_argument("--branch", default="")
    ap.add_argument("--dry-run", action="store_true",
                    help="Validate local inputs only; make no network changes")
    args = ap.parse_args()

    files = collect_bundle(args.bundle)
    if not files:
        raise SystemExit("no files in " + args.bundle)
    zip_path = ensure_zip(args.zip, args.bundle, files)
    readme = next((content.decode("utf-8", errors="replace")
                   for rel, content in files if rel == "README.md"), "")
    if not readme:
        raise SystemExit("README.md missing in bundle")

    print("[local] files=%d bundle_bytes=%d zip=%s (%d B)" % (
        len(files), sum(len(c) for _, c in files), zip_path, os.path.getsize(zip_path)))
    if args.dry_run:
        print("[dry-run] OK, no GitHub API calls made")
        return 0

    token = args.token.strip() or getpass.getpass("GitHub PAT: ").strip()
    if not token:
        raise SystemExit("token is required")

    c = Client(token)
    me = c.get("/user")
    c.owner = me["login"]
    print("[auth] " + c.owner)

    version = args.tag.lstrip("v")
    description = ("高德噜噜 LSPosed 模块源码（%s 增强版）：冷启动不重设语音、导航 60fps 帧率解锁、"
                   "周同学权益解锁、首页入口清理、开屏检测更新与 GitHub 更新联动") % version
    repo = ensure_repo(c, args.repo, description)
    branch = args.branch or repo.get("default_branch", "main")
    commit_files(c, args.repo, branch, files, version)
    release_body = (
        "## 高德噜噜 %s 增强版\n\n"
        "- 版本号升级至 2.0.11（versionCode 18），2.0.10 及更早版本用户可在高德开屏检测或设置页「检查更新」收到新版本提示。\n"
        "- 新增三个独立开关（默认均与开屏开关一致为开，可在设置页分别关闭）："
        "`kill_splash_alimama` 拦截阿里妈妈开屏（`AlimamaRequestHolder#sendSplashScreen` + `ModuleRequest.fetch` 兜底）；"
        "`kill_promo_cards` 把搜索热词替换为默认提示并阻断预置词请求、移除 `cardList` / `mapBizList` 中的打车推广卡；"
        "`kill_tools_grid` 精简首页工具网格（更多工具 / 高德扫街 / 秒送 / 订酒店 / 高德出行节），保留驾车、公交、顺风车等入口（JSON `toolsRecommend` + 视图 `tool_box_item` 双通道）。\n"
        "- 正式融合「帧率 EGL 守护」（设置页独立开关 `fps_egl_guard`，默认开，可单独关闭；清单 `frame_rate.egl_guard`）："
        "导航态 `GLMapEngine#getAdviseFPS` 返回目标帧率、`OnEGLAutoDropFrame` 拦截宿主自动掉帧、`OnEGLRenderFrame` 在非主线程按 1/60s 周期节流；"
        "按精确参数签名过滤，与既有「导航帧率解锁」（29 条 hook + 保帧线程）叠加，非导航或开关关闭时不生效。\n"
        "- 冷启动不再每次重设语音：`VoiceIpEngine.init` 的 `current_voice_ipId` 已是 pin 时直接放行"
        "（`VOICE_INIT_PIN_NATURAL`）；宿主缓存仍为 123 但 pin 已生效时改写 init JSON 为 pin id + 版本"
        "（`VOICE_INIT_PIN`），并定时把 `NaviTtsUsingVoiceJsonData` 缓存对齐 pin（`VOICE_CACHE_PIN`）；"
        "`applyPinnedVoice` 此时跳过 `downloadAndSetVoiceIP`（`VOICE_PIN_APPLY_SKIP`）。实测连续 4 次冷启动 0 次重放。\n"
        "- 导航掉帧修复：`FrameRateUnlock` 29 条 hook（`GLMapEngine` 公开 setter + 6 个 native `nativeSet*Fps`、"
        "`AMapController`、`VMapSceneWrapper`、`MapViewImpl/NewMapViewImpl#setNormalRenderFps`、AJX、"
        "`Surface#setFrameRate`），`min_fps` 60；导航态后台线程 300ms `resetRenderTimeInTouch` + 16ms "
        "`requestMapRender/requestRender` 保帧。实测导航静止 12.4 → 60.6 fps、拖动地图 ~60 fps；非导航态自动停止，"
        "设置页「导航帧率解锁」开关可一键回退。\n"
        "- 导航开始时语音不回退小高老师（`VOICE_INFO_REDIRECT` / `VOICE_KEEP_PIN_AUTO123`）；导航车标按 `active.logo` 对齐"
        "（`USING_SIMPLE_CARLOGO`）；首页扫街榜 / 天气卡 / 探索 tab 清理防复发；周同学语音、皮肤、车标与领航员保持。\n"
        "- 修复顺风车车主页打不开（一直转圈）：`kill_ops_feed` 的 `/ws/valueadded/` 规则误伤顺风车 "
        "`private_car` 接口并吞掉 AJX `onSuccess` 回调；`AdBlock.hitUrl` 现对包含 `private_car` 的 URL 直接放行，"
        "首页顺风车入口的乘客/车主/车主服务/车主奖励四个标签与「立即成为车主」页均可正常加载。\n"
        "- 高德开屏静默检查更新与设置页 GitHub 更新联动；公益免费声明、酷安主页、开屏加固、LSPosed 设置入口保持。\n"
        "- 适配高德地图 `17.06.0.2020`；`classes.dex` 保持原版基线 31,544 B，增强类位于 `classes2.dex`（216,184 B，038 头校验）。\n"
        "- 回归基线：88 PASS / 0 FAIL（`FrameRateUnlockTest` 31 checks、`EntryCleanerTest` 38 checks：三开关默认开、打车卡/工具网格限定容器清理、非目标数据不动）。\n\n"
        "下载 `%s.apk` 安装，或下载 ZIP 获取完整源码与构建脚本；构建依赖与红线见 [README.md](%s)。\n"
    ) % (version, version, repo["html_url"] + "/blob/" + branch + "/README.md")
    rel = ensure_release(
        c, args.repo, args.tag, "高德噜噜 %s 增强版" % version, release_body)
    asset = upload_asset(c, args.repo, rel, zip_path, args.tag)
    apk_asset = upload_apk_asset(c, args.repo, rel, args.apk, args.tag)

    print("\n=== DONE ===")
    print("Repository : " + repo["html_url"])
    print("README     : " + repo["html_url"] + "/blob/" + branch + "/README.md")
    print("Release    : " + rel["html_url"])
    print("Download   : " + asset["browser_download_url"])
    if apk_asset:
        print("APK        : " + apk_asset["browser_download_url"])
    print("Clone      : " + repo["clone_url"])
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except GitHubError as e:
        print("ERROR: " + str(e), file=sys.stderr)
        if "HTTP 403" in str(e):
            print("提示：PAT 权限不足。Classic PAT 勾选 repo；Fine-grained PAT 需 Contents/元数据/Administration 写权限。",
                  file=sys.stderr)
        sys.exit(1)
