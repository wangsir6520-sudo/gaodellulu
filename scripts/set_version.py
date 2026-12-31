# -*- coding: utf-8 -*-
"""Rewrite binary AndroidManifest.xml: versionName 2.0 -> 2.0.11, versionCode 7 -> 18,
and ensure android.permission.INTERNET is declared (needed for GitHub update checks).

Operates on the AXML string pool and inserts a uses-permission element when
absent; keeps every chunk 4-byte aligned and re-verifies by parsing it back.
"""
import os
import struct
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(ROOT, 'orig', 'app.apk')
OUT = os.path.join(ROOT, 'version', 'AndroidManifest.xml')
OLD_NAME = '2.0'
NEW_NAME = sys.argv[1] if len(sys.argv) > 1 else '2.0.12-beta'
OLD_CODE = 7
NEW_CODE = {'2.0.1': 8, '2.0.2': 9, '2.0.3': 10, '2.0.4': 11,
            '2.0.5': 12, '2.0.6': 13, '2.0.7': 14, '2.0.8': 15,
            '2.0.9': 16, '2.0.10': 17, '2.0.11': 18, '2.0.12-beta': 19}[NEW_NAME]
INTERNET = 'android.permission.INTERNET'
MODULE_SETTINGS = 'de.robv.android.xposed.category.MODULE_SETTINGS'
ANDROID_NS = 'http://schemas.android.com/apk/res/android'
SETTINGS_ACTIVITY = 'com.dsh.amapskinhook.SettingsActivity'

u16 = lambda d, p: struct.unpack_from('<H', d, p)[0]
u32 = lambda d, p: struct.unpack_from('<I', d, p)[0]


def parse_strings(d):
    """Return string pool metadata and decoded strings."""
    assert u16(d, 0) == 0x0003 and u16(d, 2) == 8, 'not RES_XML_TYPE'
    pos = 8
    while pos + 8 <= len(d):
        t, hs, sz = u16(d, pos), u16(d, pos + 2), u32(d, pos + 4)
        if t == 0x0001:
            break
        pos += sz
    else:
        raise AssertionError('string pool chunk not found')
    sp = pos
    assert hs == 28, 'unexpected string pool header size %d' % hs
    n = u32(d, sp + 8)
    style = u32(d, sp + 12)
    flags = u32(d, sp + 16)
    so = u32(d, sp + 20)
    offs = [u32(d, sp + hs + i * 4) for i in range(n)]
    data = bytes(d[sp + so:sp + sz])
    strs = []
    for i, o in enumerate(offs):
        q = o
        if flags & 0x100:
            ln = u16(data, q); q += 2
            bl = data[q]; q += 1
            raw = data[q:q + bl]; q += bl
            s = raw.decode('utf-8', 'replace')
        else:
            ln = u16(data, q); q += 2
            raw = data[q:q + ln * 2]; q += ln * 2
            s = raw.decode('utf-16le', 'replace')
        assert data[q] == 0, 'string not NUL terminated'
        strs.append(s)
    return dict(sp=sp, hs=hs, sz=sz, n=n, style=style, flags=flags,
               so=so, strs=strs, offsets=offs, data=data,
               head=bytes(d[sp:sp + hs + n * 4]),
               mid=bytes(d[sp + hs + n * 4:sp + so]))


def encode(s, flags):
    if flags & 0x100:
        b = s.encode('utf-8')
        return struct.pack('<H', len(s)) + bytes([len(b)]) + b + b'\x00'
    b = s.encode('utf-16le')
    return struct.pack('<H', len(s)) + b + b'\x00\x00'


def chunks(d):
    """Yield (pos, type, header_size, chunk_size) after the string pool."""
    p = parse_strings(d)['sp']
    p += u32(d, p + 4)
    while p + 8 <= len(d):
        t, hs, sz = u16(d, p), u16(d, p + 2), u32(d, p + 4)
        if sz < 8 or p + sz > len(d):
            break
        yield (p, t, hs, sz)
        p += sz


def attrs(d, strings):
    """Yield (chunk_pos, attr_pos, tag_string, attr_name, data_type, data_value)."""
    pos = 8
    while pos + 8 <= len(d):
        t, hs, sz = u16(d, pos), u16(d, pos + 2), u32(d, pos + 4)
        if sz < 8 or pos + sz > len(d):
            break
        if t == 0x0102:  # START_TAG
            name = strings[u32(d, pos + 20)]
            asz, ac = u16(d, pos + 24), u16(d, pos + 28)
            base = pos + hs + asz
            for i in range(ac):
                a = base + i * 20
                an = strings[u32(d, a + 4)]
                yield (pos, a, name, an, d[a + 15], u32(d, a + 16))
        pos += sz


