from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
import json
import zipfile

ROOT = Path("dist/TENE-RTP-ResourcePack")
(ROOT / "assets/tene/font").mkdir(parents=True, exist_ok=True)
(ROOT / "assets/tene/textures/font").mkdir(parents=True, exist_ok=True)

W, H = 256, 32
im = Image.new("RGBA", (W, H), (8, 3, 24, 255))
px = im.load()

# Deep-violet gradient and subtle pixel pattern.
for y in range(H):
    for x in range(W):
        t = x / (W - 1)
        glow = max(0.0, 1.0 - abs(x - W / 2) / (W / 2))
        px[x, y] = (
            int(12 + 25 * glow),
            int(2 + 3 * t),
            int(34 + 70 * glow),
            255,
        )

d = ImageDraw.Draw(im)
# Double neon frame in the server's signature #5000FF.
d.rectangle((1, 1, W - 2, H - 2), outline=(80, 0, 255, 255), width=2)
d.rectangle((4, 4, W - 5, H - 5), outline=(150, 90, 255, 255), width=1)
# Corner crystal accents.
for cx in (10, W - 11):
    d.polygon([(cx, 6), (cx + 4, 12), (cx, 18), (cx - 4, 12)], fill=(110, 45, 255, 255))
    d.point((cx, 12), fill=(220, 195, 255, 255))

font_path = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
font = ImageFont.truetype(font_path, 17)
title = "✦ TENE RTP ✦"
bbox = d.textbbox((0, 0), title, font=font, stroke_width=0)
tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
x = (W - tw) // 2
y = (H - th) // 2 - bbox[1]
# Dark shadow + white/purple split title.
d.text((x + 1, y + 1), title, font=font, fill=(20, 0, 55, 255))
d.text((x, y), title, font=font, fill=(235, 225, 255, 255), stroke_width=0)
im.save(ROOT / "assets/tene/textures/font/rtp_header.png")

font_json = {
    "providers": [{
        "type": "bitmap",
        "file": "tene:font/rtp_header.png",
        "ascent": 24,
        "height": 32,
        "chars": ["\ue000"]
    }]
}
(ROOT / "assets/tene/font/rtp.json").write_text(
    json.dumps(font_json, ensure_ascii=False, indent=2), encoding="utf-8"
)

pack_meta = {
    "pack": {
        "pack_format": 75,
        "description": "TENE ANARCHY RTP GUI | #5000FF"
    }
}
(ROOT / "pack.mcmeta").write_text(
    json.dumps(pack_meta, ensure_ascii=False, indent=2), encoding="utf-8"
)

(ROOT / "README.txt").write_text(
    "TENE ANARCHY RTP Resource Pack\\n"
    "Minecraft 1.21.11 | Signature color #5000FF\\n\\n"
    "Install this ZIP as the server resource pack.\\n"
    "Use this DeluxeMenus title: menu_title: '<font:tene:rtp>\\\\uE000</font>'\\n"
    "The pack supplies a custom bitmap-font title banner; DeluxeMenus still draws the inventory slots and items.\\n",
    encoding="utf-8"
)

out = Path("dist/TENE-RTP-ResourcePack.zip")
out.parent.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for p in ROOT.rglob("*"):
        if p.is_file():
            z.write(p, p.relative_to(ROOT).as_posix())
print(f"Built {out} ({out.stat().st_size} bytes)")
