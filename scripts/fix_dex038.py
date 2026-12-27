# -*- coding: utf-8 -*-
"""Normalize assembled DEX header from 035 to 038 (matching the original APK).

DEX header layout (libdexfile/dex/dex_file.h):
    0x00  magic[8]        "dex\\n035\\0" / "dex\\n038\\0"
    0x08  uint32 checksum  adler32 of bytes [0x0C .. EOF]
    0x0C  uint8 signature[20]  SHA-1 of bytes [0x20 .. EOF]
    0x20  uint32 file_size
The magic itself is NOT covered by either digest, so promoting 035 -> 038 only
requires rewriting the three version bytes. Digests are recomputed here anyway
so the result is byte-correct even if smali ever changes other header fields.

A previous revision incorrectly wrote the SHA-1 at 0x08 and the Adler32 at
0x1C, which produced DEX files that installed fine (ZIP CRC / APK signature
are unaffected) but were rejected by ART, causing an instant silent crash on
launch. This layout is now verified against the untouched original DEX.
"""
import hashlib
import os
import struct
import sys
import zlib

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT_DIR = os.path.join(ROOT, 'classes_out')


def verify(path):
    d = open(path, 'rb').read()
    checksum = struct.unpack_from('<I', d, 0x08)[0]
    signature = bytes(d[0x0C:0x20])
    return (checksum == zlib.adler32(d[0x0C:]) & 0xffffffff
            and signature == hashlib.sha1(d[0x20:]).digest())


def fix(path):
    data = bytearray(open(path, 'rb').read())
    if bytes(data[:8]) == b'dex\n035\x00':
        data[4:7] = b'038'
    elif bytes(data[:8]) != b'dex\n038\x00':
        raise RuntimeError('unexpected DEX magic: %r' % bytes(data[:8]))
    # SHA-1 covers [0x20 .. EOF]; must be written before Adler32, which covers [0x0C .. EOF].
    struct.pack_into('<I', data, 0x08, 0)
    data[0x0C:0x20] = hashlib.sha1(bytes(data[0x20:])).digest()
    struct.pack_into('<I', data, 0x08, zlib.adler32(bytes(data[0x0C:])) & 0xffffffff)
    with open(path, 'wb') as f:
        f.write(data)
    assert verify(path), 'digest verification failed: ' + path
    print('DEX 038', os.path.basename(path), len(data),
          'cksum', hex(struct.unpack_from('<I', data, 0x08)[0]),
          'sig', bytes(data[0x0C:0x14]).hex(), 'VERIFIED')


def main():
    names = sys.argv[1:] or ('classes.dex', 'classes2.dex')
    for name in names:
        fix(os.path.join(OUT_DIR, name))


if __name__ == '__main__':
    main()
