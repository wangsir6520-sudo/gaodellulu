#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
高德装扮资源本地化工具（离线侧，运行在 PC）

事实依据（来自 work/smali1_orig/.../AmapSkinHook.smali 与 work/amap_strings.txt）：
  STATE_PATH   = /data/user/0/com.autonavi.minimap/files/.amap_skin_lsp_state.json
  LOG_PATH     = /data/user/0/com.autonavi.minimap/files/.amap_skin_lsp.log
  LAST_PRODUCT = /data/user/0/com.autonavi.minimap/files/.amap_skin_lsp_last_product.json
  CONFIG_NAME  = /data/user/0/com.autonavi.minimap/files/.amap_skin_lsp_config.json
  VOICE_1075_URL = https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/1075/...zip
  资源包约定 = {"url":"https://cache.amap.com/.../<MD5>.zip","md5":"<MD5>","version":170200}

用法：
  python work/localize_assets.py fetch <url> [id]
  python work/localize_assets.py fetch-known
  python work/localize_assets.py mkmanifest      # 生成模块读取的 v2 清单
  python work/localize_assets.py list
  python work/localize_assets.py adb            # 输出解 pin / 推送命令
  python work/localize_assets.py probe          # 从 DEX 索引提取 CDN URL

模块侧：work/java_src/com/dsh/amapskinhook/LocalAssets.java
构建：  bash work/build_local_assets.sh
测试：  python work/test_local_assets.py
"""
import hashlib
import json
import os
import re
import sys
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ROOT, 'local_assets')
MANIFEST = os.path.join(OUT, 'local_assets.json')
AMAP_FILES = '/data/user/0/com.autonavi.minimap/files'
STATE = AMAP_FILES + '/.amap_skin_lsp_state.json'
LOG = AMAP_FILES + '/.amap_skin_lsp.log'
LAST_PRODUCT = AMAP_FILES + '/.amap_skin_lsp_last_product.json'

# 已由反汇编确认、可直接下载的资源 URL
KNOWN = [
    ('voice_1075', 'https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/1075/20261127142804/1075_1795760876631.zip'),
    ('lulu_lane_image', 'https://vassets.amap.com/vasAdmin/value_add/mileageCoin/product/17482d2f351c4ef987d156ce02813e9f.png'),
]


def load_manifest():
    if os.path.isfile(MANIFEST):
        with open(MANIFEST, 'r', encoding='utf-8') as f:
            return json.load(f)
    return {'version': 2, 'assets': [], 'inject': empty_inject()}


VOICE_URLS = {
    "1019": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/1019/20260909094611/1019_1788918356561.zip",
    "1041": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/1041/20261211115451/1041_1796961267103.zip",
    "1056": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/1056/20261218160521/1056_1797581041572.zip",
    "1075": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/1075/20261127142804/1075_1795760876631.zip",
    "1082": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/1082/20261211115637/1082_1796961357991.zip",
    "1093": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/1093/20261217100852/1093_1797473319902.zip",
    "288": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/288/20250327100221/288_1743038831119.zip",
    "289": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/289/20250325213754/289_1742907116518.zip",
    "291": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/291/20250327100819/291_1743038553963.zip",
    "294": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/294/20260227135513/294_1772171597390.zip",
    "347": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/347/20260812170352/347_1786525346280.zip",
    "405": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/405/20250516144427/405_1747372920788.zip",
    "407": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/407/20250516144613/407_1747372573609.zip",
    "486": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/486/20250516150754/486_1747373206869.zip",
    "600": "https://voiceip.amap.com/voiceip/voiceip/publish/amap/V2.1.0/600/20250805140607/600_1754373947692.zip"
}


def empty_inject():
    return {'pending': {}, 'voiceInfoById': {}, 'laneInfoById': {}, 'digitalInfoById': {}}


def mkmanifest():
    """Produce the manifest that LocalAssets.install() reads on the device."""
    m = load_manifest()
    m['version'] = 3
    # One-shot "清 active pin" performed by LocalAssets inside the 高德 process,
    # so no root/su is needed. setdefault keeps a manually bumped token.
    m.setdefault('clear_pin_once', 'fix-20261226-2')
    # Restore the lulu lane-level skin: makeLuluLaneEntry() reads laneInfoById
    # inside a catchall, so nullifying it made injectInventory() stop injecting
    # the 04111111100007739002 / s_lulu lane entry and the 噜噜 option vanished
    # from the 车道级 tab. The forced-default problem is now handled by
    # keepSkin=false + one-shot pin clear, so the injection stays enabled.
    # A manifest may still opt out with "nullify":["laneInfoById"].
    m.pop('nullify', None)
    # Store-entry pages (语音包 / 车标 / 车道级) use combinedChildBySkuId and
    # other shopping_mall shapes that never contain BOTH assetDetails and
    # skuInfo, so forceOwned() returns early and those pages still show 付费.
    # ShopOwned refines the rewriteResponses() OUTPUT (after forceOwned has
    # consumed the raw body), normalising only the keys forceOwned itself uses.
    shop = m.setdefault('shop_owned', {
        'true_keys': ['owned', 'ownedForever', 'checkPassed',
                      'isForeverOwned', 'validityOwned'],
        'false_keys': ['expired', 'isPaid', 'canTryUse', 'isCanReceive'],
        'dump': True,
        'dump_limit': 8,
        'inject_button': True,
        'zero_price': True,
    })
    # "去活动专区获取" is client-generated from needJoin / isViewPaid / the
    # order schema, not from owned. Extend existing manifests in place.
    for k in ('isViewPaid', 'needJoin',
              'isVipMemberExclusiveBuyProduct', 'isVipExclusiveBuyProduct'):
        if k not in shop['false_keys']:
            shop['false_keys'].append(k)
    shop.setdefault('clear_schema', True)
    # Native (non-AJX) channel: 商品详情 / 语音包 / 车标 / 车道级 read the
    # AosResponse body directly. NativeStore installs AFTER hooks on the host
    # response accessor and normalises ONLY display-side fields; it never
    # writes owned/ownedForever, so forceOwned() cannot early-return.
    m.setdefault('shop_native', {
        'enabled': True,
        'voice_info_free': True,
        'zero_price': True,
        'free_flags': True,
        'inject_button': True,
        'clear_schema': True,
        'rights_forever': True,
        'log_limit': 60,
    })
    sn = m.setdefault('shop_native', {})
    sn.setdefault('voice_info_free', True)
    vu = sn.setdefault('voice_urls', {})
    for k, v in VOICE_URLS.items():
        vu.setdefault(k, v)
    inj = m.get('inject') or empty_inject()
    for k in empty_inject():
        inj.setdefault(k, {})
    # Restore the "already purchased" bundle WITHOUT the skin part.
    # isPaidVoiceId / isPaidCarlogoId / pendingHasLaneResource all read pending,
    # so these fields activate the original REWRITE_VOICE_OWNED /
    # ACTIVATED_PAID_LANE / rewriteUsingGetIfNeeded paths. No "skin" key means
    # makeOwnedSkin() returns null, so the home skin stays freely switchable.
    # seedPending() skips an existing sku and maybeReseed() only fires when
    # pending is empty, so this survives startup.
    inj['pending'].setdefault('203008912010', {
        'sku': '203008912010',
        'name': '水豚噜噜',
        'carlogoId': '205601070',
        'voiceId': '1075',
        'lane': {
            'id': '04111111100007739002',
            'resourceID': '04111111100007739002',
            'resourceType': 41,
        },
    })
    # Keep the lane key present so seedPending() takes PATCH16_SEED_PRESENT
    # before LocalAssets nullifies the field at the tail of onPackageReady().
    inj['laneInfoById'].setdefault('04111111100007739002', {
        'vassetsID': '41-04111111100007739002',
        'resourceID': '04111111100007739002',
        'resourceType': 41,
        'name': '水豚噜噜',
        'image': 'https://vassets.amap.com/vasAdmin/value_add/mileageCoin/product/17482d2f351c4ef987d156ce02813e9f.png',
    })
    # Shape justified by AmapSkinHook.smali:976: when voiceId == "1075" and the
    # url is missing, the module fills VOICE_1075_URL itself. Supplying it here
    # makes the asset available without waiting for a server product/detail call.
    for a in m['assets']:
        if a['id'] == 'voice_1075' and '1075' not in inj['voiceInfoById']:
            inj['voiceInfoById']['1075'] = {
                'voiceId': '1075',
                'resourceID': '1075',
                'url': a['url'],
                'md5': a['md5'],
            }
    m['inject'] = inj
    save_manifest(m)
    print('MANIFEST ->', MANIFEST)
    print(json.dumps(m['inject'], ensure_ascii=False, indent=2))
    print()
    print('pending["203008912010"] carries voiceId/carlogoId/lane but NO skin:')
    print('  isPaidVoiceId / isPaidCarlogoId / pendingHasLaneResource -> true,')
    print('  makeOwnedSkin() -> null, so home skin stays freely switchable.')
    print('nullify = off -> lulu lane-level injection restored (车道级 噜噜 present).')
    print('shop_owned =', sorted(m['shop_owned'].keys()),
          '-> store-entry ownership refinement, dump_limit',
          m['shop_owned']['dump_limit'])
    print('clear_pin_once =', m['clear_pin_once'], '-> one-shot pin clear, no root needed.')


def save_manifest(m):
    os.makedirs(OUT, exist_ok=True)
    with open(MANIFEST, 'w', encoding='utf-8') as f:
        json.dump(m, f, ensure_ascii=False, indent=2)


def slug(s):
    return re.sub(r'[^A-Za-z0-9_.-]', '_', s)[:80]


def fetch(url, rid=None):
    os.makedirs(OUT, exist_ok=True)
    rid = rid or slug(url.rsplit('/', 1)[-1]) or 'asset'
    fn = slug(rid) + '.zip'
    path = os.path.join(OUT, fn)
    print('GET', url)
    req = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0 (Linux; Android 13)'})
    with urllib.request.urlopen(req, timeout=60) as r, open(path, 'wb') as o:
        while True:
            b = r.read(1 << 20)
            if not b:
                break
            o.write(b)
    data = open(path, 'rb').read()
    md5 = hashlib.md5(data).hexdigest()
    print('  saved', path, len(data), 'bytes  md5=' + md5)
    entries = []
    if zipfile.is_zipfile(path):
        z = zipfile.ZipFile(path)
        entries = [{'name': n, 'size': z.getinfo(n).file_size} for n in z.namelist()]
        print('  ZIP entries:', len(entries))
        for e in entries[:20]:
            print('    ', e['name'], e['size'])
    else:
        print('  (not a zip; raw file)')
    m = load_manifest()
    m['assets'] = [a for a in m['assets'] if a.get('id') != rid]
    m['assets'].append({
        'id': rid,
        'url': url,
        'file': fn,
        'md5': md5,
        'size': len(data),
        'isZip': zipfile.is_zipfile(path),
        'entries': entries,
    })
    save_manifest(m)
    print('  manifest updated:', MANIFEST)
    return path


def list_assets():
    m = load_manifest()
    if not m['assets']:
        print('empty manifest; run: python work/localize_assets.py fetch <url> <id>')
        return
    for a in m['assets']:
        print('%-24s %10d  md5=%s  zip=%s  file=%s'
              % (a['id'], a['size'], a['md5'], a['isZip'], a['file']))
        print('    url:', a['url'])
    print('\nmanifest:', MANIFEST)


def adb_cmds():
    m = load_manifest()
    print('# ---- 1) 备份并解除 active pin（这是「装原来的也默认噜噜」的根因） ----')
    print('adb shell su -c \'cp %s /sdcard/amap_skin_state_backup.json\'' % STATE)
    print('adb shell su -c \'rm -f %s\'' % STATE)
    print('adb shell su -c \'rm -f %s\'' % LAST_PRODUCT)
    print('adb shell am force-stop com.autonavi.minimap')
    print()
    print('# ---- 2) 只读诊断（先看状态文件内容，再决定是否删除） ----')
    print('adb shell su -c \'cat %s\'' % STATE)
    print('adb shell su -c \'ls -la %s/\'' % AMAP_FILES)
    print('adb shell su -c \'tail -200 %s\'' % LOG)
    print()
    print('# ---- 3) 把已下载的资源包推到高德可读目录 ----')
    print('adb shell mkdir -p /sdcard/local_assets')
    print('adb shell su -c \'mkdir -p %s/local_assets\'' % AMAP_FILES)
    for a in m['assets']:
        src = os.path.join(OUT, a['file']).replace('\\', '/')
        print('adb push "%s" /sdcard/local_assets/%s' % (src, a['file']))
        print('adb shell su -c \'cp /sdcard/local_assets/%s %s/local_assets/%s\'' % (a['file'], AMAP_FILES, a['file']))
    print('adb push "%s" /sdcard/local_assets/local_assets.json' % MANIFEST.replace('\\', '/'))
    print('adb shell su -c \'cp /sdcard/local_assets/local_assets.json %s/local_assets/local_assets.json\'' % AMAP_FILES)
    print('adb shell su -c \'uid=$(stat -c %%U %s); chown $uid:$uid %s/local_assets/*\'' % (AMAP_FILES, AMAP_FILES))
    print()
    print('# 上述 chown 自动取高德 files 目录的真实 uid，无需手填 u0_aXXX')
    print('# 不用 adb 的解 pin 路径：装扮商城选「默认主题 / 恢复默认」，')
    print('# 模块 SKIN_SETUP 收到 id=101 或 default 会执行 DEFAULT_THEME_SELECTED pin cleared。')


def probe():
    p = os.path.join(ROOT, 'amap_strings.txt')
    if not os.path.isfile(p):
        print('missing', p)
        return
    pat = re.compile(r'https?://[^\s"\']+\.(?:zip|png|json|dat)', re.I)
    seen = set()
    print('=== CDN 资源 URL（来自 17.06 全部 dex 的字符串索引） ===')
    with open(p, 'r', encoding='utf-8', errors='replace') as f:
        for line in f:
            for u in pat.findall(line):
                if u in seen:
                    continue
                seen.add(u)
                if any(k in u for k in ('amap.com', 'alicdn', 'alibabausercontent')):
                    print(' ', u)
    print('total', len(seen))
    print('\n=== 模块状态文件常量（来自 AmapSkinHook.smali） ===')
    s = open(os.path.join(ROOT, 'smali1_orig/com/dsh/amapskinhook/AmapSkinHook.smali'), encoding='utf-8').read()
    for m in re.finditer(r'\.field private static final ([A-Z_]+):Ljava/lang/String; = "([^"]+)"', s):
        if 'PATH' in m.group(1) or 'URL' in m.group(1) or 'CLASS' in m.group(1) or 'ID' in m.group(1):
            print('  %-24s %s' % (m.group(1), m.group(2)))


if __name__ == '__main__':
    cmd = sys.argv[1] if len(sys.argv) > 1 else 'list'
    if cmd == 'fetch':
        if len(sys.argv) < 3:
            print(__doc__)
            sys.exit(1)
        fetch(sys.argv[2], sys.argv[3] if len(sys.argv) > 3 else None)
    elif cmd == 'fetch-known':
        for rid, url in KNOWN:
            try:
                fetch(url, rid)
            except Exception as e:
                print('  FAILED', rid, e)
    elif cmd == 'list':
        list_assets()
    elif cmd == 'mkmanifest':
        mkmanifest()
    elif cmd == 'adb':
        adb_cmds()
    elif cmd == 'probe':
        probe()
    else:
        print(__doc__)
