# -*- coding: utf-8 -*-
"""Repack for path A: original APK bytes except classes2.dex (LocalAssets build).

classes.dex MUST stay byte-identical to the working 2.0 baseline.
classes2.dex comes from work/classes_out/classes2.dex (assembled + fix_dex038).
Resources keep the same resource-level changes as the clean regression build.
"""
import os
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(ROOT, 'orig', 'app.apk')
NEW_DEX = os.path.join(ROOT, 'classes_out', 'classes2.dex')
ICON = os.path.join(ROOT, 'icon_src', 'lulu_icon_432.png')
MANIFEST = os.path.join(ROOT, 'version', 'AndroidManifest.xml')
DONATE = os.path.join(ROOT, 'assets', 'donate_qr.png')
BUNDLED_MANIFEST = os.path.join(ROOT, 'local_assets', 'local_assets.json')
BUNDLED_ENTRY = 'assets/local_assets.json'
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, 'out', 'local_unsigned.apk')

ALIGN = 4
MMAP_NAMES = {'classes.dex', 'classes2.dex', 'resources.arsc', 'res/drawable/icon.png'}


def main():
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    dex2 = open(NEW_DEX, 'rb').read()
    with zipfile.ZipFile(SRC, 'r') as zin, zipfile.ZipFile(OUT, 'w') as zout:
        assert 'classes2.dex' in zin.namelist()
        for item in zin.infolist():
            name = item.filename
            if name == 'classes2.dex':
                data = dex2
                print('CLASSES2 DEX REPLACED ->', len(data), 'bytes (LocalAssets build)')
            elif name == 'AndroidManifest.xml' and os.path.isfile(MANIFEST):
                data = open(MANIFEST, 'rb').read()
                print('MANIFEST REPLACED -> versionName/versionCode from set_version.py')
            elif name == 'res/drawable/icon.png' and os.path.isfile(ICON):
                data = open(ICON, 'rb').read()
                print('ICON REPLACED ->', name, len(data), 'bytes')
            else:
                data = zin.read(name)

            zi = zipfile.ZipInfo(name, date_time=item.date_time)
            zi.create_system = item.create_system
            zi.external_attr = item.external_attr
            zi.internal_attr = item.internal_attr
            zi.comment = item.comment

            if name in MMAP_NAMES:
                zi.compress_type = zipfile.ZIP_STORED
                zi.extra = b''
                while True:
                    data_start = zout.fp.tell() + 30 + len(name.encode('utf-8')) + len(zi.extra)
                    pad = (-data_start) % ALIGN
                    if pad == 0:
                        break
                    zi.extra += b'\x00' * pad
                zi.file_size = len(data)
                zi.CRC = zipfile.crc32(data) & 0xffffffff
                zi.compress_size = len(data)
                zout.writestr(zi, data)
            else:
                zi.compress_type = item.compress_type
                zout.writestr(zi, data, compress_type=item.compress_type)

        if 'assets/donate_qr.png' not in zin.namelist() and os.path.isfile(DONATE):
            data = open(DONATE, 'rb').read()
            zi = zipfile.ZipInfo('assets/donate_qr.png', date_time=(2026, 12, 25, 0, 0, 0))
            zi.create_system = 3
            zi.external_attr = 0o644 << 16
            zi.compress_type = zipfile.ZIP_DEFLATED
            zout.writestr(zi, data, compress_type=zipfile.ZIP_DEFLATED)
            print('DONATE ASSET ADDED -> assets/donate_qr.png', len(data), 'bytes')

        # Ship the manifest inside the APK so a fresh device needs no adb/root:
        # LocalAssets releases it into the host's own external/private files dir.
        if BUNDLED_ENTRY not in zin.namelist() and os.path.isfile(BUNDLED_MANIFEST):
            data = open(BUNDLED_MANIFEST, 'rb').read()
            # Official builds ship the frame_rate section (A-stage navigation-only
            # fps unlock, switchable via frame_rate_unlock). LULU_NO_FRAME_RATE=1
            # strips it to produce a fallback build without the unlock.
            if os.environ.get('LULU_NO_FRAME_RATE', '0') == '1':
                try:
                    import json
                    m = json.loads(data.decode('utf-8'))
                    if m.pop('frame_rate', None) is not None:
                        data = json.dumps(m, ensure_ascii=False, indent=2).encode('utf-8')
                        print('BUNDLED MANIFEST stripped frame_rate (fallback build)')
                except Exception as e:
                    raise SystemExit('manifest strip failed: %s' % e)
            zi = zipfile.ZipInfo(BUNDLED_ENTRY, date_time=(2026, 12, 26, 0, 0, 0))
            zi.create_system = 3
            zi.external_attr = 0o644 << 16
            zout.writestr(zi, data, compress_type=zipfile.ZIP_DEFLATED)
            print('BUNDLED MANIFEST ADDED ->', BUNDLED_ENTRY, len(data), 'bytes')
    print('REPACK OK ->', OUT, os.path.getsize(OUT), 'bytes')

    with zipfile.ZipFile(OUT, 'r') as z, zipfile.ZipFile(SRC, 'r') as src:
        assert z.read('classes.dex') == src.read('classes.dex'), \
            'classes.dex differs from working 2.0 baseline'
        print('CLASSES.DEX IDENTICAL TO BASELINE', len(z.read('classes.dex')), 'bytes')
        assert z.read('classes2.dex') == dex2, 'classes2.dex mismatch'
        for i in z.infolist():
            if i.filename in MMAP_NAMES:
                start = i.header_offset + 30 + len(i.filename.encode('utf-8')) + len(i.extra)
                assert start % 4 == 0, '%s misaligned: %d' % (i.filename, start)
                print('ALIGNED', i.filename, 'offset', start, 'stored', i.compress_type == zipfile.ZIP_STORED)
        bad = z.testzip()
        assert bad is None, 'CRC error in ' + str(bad)
    print('CRC OK')


if __name__ == '__main__':
    main()
