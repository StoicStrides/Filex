"""Draws the Windows icon: python3 desktop/icons/draw.py (needs cairosvg and Pillow)."""
import io, pathlib, struct
import cairosvg
from PIL import Image

HERE = pathlib.Path(__file__).parent

def svg(size):
    # Small sizes get thicker lines, a wider gap and less glow, or they'd turn to mush.
    small, tiny = size <= 32, size <= 20
    w = 17 if tiny else 15.5 if small else 13
    x, top, tip = (27, 24, 45) if tiny else (29, 25, 46) if small else (32, 27, 48)
    glow = 0.55 if tiny else 0.8 if small else 1
    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="{size}" height="{size}"><defs>
<radialGradient id="g" cx="54" cy="54" r="40" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#FFD59A"/><stop offset="0.3" stop-color="#FF6A3D" stop-opacity="0.75"/><stop offset="1" stop-color="#FF3F7F" stop-opacity="0"/></radialGradient>
<linearGradient id="l" x1="54" y1="56" x2="54" y2="84" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#FFC163"/><stop offset="0.5" stop-color="#FF6A3D"/><stop offset="1" stop-color="#FF3F7F"/></linearGradient></defs>
<rect x="2" y="2" width="104" height="104" rx="24" fill="#17101F"/><circle cx="54" cy="54" r="40" fill="url(#g)" opacity="{glow}"/>
<g fill="none" stroke-width="{w}" stroke-linecap="round" stroke-linejoin="round"><path d="M{x} {top} L54 {tip} L{108-x} {top}" stroke="#fff"/><path d="M{x} {108-top} L54 {108-tip} L{108-x} {108-top}" stroke="url(#l)"/></g></svg>'''

def png(size):
    return cairosvg.svg2png(bytestring=svg(size).encode(), output_width=size, output_height=size)

sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]
images = [png(s) for s in sizes]
at = 6 + 16 * len(sizes)
head = struct.pack("<HHH", 0, 1, len(sizes))
for s, i in zip(sizes, images):
    head += struct.pack("<BBBBHHII", s % 256, s % 256, 0, 0, 1, 32, len(i), at)
    at += len(i)
(HERE / "filex.ico").write_bytes(head + b"".join(images))
(HERE.parent / "src/main/resources/filex.png").write_bytes(png(256))
