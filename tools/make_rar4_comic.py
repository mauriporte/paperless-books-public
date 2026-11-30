import struct, zlib, sys, os
src, out = sys.argv[1], sys.argv[2]
def blk(t, flags, body):  # RAR 2.9 block: crc16 = low 16 bits of crc32 over type..end
    h = struct.pack('<BHH', t, flags, 7 + len(body)) + body
    return struct.pack('<H', zlib.crc32(h) & 0xFFFF) + h
b = bytearray(b'Rar!\x1a\x07\x00') + blk(0x73, 0, b'\0' * 6)
for n in ['page10.png', 'page2.png', 'page1.png']:  # stored out of order
    d = open(os.path.join(src, n), 'rb').read(); name = n.encode()
    body = struct.pack('<IIBIIBBHI', len(d), len(d), 2, zlib.crc32(d), 0x5A000000, 20, 0x30, len(name), 0x20) + name
    b += blk(0x74, 0x8000, body) + d
b += bytes.fromhex('c43d7b00400700')
open(out, 'wb').write(b); print(len(b))
