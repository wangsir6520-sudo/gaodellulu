# -*- coding: utf-8 -*-
"""Minimal patch for path A: one guarded call at the tail of SkinModule.onPackageReady.

Unlike apply_patch.py this does NOT touch SettingsActivity, does NOT merge the
LocalVip/StoreUnlock/VipBridge/LuluUi enhancement classes, and registers no
Xposed hooks. The only change to classes2.dex is +LocalAssets and +one call.
"""
import os

ROOT = os.path.dirname(os.path.abspath(__file__))
S2 = os.path.join(ROOT, 'smali2_local')
P = os.path.join(S2, 'com', 'dsh', 'amapskinhook', 'SkinModule.smali')

ANCHOR = '    :cond_d1\n    return-void\n.end method\n'
BLOCK = '''    :cond_d1
    :try_start_local
    invoke-static {}, Lcom/dsh/amapskinhook/LocalAssets;->install()V
    :try_end_local
    .catchall {:try_start_local .. :try_end_local} :catchall_local

    return-void

    :catchall_local
    move-exception v0

    return-void
.end method
'''


def main():
    with open(P, 'r', encoding='utf-8') as f:
        t = f.read()
    assert t.count(ANCHOR) == 1, 'SkinModule tail anchor not unique: %d' % t.count(ANCHOR)
    t = t.replace(ANCHOR, BLOCK)
    assert 'LocalAssets;->install()V' in t
    assert t.count('.catchall {:try_start_local .. :try_end_local} :catchall_local') == 1
    with open(P, 'w', encoding='utf-8') as f:
        f.write(t)
    print('OK SkinModule.onPackageReady single guarded LocalAssets.install() call')
    print('OK no other smali file modified')


if __name__ == '__main__':
    main()