def dump_manifest(d, strings):
    out = []
    for cp, a, tag, an, dt, val in attrs(d, strings):
        if tag == 'manifest':
            out.append((an, strings[val] if dt == 3 else val, dt))
    return out


def has_internet(d, strings):
    for cp, a, tag, an, dt, val in attrs(d, strings):
        if tag == 'uses-permission' and an == 'name' and dt == 3:
            if strings[val] == INTERNET:
                return True
    return False


def permission_chunks(ns_idx, tag_idx, name_idx, value_idx):
    """Build START_ELEMENT + END_ELEMENT for <uses-permission android:name=.../>."""
    start = bytearray(56)
    struct.pack_into('<HHII', start, 0, 0x0102, 16, 56, 1)
    struct.pack_into('<I', start, 12, 0xFFFFFFFF)
    struct.pack_into('<I', start, 16, 0xFFFFFFFF)
    struct.pack_into('<I', start, 20, tag_idx)
    struct.pack_into('<HHHHHH', start, 24, 20, 20, 1, 0, 0, 0)
    struct.pack_into('<III', start, 36, ns_idx, name_idx, value_idx)
    struct.pack_into('<HBBI', start, 48, 8, 0, 3, value_idx)
    end = bytearray(24)
    struct.pack_into('<HHII', end, 0, 0x0103, 16, 24, 1)
    struct.pack_into('<I', end, 12, 0xFFFFFFFF)
    struct.pack_into('<I', end, 16, 0xFFFFFFFF)
    struct.pack_into('<I', end, 20, tag_idx)
    return bytes(start) + bytes(end)


def tag_start(tag_idx, n_attr):
    """RES_XML_START_ELEMENT_TYPE chunk with n_attr attribute slots."""
    size = 36 + 20 * n_attr
    b = bytearray(size)
    struct.pack_into('<HHII', b, 0, 0x0102, 16, size, 1)
    struct.pack_into('<I', b, 12, 0xFFFFFFFF)
    struct.pack_into('<I', b, 16, 0xFFFFFFFF)
    struct.pack_into('<I', b, 20, tag_idx)
    struct.pack_into('<HHHHHH', b, 24, 20, 20, n_attr, 0, 0, 0)
    return b


def tag_end(tag_idx):
    """RES_XML_END_ELEMENT_TYPE chunk."""
    b = bytearray(24)
    struct.pack_into('<HHII', b, 0, 0x0103, 16, 24, 1)
    struct.pack_into('<I', b, 12, 0xFFFFFFFF)
    struct.pack_into('<I', b, 16, 0xFFFFFFFF)
    struct.pack_into('<I', b, 20, tag_idx)
    return bytes(b)


def named_tag(tag_idx, ns_idx, name_idx, value_idx):
    """<tag android:name="value"/> as START_TAG + END_TAG chunks."""
    b = tag_start(tag_idx, 1)
    struct.pack_into('<III', b, 36, ns_idx, name_idx, value_idx)
    struct.pack_into('<HBBI', b, 48, 8, 0, 3, value_idx)
    return bytes(b) + tag_end(tag_idx)


def module_settings_chunks(strings):
    """<intent-filter> MAIN + de.robv.android.xposed.category.MODULE_SETTINGS."""
    ix = lambda v: strings.index(v)
    return (bytes(tag_start(ix('intent-filter'), 0))
            + named_tag(ix('action'), ix(ANDROID_NS), ix('name'),
                        ix('android.intent.action.MAIN'))
            + named_tag(ix('category'), ix(ANDROID_NS), ix('name'),
                        ix(MODULE_SETTINGS))
            + tag_end(ix('intent-filter')))


def has_module_settings(d, strings):
    for cp, a, tag, an, dt, val in attrs(d, strings):
        if tag == 'category' and an == 'name' and dt == 3:
            if val < len(strings) and strings[val] == MODULE_SETTINGS:
                return True
    return False


