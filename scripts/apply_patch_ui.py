# -*- coding: utf-8 -*-
"""Path A + tabbed UI patch set.

Baseline: original 2.0 smali2 tree (work/smali2_orig).
Adds:
  - compiled LuluUi / LocalAssets smali (already copied into smali2_ui)
  - SettingsActivity.buildUi -> LuluUi.install (tabbed UI, donate/guide pages)
  - SettingsActivity.onBackPressed -> LuluUi.handleBack
  - SkinModule.onPackageReady tail -> LocalAssets.install (guarded)

Deliberately NOT added:
  - LocalVip / StoreUnlock / VipBridge / HookProbe / HookSpec classes
  - the ENHANCE_BLOCK that calls LocalVip.install / StoreUnlock.install
  - any rewriteResponses AFTER hook or response-body rewriting

classes.dex (AmapSkinHook) is never touched and stays byte-identical to the
working 2.0 baseline, so the forceOwned() early-return red line is intact.
"""
import os

ROOT = os.path.dirname(os.path.abspath(__file__))
S2 = os.path.join(ROOT, 'smali2_ui', 'com', 'dsh', 'amapskinhook')

TARGET_VERSION = os.environ.get('LULU_VERSION', '2.0.12-beta')


def patch(path, old, new, label, count=1):
    with open(path, 'r', encoding='utf-8') as f:
        text = f.read()
    n = text.count(old)
    assert n == count, '%s: expected %d occurrence(s), found %d' % (label, count, n)
    text = text.replace(old, new, count)
    with open(path, 'w', encoding='utf-8') as f:
        f.write(text)
    print('OK', label)


def patch_version_strings(path):
    ver = TARGET_VERSION
    with open(path, 'r', encoding='utf-8') as f:
        lines = f.readlines()
    out = []
    n = 0
    for line in lines:
        if 'const-string' in line and '"' in line:
            new = (line.replace('v2.0 ', 'v%s ' % ver)
                       .replace('v2.0\\n', 'v%s\\n' % ver)
                       .replace('v2.0"', 'v%s"' % ver)
                       .replace(' 2.0"', ' %s"' % ver))
            if new != line:
                n += 1
                line = new
        out.append(line)
    assert n == 5, 'expected 5 version strings, changed %d' % n
    with open(path, 'w', encoding='utf-8') as f:
        f.writelines(out)
    print('OK SettingsActivity version strings -> %s (%d)' % (ver, n))


LOCAL_BLOCK = '''    :cond_d1
    :try_start_local
    iget-object v0, v4, Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;->classLoader:Ljava/lang/ClassLoader;

    invoke-static {v0}, Lcom/dsh/amapskinhook/LocalAssets;->setHostLoader(Ljava/lang/ClassLoader;)V

    invoke-static {}, Lcom/dsh/amapskinhook/LocalAssets;->install()V
    :try_end_local
    .catchall {:try_start_local .. :try_end_local} :catchall_local

    return-void

    :catchall_local
    move-exception v0

    return-void
.end method
'''

BUILDUI_SMALI = '''.method private buildUi()V
    .registers 1

    invoke-static {p0}, Lcom/dsh/amapskinhook/LuluUi;->install(Landroid/app/Activity;)V

    return-void
.end method'''

BACK_SMALI = '''.method public onBackPressed()V
    .registers 2

    invoke-static {p0}, Lcom/dsh/amapskinhook/LuluUi;->handleBack(Landroid/app/Activity;)Z

    move-result v0

    if-eqz v0, :super_call

    return-void

    :super_call
    invoke-super {p0}, Landroid/app/Activity;->onBackPressed()V

    return-void
.end method'''


def replace_method(text, decl, new_block):
    assert text.count(decl) == 1, 'method decl not unique: %s' % decl
    start = text.index(decl)
    end = text.index('\n.end method', start) + len('\n.end method')
    return text[:start] + new_block + text[end:]


def patch_settings_ui(p):
    with open(p, 'r', encoding='utf-8') as f:
        text = f.read()
    text = replace_method(text, '.method private buildUi()V', BUILDUI_SMALI)
    assert '.method public onBackPressed()V' not in text, 'onBackPressed already present'
    marker = '.method protected onCreate(Landroid/os/Bundle;)V\n'
    assert text.count(marker) == 1, 'onCreate not unique'
    text = text.replace(marker, BACK_SMALI + '\n\n' + marker)
    with open(p, 'w', encoding='utf-8') as f:
        f.write(text)
    print('OK SettingsActivity buildUi -> LuluUi.install / onBackPressed -> LuluUi.handleBack')


