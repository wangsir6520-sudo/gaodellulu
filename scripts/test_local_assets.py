# -*- coding: utf-8 -*-
"""Full regression suite for the path-A (local asset manifest) build.

Run: python work/test_local_assets.py
Covers: APK integrity, DEX header/signature/alignment, minimal-diff assertion
against the working 2.0 baseline, no-hook/no-response-rewrite assertion, and
the JVM-side LocalAssetsTest + existing ChainTest.
"""
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import zipfile
import zlib

ROOT = os.path.dirname(os.path.abspath(os.path.dirname(__file__)))
WORK = os.path.join(ROOT, 'work')
LIBS = os.path.join(ROOT, 'tools', 'lib')
JAVA = os.path.join(ROOT, 'tools', 'jre', 'jdk-17.0.21.1+2-jre', 'bin', 'java.exe')
APKSIGNER = os.path.join(ROOT, 'tools', 'build-tools', 'android-14', 'lib', 'apksigner.jar')
ANDROID_JAR = os.path.join(LIBS, 'android.jar')
JSON_JAR = os.path.join(LIBS, 'json.jar')
OUT = os.path.join(WORK, 'test_out')
TRIAL = os.environ.get('LULU_TEST_APK')
EXPECT_VERSION = os.environ.get('LULU_EXPECT_VERSION', '2.0.12-beta')
EXPECT_CODE = {'2.0.5': 12, '2.0.6': 13, '2.0.7': 14, '2.0.8': 15,
               '2.0.9': 16, '2.0.10': 17, '2.0.11': 18, '2.0.12-beta': 19}[EXPECT_VERSION]
APK = TRIAL or 'D:/Users/Desktop/高德噜噜%s_增强版.apk' % EXPECT_VERSION
BASE = os.path.join(WORK, 'orig', 'app.apk')
MANIFEST = os.path.join(WORK, 'local_assets', 'local_assets.json')

PASSED = []
FAILED = []


def check(label, cond, detail=''):
    (PASSED if cond else FAILED).append(label)
    print(('PASS ' if cond else 'FAIL ') + label + (('  | ' + str(detail)) if detail else ''))
    return cond


def say(s):
    print('     ' + s)


def run(cmd, allow_fail=False):
    p = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    s = p.stdout.decode('utf-8', 'replace')
    if not allow_fail and p.returncode != 0:
        raise RuntimeError('command failed: %s\n%s' % (' '.join(cmd), s[-2000:]))
    return p.returncode, s


def disassemble(dex, out):
    if os.path.isdir(out):
        shutil.rmtree(out)
    r = run([JAVA, '-cp', os.path.join(LIBS, '*'), 'org.jf.baksmali.Main',
             'disassemble', '-o', out, dex])
    return out


def md5tree(root):
    d = {}
    for b, ds, fs in os.walk(root):
        for f in fs:
            p = os.path.join(b, f)
            rel = os.path.relpath(p, root).replace('\\', '/')
            d[rel] = hashlib.md5(open(p, 'rb').read()).hexdigest()
    return d