def main():
    orig = zipfile.ZipFile(SRC).read('AndroidManifest.xml')
    d = bytearray(orig)
    p = parse_strings(d)
    assert OLD_NAME in p['strs'], 'versionName string %r not found' % OLD_NAME
    idx = p['strs'].index(OLD_NAME)
    print('STRING POOL', p['n'], 'strings, versionName index', idx,
          'flags', hex(p['flags']))

    # Rebuild string-pool data: replace versionName, append permission strings.
    ends = list(p['offsets'][1:]) + [len(p['data'])]
    entries = [bytes(p['data'][p['offsets'][i]:ends[i]])
               for i in range(p['n'])]
    entries[idx] = encode(NEW_NAME, p['flags'])

    for s in ('uses-permission', INTERNET, MODULE_SETTINGS):
        if s not in p['strs']:
            entries.append(encode(s, p['flags']))

    new_offsets = []
    body = b''
    for e in entries:
        new_offsets.append(len(body))
        body += e
    body += b'\x00' * ((-len(body)) % 4)

    delta = 4 * (len(entries) - p['n'])
    new_sp = bytearray(p['head'] + b'\x00' * delta)
    struct.pack_into('<I', new_sp, 8, len(entries))  # stringCount
    struct.pack_into('<I', new_sp, 20, p['so'] + delta)  # stringsStart
    for i, o in enumerate(new_offsets):
        struct.pack_into('<I', new_sp, p['hs'] + i * 4, o)
    new_sp += p['mid'] + body
    struct.pack_into('<I', new_sp, 4, len(new_sp))
    assert len(new_sp) % 4 == 0, 'string pool chunk not 4-byte aligned'

    out = bytearray(d[:p['sp']]) + new_sp + bytes(d[p['sp'] + p['sz']:])
    struct.pack_into('<I', out, 4, len(out))

    # Bump versionCode in the <manifest> START_TAG attribute.
    q = parse_strings(out)
    hits = 0
    for cp, a, tag, an, dt, val in attrs(out, q['strs']):
        if tag == 'manifest' and an == 'versionCode':
            assert dt == 0x10 and val == OLD_CODE, (dt, val)
            struct.pack_into('<I', out, a + 16, NEW_CODE)
            hits += 1
    assert hits == 1, 'versionCode attribute count %d' % hits

    # Insert <uses-permission android:name="android.permission.INTERNET"/>
    # immediately after the <manifest> START_TAG chunk (idempotent).
    q = parse_strings(out)
    if not has_internet(out, q['strs']):
        ns_idx = q['strs'].index(ANDROID_NS)
        name_idx = q['strs'].index('name')
        tag_idx = q['strs'].index('uses-permission')
        val_idx = q['strs'].index(INTERNET)
        manifest_end = None
        for pos, t, hs, sz in chunks(out):
            if t == 0x0102 and u32(out, pos + 20) == q['strs'].index('manifest'):
                manifest_end = pos + sz
                break
        assert manifest_end is not None, 'manifest START_TAG chunk not found'
        insert = permission_chunks(ns_idx, tag_idx, name_idx, val_idx)
        out[manifest_end:manifest_end] = insert
        struct.pack_into('<I', out, 4, len(out))

    # Let LSPosed's "应用设置" resolve SettingsActivity directly. Without this
    # category the manager falls back to the launcher intent, which the hidden
    # icon (disabled LauncherAlias) removes.
    q = parse_strings(out)
    if not has_module_settings(out, q['strs']):
        settings_chunk_end = None
        for cp, a, tag, an, dt, val in attrs(out, q['strs']):
            if (tag == 'activity' and an == 'name' and dt == 3
                    and val < len(q['strs'])
                    and q['strs'][val] == SETTINGS_ACTIVITY):
                settings_chunk_end = cp
                break
        assert settings_chunk_end is not None, 'SettingsActivity START_TAG not found'
        for _pos, _t, _hs, _sz in chunks(out):
            if _pos == settings_chunk_end:
                settings_chunk_end = _pos + _sz
                break
        out[settings_chunk_end:settings_chunk_end] = module_settings_chunks(q['strs'])
        struct.pack_into('<I', out, 4, len(out))

    # Verify by parsing back.
    q = parse_strings(out)
    assert u32(out, 4) == len(out)
    assert len(out) % 4 == 0
    before = dump_manifest(orig, p['strs'])
    after = dump_manifest(out, q['strs'])
    print('MANIFEST BEFORE', before)
    print('MANIFEST AFTER ', after)
    assert ('versionName', NEW_NAME, 3) in after
    assert ('versionCode', NEW_CODE, 0x10) in after
    assert has_internet(out, q['strs']), 'INTERNET permission missing'
    assert has_module_settings(out, q['strs']), 'MODULE_SETTINGS category missing'
    assert len(before) == len(after)
    for b, a in zip(before, after):
        if b[0] in ('versionName', 'versionCode'):
            continue
        assert b == a, 'unexpected manifest change: %r -> %r' % (b, a)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    open(OUT, 'wb').write(bytes(out))
    print('VERSION SET ->', OUT, len(out), 'bytes (was', len(orig), ') INTERNET=granted')


if __name__ == '__main__':
    main()
