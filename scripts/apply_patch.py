# -*- coding: utf-8 -*-
"""Minimal-invasive patch set for 高德噜噜 (tabbed settings UI).

Design rule: every original hook class (AmapSkinHook, Patch16, AdBlock, Config,
SkinModule's ENTRIES loop) is left byte-for-byte identical to the original APK,
so the already-working skin / ad-block behavior cannot regress. Enhancements
are installed from a single guarded tail block in SkinModule.onPackageReady.

SettingsActivity keeps all of its original code; only two methods change:
  - buildUi(): delegates to the Java-built tabbed UI (LuluUi.install)
  - onBackPressed(): delegates to LuluUi.handleBack (sub page -> tab -> exit)
"""
import os
import shutil

ROOT = os.path.dirname(os.path.abspath(__file__))
S2 = os.path.join(ROOT, 'smali2', 'com', 'dsh', 'amapskinhook')
NEW = os.path.join(ROOT, 'newsmali', 'com', 'dsh', 'amapskinhook')

TARGET_VERSION = os.environ.get('LULU_VERSION', '2.0.3')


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
    """Bump the five hard-coded v2.0 labels in SettingsActivity to TARGET_VERSION."""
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


ENHANCE_BLOCK = '''    :cond_d1
    :try_start_enhance
    invoke-static {}, Lcom/dsh/amapskinhook/Config;->load()Lcom/dsh/amapskinhook/Config;

    move-result-object v0

    iget-object v2, v4, Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;->classLoader:Ljava/lang/ClassLoader;

    invoke-static {v2, v0}, Lcom/dsh/amapskinhook/LocalVip;->install(Ljava/lang/ClassLoader;Lcom/dsh/amapskinhook/Config;)V

    invoke-static {v2, v0}, Lcom/dsh/amapskinhook/StoreUnlock;->install(Ljava/lang/ClassLoader;Lcom/dsh/amapskinhook/Config;)V
    :try_end_enhance
    .catchall {:try_start_enhance .. :try_end_enhance} :catchall_enhance

    :goto_enhance
    return-void

    :catchall_enhance
    move-exception v0

    goto :goto_enhance
'''

# The whole original buildUi() body is dropped and replaced by one call into the
# Java-built tabbed UI. LuluUi reads/writes the same "amap_skin_lab" prefs.
BUILDUI_SMALI = '''.method private buildUi()V
    .registers 1

    invoke-static {p0}, Lcom/dsh/amapskinhook/LuluUi;->install(Landroid/app/Activity;)V

    return-void
.end method'''

# Back key: close sub page, else return to home tab, else fall through to finish.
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


def main():
    # 0. Merge freshly compiled enhancement classes into classes2 tree
    for fn in os.listdir(NEW):
        if fn.endswith('.smali') and not fn.startswith('LocalVipTest') and not fn.startswith('StoreUnlockTest') and not fn.startswith('Compat1620'):
            shutil.copy2(os.path.join(NEW, fn), os.path.join(S2, fn))
    print('OK merge enhancement smali')

    # 1. SkinModule.onPackageReady: single guarded tail injection.
    p = os.path.join(S2, 'SkinModule.smali')
    patch(p,
          '    :cond_d1\n    return-void\n.end method\n',
          ENHANCE_BLOCK + '.end method\n',
          'SkinModule enhance install')

    # 2. SettingsActivity: version labels + tabbed UI entry points.
    p = os.path.join(S2, 'SettingsActivity.smali')
    patch_version_strings(p)
    patch_settings_ui(p)


if __name__ == '__main__':
    main()