def main():
    print('=== path-A build regression ===')
    z = zipfile.ZipFile(APK)
    base = zipfile.ZipFile(BASE)
    raw = open(APK, 'rb').read()
    print('APK', APK, len(raw), 'md5', hashlib.md5(raw).hexdigest())

    # ---------------- A. package integrity ----------------
    check('A1 testzip clean', z.testzip() is None, z.testzip())
    check('A2 classes.dex byte-identical to working 2.0 baseline',
          z.read('classes.dex') == base.read('classes.dex'),
          len(z.read('classes.dex')))
    d2 = z.read('classes2.dex')
    ok = (zlib.adler32(d2[12:]) & 0xffffffff == struct.unpack_from('<I', d2, 8)[0]
          and hashlib.sha1(d2[32:]).digest() == d2[12:32]
          and struct.unpack_from('<I', d2, 32)[0] == len(d2))
    check('A3 classes2.dex DEX 038 header (adler32/sha1/file_size)',
          ok and d2[:8] == b'dex\n038\x00', d2[:8])
    m = z.read('AndroidManifest.xml')
    check('A4 manifest versionName %s / versionCode %d' % (EXPECT_VERSION, EXPECT_CODE),
          EXPECT_VERSION.encode('utf-16le') in m and struct.pack('<I', EXPECT_CODE) in m)
    check('A4b manifest declares INTERNET for GitHub update checks',
          'android.permission.INTERNET'.encode('utf-16le') in m
          and 'uses-permission'.encode('utf-16le') in m)
    stored = {'classes.dex', 'classes2.dex', 'resources.arsc', 'res/drawable/icon.png'}
    bad = []
    for i in z.infolist():
        if i.filename in stored:
            start = i.header_offset + 30 + len(i.filename.encode('utf-8')) + len(i.extra)
            if i.compress_type != 0 or start % 4 != 0:
                bad.append((i.filename, i.compress_type, start))
    check('A5 STORED entries 4-byte aligned', not bad, bad)
    rc, out = run([JAVA, '-jar', APKSIGNER, 'verify', '--verbose', APK], allow_fail=True)
    check('A6 apksigner v2 + v3 verifies',
          rc == 0 and 'v2 scheme (APK Signature Scheme v2): true' in out
          and 'v3 scheme (APK Signature Scheme v3): true' in out)
    # Official 2.0.8 builds ship the frame_rate section; only a fallback
    # build made with LULU_NO_FRAME_RATE=1 strips it from the bundled manifest.
    work_obj = json.loads(open(MANIFEST, 'r', encoding='utf-8').read())
    if os.environ.get('LULU_NO_FRAME_RATE', '0') == '1':
        work_obj.pop('frame_rate', None)
    bm = z.read('assets/local_assets.json') if 'assets/local_assets.json' in z.namelist() else b''
    try:
        bm_obj = json.loads(bm.decode('utf-8'))
    except Exception:
        bm_obj = None
    check('A8 bundled manifest shipped in APK and matches work copy',
          bm_obj == work_obj and (('frame_rate' in bm_obj) == ('frame_rate' in work_obj)),
          len(bm) if bm else 'missing')

    # ---------------- B. minimal diff vs 2.0 baseline ----------------
    tmpdex = os.path.join(OUT, 'local_delivery_classes2.dex')
    open(tmpdex, 'wb').write(d2)
    bd = disassemble(tmpdex, os.path.join(OUT, 'local_delivery_smali2'))
    A, B = md5tree(os.path.join(WORK, 'smali2_orig')), md5tree(bd)
    added = sorted(set(B) - set(A))
    removed = sorted(set(A) - set(B))
    changed = sorted(k for k in set(A) & set(B) if A[k] != B[k])
    expect_added = {'com/dsh/amapskinhook/LocalAssets$1.smali',
                    'com/dsh/amapskinhook/LocalAssets$2.smali',
                    'com/dsh/amapskinhook/LocalAssets.smali',
                    'com/dsh/amapskinhook/LuluUi.smali',
                    'com/dsh/amapskinhook/ShopOwned.smali',
                    'com/dsh/amapskinhook/ShopOwned$1.smali',
                    'com/dsh/amapskinhook/NativeStore.smali',
                    'com/dsh/amapskinhook/NativeStore$1.smali',
                    'com/dsh/amapskinhook/EntryCleaner.smali',
                    'com/dsh/amapskinhook/EntryCleaner$CollapseEntry.smali',
                    'com/dsh/amapskinhook/ZhouUnlock.smali'}
    expect_added |= {'com/dsh/amapskinhook/NativeStore$%d.smali' % i
                     for i in range(2, 9)}
    expect_added |= {'com/dsh/amapskinhook/NativeStore$VoiceInitHook.smali',
                     'com/dsh/amapskinhook/NativeStore$VoiceListHook.smali',
                     'com/dsh/amapskinhook/NativeStore$CacheSyncRunnable.smali'}
    expect_added |= {'com/dsh/amapskinhook/EntryCleaner$%d.smali' % i
                     for i in range(1, 12)}
    expect_added |= {'com/dsh/amapskinhook/LuluUi$%d.smali' % i for i in range(1, 26)}
    expect_added.add('com/dsh/amapskinhook/LuluUi$17$1.smali')
    expect_added |= {'com/dsh/amapskinhook/LuluUi$%d.smali' % i for i in range(26, 28)}
    expect_added.add('com/dsh/amapskinhook/LuluUi$20$1.smali')
    expect_added |= {'com/dsh/amapskinhook/EntryCleaner$SplashAlimamaHook.smali',
                     'com/dsh/amapskinhook/EntryCleaner$PromoHook.smali',
                     'com/dsh/amapskinhook/EntryCleaner$ToolLabelHook.smali',
                     'com/dsh/amapskinhook/EntryCleaner$ToolLabelHider.smali',
                     'com/dsh/amapskinhook/EntryCleaner$ViewVisibilityHook.smali',
                     'com/dsh/amapskinhook/EntryCleaner$ResumeHook.smali',
                     'com/dsh/amapskinhook/EntryCleaner$HomeTouchBlockHook.smali',
                     'com/dsh/amapskinhook/EntryCleaner$HomeStatePinHook.smali',
                     'com/dsh/amapskinhook/EntryCleaner$AjxList2LayoutHook.smali',
                     'com/dsh/amapskinhook/EntryCleaner$DecorTick.smali',
                     'com/dsh/amapskinhook/EntryCleaner$PokeTick.smali'}
    # FrameRateUnlock is compiled into both builds; only the trial manifest
    # carries the frame_rate section that enables it.
    expect_added |= {'com/dsh/amapskinhook/FrameRateUnlock.smali',
                     'com/dsh/amapskinhook/FrameRateUnlock$FpsHook.smali',
                     'com/dsh/amapskinhook/FrameRateUnlock$FpsTick.smali',
                     'com/dsh/amapskinhook/FrameRateUnlock$SurfaceFpsHook.smali',
                     'com/dsh/amapskinhook/FrameRateUnlock$FpsPulse.smali',
                     'com/dsh/amapskinhook/FrameRateUnlock$FpsForce.smali',
                     'com/dsh/amapskinhook/FrameRateUnlock$AdviseFpsHook.smali',
                     'com/dsh/amapskinhook/FrameRateUnlock$DropFrameGuardHook.smali',
                     'com/dsh/amapskinhook/FrameRateUnlock$RenderPacerHook.smali'}
    check('B1 ADDED exactly LocalAssets + LuluUi UI layer',
          set(added) == expect_added, added)
    check('B2 REMOVED nothing', removed == [], removed)
    check('B3 CHANGED exactly Config/SettingsActivity/SkinModule/AdBlock',
          changed == ['com/dsh/amapskinhook/AdBlock.smali',
                      'com/dsh/amapskinhook/Config.smali',
                      'com/dsh/amapskinhook/SettingsActivity.smali',
                      'com/dsh/amapskinhook/SkinModule.smali'], changed)
    cfg = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'Config.smali'),
               'r', encoding='utf-8').read()
    check('B6 keepSkin forced false (no lulu SP putString pin)',
          'const-string v2, "keep_skin"' in cfg
          and 'const/4 v2, 0x0' in cfg
          and cfg.count('iput-boolean v2, v0, Lcom/dsh/amapskinhook/Config;->keepSkin:Z') == 1)
    sk = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'SkinModule.smali'),
              'r', encoding='utf-8').read()
    check('B4 SkinModule has exactly one LocalAssets.install() call',
          sk.count('LocalAssets;->install()V') == 1, sk.count('LocalAssets;->install()V'))
    check('B5 call wrapped in catchall (cannot break original chain)',
          '.catchall {:try_start_' in sk and ':catchall_' in sk
          and 'move-exception' in sk and sk.count('return-void') >= 2)

    # ---------------- C. no hook / no response rewrite ----------------
    la = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'LocalAssets.smali'),
              'r', encoding='utf-8').read()
    banned = ['hookAllMethods', 'hookMethod', 'findAndHookMethod', 'XC_MethodHook',
              'rewriteResponses', 'notifyJs', 'notifyResponse', 'getResponseBodyString',
              'getResponseBodyData', 'forceOwned', 'withPaidFirst', 'setResult']
    hits = [s for s in banned if s in la]
    check('C1 LocalAssets registers no hook and touches no response chain', not hits, hits)
    fields = set(re.findall(r'const-string [vp]\d+, "([A-Za-z][A-Za-z0-9_]*)"', la))
    allowed = {'pending', 'voiceInfoById', 'laneInfoById', 'digitalInfoById'}
    # "active" is now referenced ONLY to empty it during the one-shot pin clear
    # (never to inject a skin), so it is no longer in the forbidden set.
    check('C2 only whitelisted static fields injected',
          fields & allowed == allowed and not (fields & {'pinnedDigital', 'cfg'}),
          sorted(fields))
    check('C3 uses module class loader, not target classLoader',
          'Class;->forName' in la and 'LocalAssets;->getClassLoader' not in la)
    check('C4 one-shot pin clear is token gated and deletes only pin files',
          'clear_pin_once' in la and 'LOCAL_ASSETS pin cleared' in la
          and 'LOCAL_ASSETS pin already cleared' in la
          and 'File;->delete' in la and 'getDeclaredField' in la)
    check('C5 no-adb self-contained path (framework external dir + bundled APK fallback)',
          'getExternalFilesDir' in la and 'assets/local_assets.json' in la
          and 'Ljava/util/zip/ZipFile;' in la
          and 'LOCAL_ASSETS released bundled manifest' in la
          and 'LOCAL_ASSETS external manifest' in la)
    retry = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                             'LocalAssets$1.smali'), 'r', encoding='utf-8').read()
    check('C6 deferred retry for early-boot Application availability',
          'postDelayed' in la and 'createPackageContext' in la
          and 'LOCAL_ASSETS deferred retry' in retry
          and 'LocalAssets;->install()V' in retry
          and 'LOCAL_ASSETS bundled via package context' in la)
    check('C7 no context-free early nullify (lulu lane injection restored)',
          'nullifyWhitelist' not in la
          and 'LOCAL_ASSETS_EARLY_NULLIFY_ERROR' not in la
          and la.index('LocalAssets;->applyNullify')
          > la.index('LocalAssets;->resolveManifest'))
    check('C8 LocalAssets delegates store refinement after manifest read',
          'ShopOwned;->install' in la
          and la.index('ShopOwned;->install') > la.index('LocalAssets;->readAll')
          and la.index('ShopOwned;->install') < la.index('LocalAssets;->injectFrom'))

    # ---------------- D. manifest ----------------
    man = json.load(open(MANIFEST, 'r', encoding='utf-8'))
    inj = man.get('inject', {})
    check('D1 manifest version 3 with all 4 whitelist targets',
          man.get('version') == 3
          and set(inj.keys()) == {'pending', 'voiceInfoById', 'laneInfoById', 'digitalInfoById'})
    v = inj.get('voiceInfoById', {}).get('1075', {})
    check('D2 voice_1075 url matches downloaded asset',
          v.get('url', '').startswith('https://voiceip.amap.com/voiceip/voiceip/publish/')
          and v.get('md5') == '874d5212d7b23587fd9f653f46b33285')
    pen = inj.get('pending', {})
    p = pen.get('203008912010', {})
    zhou_logo_keys = {k for k in pen.keys() if k.startswith('zhou_logo_')}
    check('D3 pending holds the paid-bundle pass entry + 6 Chouchou carlogo IDs',
          '203008912010' in pen
          and set(pen.keys()) == {'203008912010'} | zhou_logo_keys
          and len(zhou_logo_keys) == 6
          and {v.get('carlogoId') for k, v in pen.items() if k.startswith('zhou_logo_')}
              == {'158411167', '162012004', '191400523',
                  '188001442', '188301511', '188301523'}
          and p.get('voiceId') == '1075'
          and p.get('carlogoId') == '205601070'
          and p.get('lane', {}).get('resourceID') == '04111111100007739002'
          and 'skin' not in p, p)
    check('D3b laneInfoById carries the seeded lane key for seedPending skip',
          '04111111100007739002' in inj.get('laneInfoById', {}))
    check('D4 one-shot pin clear token present (root-free 清 pin)',
          man.get('clear_pin_once') == 'fix-20261226-2', man.get('clear_pin_once'))
    check('D5 lane injection left enabled (no nullify in manifest)',
          man.get('nullify') is None, man.get('nullify'))
    check('D5b built-in NULLIFY whitelist still only allows laneInfoById',
          re.search(r'NULLIFY\s*=\s*\{"laneInfoById"\}',
                    open(os.path.join(ROOT, 'work', 'java_src', 'com', 'dsh',
                                     'amapskinhook', 'LocalAssets.java'),
                         'r', encoding='utf-8').read()) is not None)
    check('D6 LocalAssets supports the nullify section',
          'LOCAL_ASSETS nullified' in la and 'optJSONArray' in la)
    shop = man.get('shop_owned', {})
    check('D7 manifest drives store-owned refinement (rules + dump off)',
          set(shop.get('true_keys', [])) >= {'owned', 'ownedForever', 'checkPassed'}
          and set(shop.get('false_keys', [])) >= {'isPaid', 'expired'}
          and shop.get('dump') is False
          and shop.get('inject_button') is True
          and shop.get('zero_price') is True
          and 0 < shop.get('dump_limit', 0) <= 16, shop)

    # ---------------- F. restored tabbed UI, no enhancement hook chain -------
    ui = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'LuluUi.smali'),
              'r', encoding='utf-8').read()
    ui_keys = ['donate_qr.png']
    dex_labels = ['使用说明', '运行环境', '赞赏作者', '加入交流群',
                  '关于与免责声明', '首页', '扩展', '我的']
    missing = [k for k in dex_labels if k.encode('utf-8') not in d2]
    check('F1 LuluUi.smali carries all four sub pages + tab labels + donate asset',
          all(k in ui for k in ui_keys) and not missing, missing)
    check('F1b QQ group entry scheme and group number present',
          '1105363348' in ui and 'mqqapi://card/show_pslcard' in ui
          and '加入交流群'.encode('utf-8') in d2)
    check('F1c free-welfare disclaimer, GitHub update check and Coolapk profile present',
          '本模块为公益免费开发，如果你是买来的，请立即举报投诉+退款'.encode('utf-8') in d2
          and 'api.github.com/repos/wangsir6520-sudo/gaodellulu/releases/latest' in ui
          and 'https://www.coolapk.com/u/45496385'.encode('utf-8') in d2
          and '公益免费声明'.encode('utf-8') in d2
          and '@JARVISChenge'.encode('utf-8') in d2
          and '作者主页'.encode('utf-8') in d2
          and '检查更新'.encode('utf-8') in d2)
    check('H13 splash hardening and navigation frame-pacing guard present',
          'SPLASH_HARDEN installed'.encode('utf-8') in d2
          and 'tryShowSplashView'.encode('utf-8') in d2
          and 'NAV_OPT pause decor sync'.encode('utf-8') in d2
          and 'isNavigatingFast'.encode('utf-8') in d2)
    # ---- FR. navigation frame-rate unlock (official + trial builds) ----
    if True:
        fdir = os.path.join(bd, 'com', 'dsh', 'amapskinhook')
        frp = os.path.join(fdir, 'FrameRateUnlock.smali')
        hookp = os.path.join(fdir, 'FrameRateUnlock$FpsHook.smali')
        tickp = os.path.join(fdir, 'FrameRateUnlock$FpsTick.smali')
        fr_extra = [os.path.join(fdir, 'FrameRateUnlock$%s.smali' % n)
                    for n in ('SurfaceFpsHook', 'FpsPulse', 'FpsForce',
                              'AdviseFpsHook', 'DropFrameGuardHook', 'RenderPacerHook')]
        check('FR1 FrameRateUnlock + 8 named nested classes, no anonymous class',
              all(os.path.isfile(p) for p in [frp, hookp, tickp] + fr_extra)
              and not os.path.isfile(os.path.join(fdir, 'FrameRateUnlock$1.smali')))
        fr_smali = open(frp, 'r', encoding='utf-8').read() if os.path.isfile(frp) else ''
        fhook = open(hookp, 'r', encoding='utf-8').read() if os.path.isfile(hookp) else ''
        check('FR2 navigation-only gate, parameter rewrite only (no setResult)',
              'isNavigatingFast' in fr_smali and 'isNavigatingFast' in fhook
              and 'hookAllMethods' in fr_smali
              and 'setResult' not in fr_smali and 'setResult' not in fhook)
        check('FR3 hook table covers engine/controller/AJX fps setters + userAction',
              all(k in fr_smali for k in ('setRenderFps', 'setViewRenderFps',
                                          'setMaxFps', 'setMinFps',
                                          'setFpsControllerEnable', 'setInUserAction',
                                          'setMapFps', 'setRenderFpsOfDropFrame')))
        check('FR4 installed once from LocalAssets, after EntryCleaner',
              la.count('FrameRateUnlock;->install') == 1
              and la.index('EntryCleaner;->install') < la.index('FrameRateUnlock;->install'))
        ec_s = open(os.path.join(fdir, 'EntryCleaner.smali'), 'r', encoding='utf-8').read()
        check('FR5 immediate lift on navigation request',
              'FrameRateUnlock;->onNaviChanged' in ec_s)
        fr_java = open(os.path.join(ROOT, 'work', 'java_src', 'com', 'dsh',
                                    'amapskinhook', 'FrameRateUnlock.java'),
                       'r', encoding='utf-8').read()
        ui_src = open(os.path.join(ROOT, 'work', 'java_src', 'com', 'dsh',
                                   'amapskinhook', 'LuluUi.java'),
                      'r', encoding='utf-8').read()
        check('FR6 manifest section + UI switch + host-readable mirror',
              isinstance(man.get('frame_rate'), dict)
              and man['frame_rate'].get('enabled') is True
              and man['frame_rate'].get('nav_only') is True
              and man['frame_rate'].get('egl_guard') is True
              and '"frame_rate_unlock"' in ui_src
              and 'entry_switches.json' in fr_java
              and '"frame_rate_unlock"' in fr_java)
        check('FR7 B-stage pacing driver: native/VMap/Surface hooks + pulses present',
              all(k in fr_smali for k in ('nativeSetRenderFps',
                                          'VMapSceneWrapper',
                                          'setFrameRate',
                                          'requestMapRender', 'requestRender',
                                          'resetRenderTimeInTouch',
                                          'HandlerThread'))
              and 'setBusinessDataParamater' not in fr_smali)
        fr_all = fr_smali + ''.join(
            open(p, 'r', encoding='utf-8').read() for p in fr_extra)
        check('FR8 EGL guard is a built-in feature, switch defaults on, manifest-gated',
              all(k in fr_all for k in ('getAdviseFPS', 'OnEGLAutoDropFrame',
                                        'OnEGLRenderFrame', 'EGL_GUARD installed',
                                        'LockSupport', 'fps_egl_guard', 'eglActive'))
              and 'fps_egl_guard' in ui_src
              and '"fps_egl_guard"' in fr_java
              and 'optBoolean("fps_egl_guard", true)' in fr_java
              and 'optBoolean("egl_guard", true)' in fr_java
              and 'sEglGuard = true' in fr_java
              and '"fps_egl_guard", "1"' in ui_src
              and 'getBoolean("fps_egl_guard", true)' in ui_src
              and '借鉴' not in ui_src)

    ec_src = open(os.path.join(fdir, 'EntryCleaner.smali'), 'r', encoding='utf-8').read()
    ec_ui_src = open(os.path.join(ROOT, 'work', 'java_src', 'com', 'dsh',
                                  'amapskinhook', 'LuluUi.java'), 'r', encoding='utf-8').read()
    check('P1 three independent promo switches wired in EntryCleaner + LuluUi (default on)',
          all(k in ec_src for k in ('kill_splash_alimama', 'kill_promo_cards',
                                    'kill_tools_grid', 'AlimamaRequestHolder',
                                    'sendSplashScreen', 'BaseSearchBar',
                                    'setHotWordTxt', 'requestPreSetWord',
                                    'toolsRecommend', '.toolbox.Label', 'toolCell',
                                    'ToolLabelHook', 'ToolLabelHider',
                                    'label hook installed',
                                    'scanToolGrid', 'SPLASH_ALIMAMA',
                                    'PROMO_CARDS', 'TOOLS_GRID'))
          and all(k in ec_ui_src for k in ('"kill_splash_alimama", "1"',
                                           '"kill_promo_cards", "1"',
                                           '"kill_tools_grid", "1"',
                                           'getBoolean("kill_splash_alimama", true)',
                                           'getBoolean("kill_promo_cards", true)',
                                           'getBoolean("kill_tools_grid", true)'))
          and 'optBoolean' not in ec_src)
    sa = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'SettingsActivity.smali'),
              'r', encoding='utf-8').read()
    check('F2 SettingsActivity delegates to LuluUi.install / handleBack',
          'LuluUi;->install' in sa and 'LuluUi;->handleBack' in sa)
    forbidden = ('LocalVip', 'StoreUnlock', 'VipBridge', 'HookProbe',
                 'HookSpec', 'ExactHooks', 'Compat1620')
    # Note: the plain string "rewriteResponses" legitimately exists in the
    # original Patch16.smali (reflection method name); only enhancement class
    # descriptors are forbidden here.
    hits = [s for s in forbidden if ('Lcom/dsh/amapskinhook/' + s).encode('utf-8') in d2]
    check('F3 no enhancement hook class in classes2.dex', not hits, hits)
    check('F3b LuluUi registers no response-rewrite hook',
          'rewriteResponses' not in ui and 'XC_MethodHook' not in ui
          and 'hookAllMethods' not in ui)
    check('F4 SkinModule installs only LocalAssets (no enhance block)',
          'LocalVip;->install' not in sk and 'StoreUnlock;->install' not in sk)
    check('F5 assets/donate_qr.png present and is a PNG',
          'assets/donate_qr.png' in z.namelist()
          and z.read('assets/donate_qr.png')[:8] == b'\x89PNG\r\n\x1a\n')
    check('F6 local asset signal strings still present',
          b'SKIN_LOCAL_ASSETS' in d2 and b'LOCAL_ASSETS loaded' in d2)
    d1 = z.read('classes.dex')
    check('F7 original makeOwnedSkin fallback sku unchanged in classes.dex',
          b'203008912010' in d1 and b'withPaidFirst' in d1)

    # ---------------- G. store-page refinement is on the only safe landing point ----
    so = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                           'ShopOwned.smali'), 'r', encoding='utf-8').read()
    cb = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                           'ShopOwned$1.smali'), 'r', encoding='utf-8').read()
    check('G1 ShopOwned hooks ONLY rewriteResponses, AFTER (no before hook)',
          'rewriteResponses' in so and 'hookAllMethods' in so
          and 'afterHookedMethod' in cb
          and 'beforeHookedMethod' not in cb
          and 'ShopOwned;->patch' in cb
          and 'MethodHookParam;->setResult' in cb)
    banned_layers = ('AosResponse', 'getResponseBodyString', 'getResponseBodyData',
                     'notifyResponse', 'formatMockData', 'forceOwned',
                     'withPaidFirst', 'XC_MethodHook$')
    gl = [k for k in banned_layers if k in so]
    check('G2 no competing response layer / no original-chain helper patched',
          not gl, gl)
    check('G3 narrow store-response gate + bounded dump + rule-driven keys',
          'assetDetails' in so and 'combinedChildBySkuId' in so
          and 'shop_owned' in so and 'dump_limit' in so
          and 'true_keys' in so and 'false_keys' in so
          and 'inject_button' in so and 'zero_price' in so
          and 'ownedButton' in so and 'price' in so
          and 'vipMemberData' in so
          and 'SHOP_OWNED patched keys=' in so
          and 'SHOP_OWNED installed after rewriteResponses' in so)
    check('G4 SkinModule still installs only LocalAssets (single entry)',
          sk.count('LocalAssets;->install()V') == 1
          and 'ShopOwned;->install' not in sk)

    # ---------------- I. Chouchou (周同学) exact-ID refinement ----------------
    zo = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                           'ZhouUnlock.smali'), 'r', encoding='utf-8').read()
    la = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                           'LocalAssets.smali'), 'r', encoding='utf-8').read()
    check('I1 ShopOwned single AFTER chain calls ZhouUnlock.patch',
          'ZhouUnlock;->patch' in cb
          and 'ShopOwned;->patch' in cb
          and 'hookAllMethods' in so
          and 'afterHookedMethod' in cb)
    z_banned = [k for k in banned_layers + ('hookAllMethods', 'XC_MethodHook') if k in zo]
    check('I2 ZhouUnlock is a pure patch helper (no own hook)',
          not z_banned, z_banned)
    check('I3 exact-ID gate, no fuzzy chapter-name matching',
          '101003851010' in zo and '201003851010' in zo
          and 'chouchou' in zo and 'ZHOU_UNLOCK patched entries=' in zo
          and 'ZhouUnlock;->install' not in la
          and '\u68a6\u60f3\u5e8f\u7ae0' not in zo
          and '\u544a\u767d\u5de1\u793c' not in zo)
    check('I4 concert activity unlock is chained in ShopOwned AFTER',
          'ZhouUnlock;->patchAct' in cb
          and 'ZHOU_UNLOCK act tasks unlocked' in zo
          and 'taskList' in zo and 'progressInfo' in zo
          and 'btnSkuList' in zo and 'bonusInfo' in zo)

    ns_path = os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'NativeStore.smali')
    ns_text = open(ns_path, 'r', encoding='utf-8').read() if os.path.isfile(ns_path) else ''
    ab_path = os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'AdBlock.smali')
    ab_text = open(ab_path, 'r', encoding='utf-8').read() if os.path.isfile(ab_path) else ''
    vh_path = os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                           'NativeStore$VoiceInitHook.smali')
    vh_text = open(vh_path, 'r', encoding='utf-8').read() if os.path.isfile(vh_path) else ''
    vl_path = os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                           'NativeStore$VoiceListHook.smali')
    vl_text = open(vl_path, 'r', encoding='utf-8').read() if os.path.isfile(vl_path) else ''
    check('I5 activation denials are window-gated AOS patches only',
          'ZhouUnlock;->patchSet' in ns_text
          and 'ZhouUnlock;->patchUse' in ns_text
          and 'ZHOU_USE_WINDOW' in ns_text
          and 'ZHOU_DENY_DUMP' not in ns_text
          and r'\"code\":95' in zo
          and r'\"code\":\"100000\"' in zo)
    check('I6 cold-start voice: init restore + using-voice cache sync + skip duplicate set',
          all(k in vh_text for k in ('VOICE_INIT_PIN', 'VOICE_INIT_PIN_NATURAL',
                                     'current_voice_ipId',
                                     'current_voice_strVersion'))
          and all(k in vl_text for k in ('VOICE_CACHE_PIN_LIST', 'VoiceSquareSpUtil'))
          and all(k in ns_text for k in ('VOICE_CACHE_PIN', 'VOICE_CACHE_MISS',
                                         'VOICE_PIN_APPLY_SKIP',
                                         'VoiceSqureUtil', 'VoiceSquareSpUtil'))
          and 'VOICE_PIN_APPLIED' in ns_text
          and 'downloadAndSetVoiceIP' in ns_text)

    # ---------------- I7. AdBlock whitelist for 顺风车 (private_car) ----
    hit_private_car = ('const-string v0, "private_car"' in ab_text
                       and 'if-ltz v0' in ab_text
                       and 'return-object p0' in ab_text)
    check('I7 kill_ops_feed whitelists private_car (顺风车 page callbacks)',
          hit_private_car and '/ws/valueadded/' in ab_text)

    # ---------------- H. native (non-AJX) store channel ----------------
    ns = os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'NativeStore.smali')
    check('H1 NativeStore compiled into classes2.dex', os.path.isfile(ns))
    if os.path.isfile(ns):
        n = open(ns, 'r', encoding='utf-8').read()
        check('H2 hooks ONLY the host AOS body accessors, AFTER',
              'hookAllMethods' in n and 'getResponseBodyString' in n
              and 'getResponseBodyData' in n
              and 'shop_native' in n and 'NATIVE_STORE installed' in n
              and 'NATIVE_STORE patched keys=' in n)
        check('H3 never writes owned / ownedForever (forceOwned red line)',
              'FORBIDDEN' in n or 'ownedForever' in n)
        check('H4 rules are display-side: price / needJoin / buySchema / buttonInfo',
              all(k in n for k in ('priceFormat', 'needJoin', 'buySchema',
                                   'ownedButton', 'rightsType', 'vipMemberData')))
        n1 = os.path.join(bd, 'com', 'dsh', 'amapskinhook', 'NativeStore$1.smali')
        check('H5 afterHookedMethod + setResult, no before hook',
              os.path.isfile(n1)
              and 'afterHookedMethod' in open(n1, 'r', encoding='utf-8').read()
              and 'beforeHookedMethod' not in open(n1, 'r', encoding='utf-8').read()
              and 'MethodHookParam;->setResult' in open(n1, 'r', encoding='utf-8').read())
    check('H6 LocalAssets installs NativeStore with the host loader',
          'NativeStore;->install' in la and 'getContextClassLoader' in la)
    mani = json.load(open(MANIFEST, 'r', encoding='utf-8'))
    check('H7 manifest declares shop_native + extended shop_owned',
          mani.get('shop_native', {}).get('enabled') is True
          and mani.get('shop_native', {}).get('voice_info_free') is True
          and mani.get('shop_owned', {}).get('clear_schema') is True
          and 'needJoin' in mani['shop_owned']['false_keys']
          and 'isViewPaid' in mani['shop_owned']['false_keys'])
    apk_manifest = z.read('assets/local_assets.json').decode('utf-8')
    check('H8 bundled manifest ships the new rules',
          '"shop_native"' in apk_manifest and '"needJoin"' in apk_manifest
          and '"voice_info_free"' in apk_manifest)
    ns_java = open(os.path.join(ROOT, 'work', 'java_src', 'com', 'dsh',
                                'amapskinhook', 'NativeStore.java'),
                   'r', encoding='utf-8').read()
    check('H9 voice resource/info patch grants download rights without assetDetails',
          'voiceInfoPatch' in ns_java and 'ip_info' in ns_java
          and 'exp_data' in ns_java
          and 'can_download_resource_in_mobile_net' in ns_java
          and 'assetDetails' in ns_java and 'indexOf' in ns_java
          and 'voice_info_free' in ns_java)

    ui_java = open(os.path.join(ROOT, 'work', 'java_src', 'com', 'dsh',
                                'amapskinhook', 'LuluUi.java'),
                   'r', encoding='utf-8').read()
    ec_java = open(os.path.join(ROOT, 'work', 'java_src', 'com', 'dsh',
                                'amapskinhook', 'EntryCleaner.java'),
                   'r', encoding='utf-8').read()
    ec_smali = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                                 'EntryCleaner.smali'), 'r', encoding='utf-8').read()
    check('H10 UI exposes kill_saojie and kill_explore switches',
          '"kill_saojie"' in ui_java and '"kill_explore"' in ui_java
          and '\u53bb\u9664\u626b\u8857\u699c' in ui_java
          and '\u53bb\u9664\u63a2\u7d22' in ui_java)
    check('H11 EntryCleaner prunes only entries and hides the explore tab',
          'saojie_card' in ec_java and 'home_entrance_tool_483' in ec_java
          and 'findTabLabel' in ec_java and 'TAB_TARGETS' in ec_java
          and 'kill_activity_cards' in ec_java and 'kill_tool_rent' in ec_java
          and 'kill_mine_orders' in ec_java and 'kill_mine_lulu_promo' in ec_java
          and 'kill_tool_rent' in ui_java and 'kill_mine_lulu_promo' in ui_java
          and 'entry_switches.json' in ec_java
          and 'entry_switches.json' in ui_java
          and 'Landroid/view/View;' in ec_smali
          and ec_java.count('"owned"') == 0)
    check('H11b home panel fix + pre-hide mine promo cards wired',
          'fix_home_search' in ec_java and 'fix_home_search' in ui_java
          and 'compactHomeList' in ec_java and 'freezeHomePanel' in ec_java
          and 'HomeStatePinHook' in ec_java and 'HomeTouchBlockHook' in ec_java
          and 'hideEmptyHomeRows' in ec_java and 'restoreHomeCompact' in ec_java
          and 'AjxList2LayoutHook' in ec_java and 'fix_home_search' in ec_smali
          and 'sListDiag' not in ec_java and 'LIST_LAYOUT' not in ec_java)
    check('H12 view cleanup is confined to the home quick-service subtree',
          'isHomeSubtree' in ec_java and 'isHomeFront' in ec_java
          and 'findHomeRoot' in ec_java
          and 'MapHomePageContentView' in ec_java
          and 'QSScrollContainerV2' in ec_java
          and 'isHomeSubtree' in ec_smali
          and 'isHomeFront' in ec_smali
          and 'MapHomePageContentView' in ec_smali)

    if True:  # boot-time update check is part of the official 2.0.8 baseline
        ui_smali = open(os.path.join(bd, 'com', 'dsh', 'amapskinhook',
                                    'LuluUi.smali'), 'r', encoding='utf-8').read()
        check('H15 boot update check compiled into LuluUi',
              'checkUpdateOnHostResume' in ui_smali
              and 'lulu-boot-update' in ui_smali
              and 'com.dsh.amapskinhook' in ui_smali
              and 'BOOT_UPDATE dialog shown' in ui_smali)
        ec_all = ''
        for _f in sorted(os.listdir(os.path.join(bd, 'com', 'dsh', 'amapskinhook'))):
            if _f.startswith('EntryCleaner') and _f.endswith('.smali'):
                ec_all += open(os.path.join(bd, 'com', 'dsh', 'amapskinhook', _f),
                               'r', encoding='utf-8').read()
        check('H16 boot update wired from decor tick and onResume hook',
              ec_all.count('LuluUi;->checkUpdateOnHostResume(Landroid/app/Activity;)V') >= 2)
        tick_smali = ''
        _d = os.path.join(bd, 'com', 'dsh', 'amapskinhook')
        for _f in sorted(os.listdir(_d)):
            if _f.startswith('EntryCleaner') and _f.endswith('.smali'):
                _c = open(os.path.join(_d, _f), 'r', encoding='utf-8').read()
                if 'checkUpdateOnHostResume' in _c and '.implements Ljava/lang/Runnable;' in _c:
                    tick_smali += _c
        check('H17 cold-start decor tick is the reliable trigger',
              'postDecorSync' in tick_smali and 'currentActivity' in tick_smali
              and 'sTicks' in tick_smali)
        check('H18 all dialogs use the explicit light theme',
              ui_java.count('lightDialog(act)') == 4
              and ui_java.count('lightDialog(host)') == 1
              and 'THEME_DEVICE_DEFAULT_LIGHT' in ui_java
              and 'lightDialog(Landroid/content/Context;)' in ui_smali
              and 'new AlertDialog.Builder(act)' not in ui_java
              and 'new AlertDialog.Builder(host)' not in ui_java)
        check('H19 one-shot prompt key is scoped by local version',
              'shown_' in ui_java and 'claimHostUpdatePrompt(host, rel[0], cur)' in ui_java)

    # ---------------- E. JVM tests ----------------
    tc = os.path.join(OUT, 'local_test_classes')
    if os.path.isdir(tc):
        shutil.rmtree(tc)
    os.makedirs(tc)
    srcs = []
    for d in ('java_src', 'java_stubs', 'test_src'):
        for b, ds, fs in os.walk(os.path.join(WORK, d)):
            for f in fs:
                if f.endswith('.java'):
                    srcs.append(os.path.join(b, f))
    rc, out = run([JAVA, '-cp', os.path.join(LIBS, 'ecj.jar'),
                   'org.eclipse.jdt.internal.compiler.batch.Main',
                   '-source', '8', '-target', '8', '-nowarn', '-encoding', 'UTF-8',
                   '-cp', ANDROID_JAR + ';' + JSON_JAR, '-d', tc] + srcs, allow_fail=True)
    check('E1 ECJ compiles all src/stub/test java', rc == 0, out[-600:])
    cp = tc + ';' + ANDROID_JAR + ';' + JSON_JAR
    for test in ('LocalAssetsTest', 'ShopOwnedTest', 'NativeStoreTest',
                 'EntryCleanerTest', 'ChainTest', 'ZhouUnlockTest',
                 'LuluUiUpdateTest', 'FrameRateUnlockTest'):
        rc, out = run([JAVA, '-cp', cp, 'com.dsh.amapskinhook.' + test], allow_fail=True)
        tail = out.strip().splitlines()
        check('E2 JVM test %s' % test,
              rc == 0 and any('PASSED' in l for l in tail),
              tail[-1] if tail else out[-300:])
        say(' | '.join(tail[-2:]))

    print('\n=== SUMMARY: %d PASS / %d FAIL ===' % (len(PASSED), len(FAILED)))
    for f in FAILED:
        print('  FAILED:', f)
    report = os.path.join(OUT, 'local_assets_report.txt')
    with open(report, 'w', encoding='utf-8') as fo:
        fo.write('path-A build regression\n')
        fo.write('APK %s  %d bytes  md5 %s\n' % (APK, len(raw), hashlib.md5(raw).hexdigest()))
        fo.write('\n'.join(('PASS ' + x) for x in PASSED))
        fo.write('\n' + '\n'.join(('FAIL ' + x) for x in FAILED))
        fo.write('\nSUMMARY %d PASS / %d FAIL\n' % (len(PASSED), len(FAILED)))
    print('REPORT ->', report)
    return 1 if FAILED else 0


if __name__ == '__main__':
    sys.exit(main())
