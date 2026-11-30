import struct, zipfile, io, sys, os
from PIL import Image, ImageDraw
D = sys.argv[1]

def palmdoc(data):
    # greedy LZ77 encoder using all three PalmDOC codes
    out = bytearray(); i = 0
    while i < len(data):
        best = (0, 0)
        for dist in range(1, min(i, 2047) + 1):
            n = 0
            while n < 10 and i + n < len(data) and data[i + n - dist] == data[i + n]: n += 1
            if n > best[1]: best = (dist, n)
        if best[1] >= 3:
            code = 0x8000 | (best[0] << 3) | (best[1] - 3)
            out += struct.pack('>H', code); i += best[1]; continue
        c = data[i]
        if c == 0x20 and i + 1 < len(data) and 0x40 <= data[i + 1] <= 0x7F:
            out.append(data[i + 1] ^ 0x80); i += 2; continue
        if c == 0 or 0x09 <= c <= 0x7F: out.append(c); i += 1; continue
        j = i; lit = bytearray()
        while j < len(data) and len(lit) < 8 and not (data[j] == 0 or 0x09 <= data[j] <= 0x7F): lit.append(data[j]); j += 1
        out.append(len(lit)); out += lit; i = j
    return bytes(out)

def png(color, label, size=(300, 420)):
    im = Image.new('RGB', size, color); d = ImageDraw.Draw(im)
    d.rectangle([20, 20, size[0]-20, size[1]-20], outline=(255, 255, 255), width=6); d.text((40, 40), label, fill=(255, 255, 255))
    b = io.BytesIO(); im.save(b, 'PNG'); return b.getvalue()

# --- MOBI 6 with PalmDOC compression, a trailing multibyte byte per record, 2 chapters and a picture
html = ('<html><head><title>x</title></head><body><h2>Chapter One</h2><p>It was a bright cold day in April, and the clocks were striking thirteen. '
        'Caf\u00e9 na\u00efve \u2014 accents and dashes survive. ' * 30 + '</p><p><img recindex="00001"></p>'
        '<mbp:pagebreak/><h2>Chapter Two</h2><p>The second chapter starts on its own page. ' * 1 + 'Repeat repeat repeat repeat. ' * 40 + '</p></body></html>').encode('utf-8')
recs = []
for k in range(0, len(html), 4096):
    recs.append(palmdoc(html[k:k+4096]) + b'\x00')  # flag bit 0: 1 trailing byte (0 extra multibyte bytes) + itself
title = b'Test MOBI Book'
mobi_len = 0xE8
r0 = bytearray(16 + mobi_len)
struct.pack_into('>HHIHHHH', r0, 0, 2, 0, len(html), len(recs), 4096, 0, 0)
r0[16:20] = b'MOBI'; struct.pack_into('>I', r0, 20, mobi_len); struct.pack_into('>I', r0, 24, 2); struct.pack_into('>I', r0, 28, 65001)
struct.pack_into('>I', r0, 0x24, 6)
struct.pack_into('>I', r0, 0x6C, 1 + len(recs))  # first image record
struct.pack_into('>H', r0, 0xF2, 1)
struct.pack_into('>I', r0, 0x54, len(r0)); struct.pack_into('>I', r0, 0x58, len(title)); r0 += title + b'\0\0'
img = png((30, 90, 160), 'MOBI picture')
records = [bytes(r0)] + recs + [img]
hdr = bytearray(78); hdr[0:len(title)] = title; hdr[60:68] = b'BOOKMOBI'; struct.pack_into('>H', hdr, 76, len(records))
off = 78 + 8 * len(records) + 2; table = bytearray()
for k, r in enumerate(records): table += struct.pack('>II', off, k); off += len(r)
open(os.path.join(D, 'test.mobi'), 'wb').write(bytes(hdr) + bytes(table) + b'\0\0' + b''.join(records))

# --- comics
pages = [(f'page{n}.png', png(c, f'Page {n}')) for n, c in [(1, (200, 40, 40)), (2, (40, 160, 60)), (10, (40, 60, 200))]]
with zipfile.ZipFile(os.path.join(D, 'test.cbz'), 'w') as z:
    for n, b in reversed(pages): z.writestr(n, b)  # stored out of order: the reader must sort page2 before page10
os.makedirs(os.path.join(D, 'cbr_src'), exist_ok=True)
for n, b in pages: open(os.path.join(D, 'cbr_src', n), 'wb').write(b)

# --- RTF with a font table, code-page escape, unicode escape, field and paragraphs
open(os.path.join(D, 'test.rtf'), 'w', encoding='ascii').write(
    r"{\rtf1\ansi\ansicpg1252\deff0{\fonttbl{\f0 Times New Roman;}}{\colortbl;\red0\green0\blue0;}{\*\generator Test;}"
    r"{\info{\title Hidden title}}\f0\fs24 {\b RTF Heading}\par Caf\'e9 cr\'e8me \u8212? em dash and \u241?a.\par "
    r"{\field{\*\fldinst HYPERLINK \"http://x\"}{\fldrslt Link text}} after the link.\par Last paragraph.}")

# --- FB2 inside a zip, windows-1251 encoded
fb2 = ('<?xml version="1.0" encoding="windows-1251"?><FictionBook><description><title-info><book-title>Книга</book-title></title-info></description>'
       '<body><section><p>Привет, мир. Это тест FB2 в zip.</p></section></body></FictionBook>').encode('cp1251')
with zipfile.ZipFile(os.path.join(D, 'test.fb2.zip'), 'w') as z: z.writestr('book.fb2', fb2)
print('ok')
