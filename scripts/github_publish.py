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
DEFAULT_ZIP = "D:/Users/Desktop/高德噜噜_源码_2.0.12-beta.zip"
DEFAULT_APK = "D:/Users/Desktop/高德噜噜2.0.12-beta_增强版.apk"
DEFAULT_REPO = "gaodellulu"
DEFAULT_TAG = "v2.0.12-beta"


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
    if parent_sha:
        try:
            parent = c.get("/repos/%s/%s/git/commits/%s" % (c.owner, repo_name, parent_sha))
            if parent.get("tree", {}).get("sha") == tree["sha"]:
                print("[commit] unchanged (tree equals parent %s), skipped" % parent_sha[:12])
                return
        except GitHubError:
            pass
    commit_payload = {
        "message": "Release %s: 搜索框固定贴底栏、主线程性能修复（巡检签名退避+钩子节流）、我的页订单/噜噜广告预隐藏不闪现、首页工具项独立开关" % version,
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


def ensure_release(c, repo_name, tag, name, body, prerelease=False):
    try:
        rel = c.get("/repos/%s/%s/releases/tags/%s" % (
            c.owner, repo_name, urllib.parse.quote(tag, safe="")))
        print("[release] exists: " + rel["html_url"])
        updated = c.patch("/repos/%s/%s/releases/%d" % (
            c.owner, repo_name, rel["id"]),
            {"name": name, "body": body, "prerelease": bool(prerelease)})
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
            "prerelease": bool(prerelease),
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
    is_beta = "-beta" in version
    description = ("高德噜噜 LSPosed 模块源码（%s 增强版）：固定首页搜索框与空白压缩、首页工具项独立开关、"
                   "我的页订单/噜噜广告预隐藏不闪现与空白收缩、扫街榜首帧不闪现、冷启动不重设语音、"
                   "导航 60fps 帧率解锁、周同学权益解锁、开屏检测更新与 GitHub 更新联动") % version
    repo = ensure_repo(c, args.repo, description)
    branch = args.branch or repo.get("default_branch", "main")
    commit_files(c, args.repo, branch, files, version)
    release_body = (
        "## 高德噜噜 %s 增强版%s\n\n"
        "- 版本号升级至 2.0.12-beta（versionCode 19）；设置页重构为四个标签：**首页 / 净化 / 扩展 / 我的**，"
        "净化页集中首页清理开关，扩展页提供说明与入口，我的页保留赞助 / 交流群 / 公益声明 / 检查更新。\n"
        "- **首页搜索框固定（贴底栏，快捷行保留）+ 空白压缩**（`fix_home_search`，默认开，设置页「固定首页搜索框」）：hook 触摸拦截 `SlidableLayout` 上拦截 `NewQuickServiceView` 的滑动，"
        "反射置 `mDragEnabled=false` 并把 `setPanelState` 的 `COLLAPSED/EXPANDED/DRAGGING` 全部改写为 `ANCHORED` 钉住面板；压缩空白后按底栏顶沿将整个面板下移停靠（`HOME_FIX dock`），搜索框、工具行与「回家/去单位」快捷 chips 全部保留，面板底边与底栏对齐；"
        "`AjxList2#onLayout` 中隐藏工具格空行容器、按内容底边裁剪工具格卡并上移快捷 chips 行，同时裁剪列表/滚动容器/面板背景，"
        "工具区与 chips 之间的大片空白消失，面板在 chips 下回收露出地图；关闭开关自动还原。\n"
        "- **「我的」页首帧不闪现**：订单/收藏/待评价行与噜噜全景广告卡接入 `AjxAbsoluteLayout#onLayout` before 预隐藏，"
        "进入「我的」页首帧前即隐藏并跳过布局，随后 `AjxList2#onLayout` 扫描收缩（`promo list shrunk`），热态重进与稳定态均无闪现。\n"
        "- **性能修复**：onResume 不再 fork 第二条自循环扫描链（改为一次性 `pokeDecorSync`）；decor 巡检按整树结构签名（节点/子计数/可见位）驱动，"
        "签名稳定后深扫描从 2s 后退避到 8s；`AjxAbsoluteLayout#onLayout` 列表重扫、我的页 reflow/shrink 与首页 compact 均按列表 300–400ms 节流；"
        "稳态主线程占用从约 32%% 单核降至约 2%%，首页点击与滚动恢复跟手。\n"
"- **扫街榜首帧不再闪现**：旧方案依赖 `AjxAbsoluteLayout#onDraw` / `draw` / `dispatchDraw`，"
        "宿主对新绑定卡片走 willNotDraw 快路径导致先绘制一帧再隐藏；现改为 hook `AjxAbsoluteLayout#onLayout` before，"
        "按几何（宽 40%%~55%% 屏宽、高 500~45%% 屏高）+ 首页子树判定卡片，命中即 `hideSaojieView` 并 `setResult(null)` 跳过布局，"
        "冷启动连拍确认无闪现，随后列表自动收缩（`saojie list collapsed`）。\n"
        "- **首页工具网格 5 个独立开关**（`entry_switches.json` 新键，默认全开，可分别关闭恢复显示）："
        "`kill_tool_rent` 去租车、`kill_tool_train` 去火车票机票、`kill_tool_scenic` 去景点游玩、"
        "`kill_tool_shop` 去我的店铺、`kill_tool_travel` 去旅游度假；JSON 剪枝（`toolsRecommend`）与视图格（`tool_box_item`）双通道，"
        "关闭任一开关后对应工具格原位恢复（`restoreUnfilteredTools`）。\n"
        "- **「我的」页清理与空白收缩**：新增 `kill_mine_orders` 去订单收藏待评价（隐藏「订单 / 收藏 / 待评价 / 高德运动 / 家人地图」整行）、"
        "`kill_mine_lulu_promo` 去噜噜全景广告（隐藏「水豚噜噜全景地图 首发上线」推荐卡，图片型无文本横幅按可点击容器 + 相邻卡片锚点识别）；"
        "「我的」页列表识别改为特征文本 `isMineList`，不再误伤首页信息流；隐藏卡片后列表高度自动收缩并裁剪白色底板（`shrinkPromoList` / `clipMineContainer`），"
        "消除中部大片空白，关闭「去除空白区域」即恢复原始高度与裁剪。\n"
        "- 保留 2.0.11 全部内容：阿里妈妈开屏拦截（`kill_splash_alimama`）、搜索热词与打车卡清理（`kill_promo_cards`）、"
        "工具网格精简（`kill_tools_grid`）、帧率 EGL 守护（`fps_egl_guard`）、冷启动语音不重设、导航 60 fps 帧率解锁"
        "（导航静止 12.4 → 60.6 fps）、顺风车车主页修复、周同学权益 / 语音 / 领航员、开屏检测更新与 GitHub 更新联动。\n"
        "- 适配高德地图 `17.06.0.2020`；`classes.dex` 保持原版基线 31,544 B，增强类位于 `classes2.dex`（257,616 B，038 头校验）。\n"
        "- 回归基线：89 PASS / 0 FAIL（`FrameRateUnlockTest` 31 checks、`EntryCleanerTest` 42 checks，含工具网格 5 开关、扫街榜清理与固定首页/我的页预隐藏用例）；"
        "真机验证：搜索框+工具行+快捷 chips 全部可见且面板底边与底栏对齐（点击搜索框正常进搜索页）、主线程稳态占用 32%%→约 2%%（剩余为 60fps 地图渲染）、扫街榜冷启动不闪现、「我的」页订单行与噜噜广告卡预隐藏且空白收敛（列表 2670 → 1228，热态连拍无闪现）。\n%s\n"
        "下载 `%s.apk` 安装，或下载 ZIP 获取完整源码与构建脚本；构建依赖与红线见 [README.md](%s)。\n"
    ) % (
        version,
        "（Beta 预发布）" if is_beta else "",
        "- 本版本为 Beta 预发布：已通过回归与真机冒烟验证，如遇异常请在 QQ 群 1105363348 反馈。\n" if is_beta else "",
        version,
        repo["html_url"] + "/blob/" + branch + "/README.md",
    )
    rel = ensure_release(
        c, args.repo, args.tag, "高德噜噜 %s 增强版%s" % (version, " (Beta)" if is_beta else ""),
        release_body, prerelease=is_beta)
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