KEEP_SKIN_BLOCK = '''    const-string v2, "keep_skin"

    iget-boolean v3, v0, Lcom/dsh/amapskinhook/Config;->keepSkin:Z

    .line 55
    invoke-virtual {v1, v2, v3}, Lde/robv/android/xposed/XSharedPreferences;->getBoolean(Ljava/lang/String;Z)Z

    move-result v2

    iput-boolean v2, v0, Lcom/dsh/amapskinhook/Config;->keepSkin:Z
'''

KEEP_SKIN_OFF = KEEP_SKIN_BLOCK.replace(
    '    move-result v2\n\n    iput-boolean v2, v0, Lcom/dsh/amapskinhook/Config;->keepSkin:Z',
    '    move-result v2\n\n    const/4 v2, 0x0\n\n'
    '    iput-boolean v2, v0, Lcom/dsh/amapskinhook/Config;->keepSkin:Z')


def patch_config_keep_skin():
    """Force Config.keepSkin = false regardless of the saved SP value.

    keepSkin=true registers Patch16$1 (putString hook) which rewrites the host's
    theme_local / currentUseSkin writes to shuitunlulu, and schedules
    rewriteSkinNow() to actively write them. That is the layer that makes every
    skin selection fall back to lulu, independently of the active pin / pending
    bundle already neutralized by the manifest. No classes.dex byte is touched.
    """
    p = os.path.join(S2, 'Config.smali')
    patch(p, KEEP_SKIN_BLOCK, KEEP_SKIN_OFF,
          'Config.keepSkin forced false (no lulu SP pin)', count=1)


def patch_adblock_private_car():
    """Whitelist 顺风车 (private_car) URLs in AdBlock.hitUrl.

    OPS_KEYS contains the broad fragment '/ws/valueadded/', which also matches
    /ws/valueadded/private_car/* and /ws/shield/maps/valueadded/private_car/*
    used by the 顺风车 page. When kill_ops_feed is on, AdBlock's AjxCallback
    onSuccess hook returns null for those requests, so the page never receives
    its callback and stays on the loading spinner forever. Returning null from
    hitUrl for any URL containing private_car keeps ad blocking intact for the
    other valueadded/promotion endpoints without breaking 顺风车.
    """
    p = os.path.join(S2, 'AdBlock.smali')
    old = ('.method private static hitUrl(Ljava/lang/String;)Ljava/lang/String;\n'
           '    .registers 5\n\n'
           '    sget-object v0, Lcom/dsh/amapskinhook/AdBlock;->cfg:Lcom/dsh/amapskinhook/Config;\n')
    new = ('.method private static hitUrl(Ljava/lang/String;)Ljava/lang/String;\n'
           '    .registers 5\n\n'
           '    const-string v0, "private_car"\n\n'
           '    invoke-virtual {p0, v0}, Ljava/lang/String;->indexOf(Ljava/lang/String;)I\n\n'
           '    move-result v0\n\n'
           '    if-ltz v0, :cond_pc_allow\n\n'
           '    const/4 p0, 0x0\n\n'
           '    return-object p0\n\n'
           '    :cond_pc_allow\n'
           '    sget-object v0, Lcom/dsh/amapskinhook/AdBlock;->cfg:Lcom/dsh/amapskinhook/Config;\n')
    patch(p, old, new, 'AdBlock whitelist private_car (顺风车 APIs)', count=1)


def main():
    # 1. SkinModule: single guarded LocalAssets.install() tail call.
    p = os.path.join(S2, 'SkinModule.smali')
    patch(p,
          '    :cond_d1\n    return-void\n.end method\n',
          LOCAL_BLOCK,
          'SkinModule LocalAssets.install tail')
    with open(p, 'r', encoding='utf-8') as f:
        sm = f.read()
    assert 'LocalAssets;->install()V' in sm
    assert 'LocalVip;->install' not in sm and 'StoreUnlock;->install' not in sm, \
        'enhancement hook chain must NOT be installed'
    assert sm.count('.catchall {:try_start_local .. :try_end_local} :catchall_local') == 1

    # 2. SettingsActivity: version labels + tabbed UI entry points.
    p = os.path.join(S2, 'SettingsActivity.smali')
    patch_version_strings(p)
    patch_settings_ui(p)

    # 3. Disable the second lulu pin: keepSkin-driven SP putString hook.
    patch_config_keep_skin()

    # 3b. Keep 顺风车 (private_car) AJX callbacks alive under kill_ops_feed.
    patch_adblock_private_car()

    # 4. Ensure no enhancement hook class leaked into the tree.
    forbidden = ('LocalVip', 'StoreUnlock', 'VipBridge', 'HookProbe',
                 'HookSpec', 'ExactHooks', 'Compat1620')
    bad = [fn for fn in os.listdir(S2) if fn.endswith('.smali')
           and any(fn.startswith(x) for x in forbidden)]
    assert not bad, 'forbidden enhancement classes present: %r' % bad
    print('OK no enhancement hook class in classes2 tree')


if __name__ == '__main__':
    main()
