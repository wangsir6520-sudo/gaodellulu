# -*- coding: utf-8 -*-
"""Rewrite binary AndroidManifest.xml: versionName 2.0 -> 2.0.3, versionCode 7 -> 10.

Operates on the AXML string pool in place (string index unchanged, only the
UTF-8 bytes grow), keeps every chunk 4-byte aligned, and re-verifies the
result by parsing it back before writing.
"""
import os
import struct
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(ROOT, 'orig', 'app.apk')
OUT = os.path.join(ROOT, 'version', 'AndroidManifest.xml')
OLD_NAME = '2.0'
NEW_NAME = sys.argv[1] if len(sys.argv) > 1 else '2.0.2'
OLD_CODE = 7
NEW_CODE = {'2.0.1': 8, '2.0.2': 9, '2.0.3': 10, '2.0.4': 11, '2.0.5': 12}[NEW_NAME]

u16 = lambda d, p: struct.unpack_from('<H', d, p)[0]
u32 = lambda d, p: struct.unpack_from('<I', d, p)[0]


def parse_strings(d):
    """Return (sp, header_size, chunk_size, count, flags, strings_start, strings, offsets, data)."""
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


def attrs(d, strings):
    """Yield (chunk_pos, attr_pos, name_string, data_type, data_value)."""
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


def main():
    orig = zipfile.ZipFile(SRC).read('AndroidManifest.xml')
    d = bytearray(orig)
    p = parse_strings(d)
    assert OLD_NAME in p['strs'], 'versionName string %r not found' % OLD_NAME
    idx = p['strs'].index(OLD_NAME)
    print('STRING POOL', p['n'], 'strings, versionName index', idx,
          'flags', hex(p['flags']))

    # Rebuild string-pool data with the single string replaced.
    ends = list(p['offsets'][1:]) + [len(p['data'])]
    entries = [bytes(p['data'][p['offsets'][i]:ends[i]])
               for i in range(p['n'])]
    entries[idx] = encode(NEW_NAME, p['flags'])
    body = b''.join(entries)
    body += b'\x00' * ((-len(body)) % 4)
    new_offsets = []
    cur = 0
    for e in entries:
        new_offsets.append(cur)
        cur += len(e)

    new_sp = bytearray(p['head'])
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

    # Verify by parsing back.
    q = parse_strings(out)
    assert u32(out, 4) == len(out)
    before = dump_manifest(orig, p['strs'])
    after = dump_manifest(out, q['strs'])
    print('MANIFEST BEFORE', before)
    print('MANIFEST AFTER ', after)
    assert ('versionName', NEW_NAME, 3) in after
    assert ('versionCode', NEW_CODE, 0x10) in after
    assert len(before) == len(after)
    for b, a in zip(before, after):
        if b[0] in ('versionName', 'versionCode'):
            continue
        assert b == a, 'unexpected manifest change: %r -> %r' % (b, a)
    assert set(q['strs']) == (set(p['strs']) - {OLD_NAME}) | {NEW_NAME}
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    open(OUT, 'wb').write(bytes(out))
    print('VERSION SET ->', OUT, len(out), 'bytes (was', len(orig), ')')


if __name__ == '__main__':
    main()
