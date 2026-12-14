#!/usr/bin/env python3
import argparse
import colorsys
import json
import math
import random
from pathlib import Path

try:
    from PIL import Image, ImageDraw
except ImportError:
    raise SystemExit("Install Pillow first: pacman -S --needed python python-pillow") from None

DEFAULT_ASSETS = Path.home() / ".config/omalauncher/widgets/.dsh-whale"
LOGICAL_SIZE = (69, 66)
SPRITE_SCALE = 8
BACKGROUND_SIZE = (270, 600)
BACKGROUND_SCALE = 4
FRAME_DURATION_MS = 125
SOURCE_SEQUENCE = (0, 1, 2, 3, 4, 3, 2, 1)
DRIFT_X = (0, 0, 1, 1, 0, -1, -1, 0)
BOB_Y = (0, -1, -1, 0, 1, 1, 0, -1)

ROLES = {
    "planner": {
        "label": "规划子代理",
        "color": "#a371f7",
        "accent": "#e3b341",
        "accessory": "星形发夹、逐项勾选的计划板和移动铅笔",
    },
    "coder": {
        "label": "编码子代理",
        "color": "#58a6ff",
        "accent": "#3fb950",
        "accessory": "耳机、滚动代码和闪烁光标的像素终端",
    },
    "researcher": {
        "label": "研究子代理",
        "color": "#39c5cf",
        "accent": "#7ee787",
        "accessory": "像素眼镜、游动放大镜和扫描闪光",
    },
    "reviewer": {
        "label": "审查子代理",
        "color": "#f0883e",
        "accent": "#3fb950",
        "accessory": "审核发夹、起落印章和通过标记",
    },
}

GLYPHS = {
    "+": ("000", "010", "111", "010", "000"),
    "*": ("000", "101", "010", "101", "000"),
    ">": ("100", "010", "001", "010", "100"),
    "<": ("001", "010", "100", "010", "001"),
    "~": ("000", "000", "101", "010", "000"),
    "0": ("111", "101", "101", "101", "111"),
    "1": ("010", "110", "010", "010", "111"),
    ":": ("000", "010", "000", "010", "000"),
    ";": ("000", "010", "000", "010", "100"),
    "{": ("011", "010", "110", "010", "011"),
    "}": ("110", "010", "011", "010", "110"),
}


def hex_color(value):
    value = value.lstrip("#")
    return tuple(int(value[i:i + 2], 16) for i in (0, 2, 4))


def mix(a, b, amount):
    return tuple(round(x + (y - x) * amount) for x, y in zip(a, b))


def draw_glyph(draw, glyph, x, y, color):
    for row, pixels in enumerate(GLYPHS[glyph]):
        for column, pixel in enumerate(pixels):
            if pixel == "1":
                draw.point((x + column, y + row), fill=color)


def draw_check(draw, x, y, color):
    draw.line(((x, y + 2), (x + 2, y + 4), (x + 5, y)), fill=color, width=1)


def recolor_whale(image, target):
    target_rgb = hex_color(target)
    target_hue = colorsys.rgb_to_hls(*(value / 255 for value in target_rgb))[0]
    recolored = []
    pixels = image.tobytes()
    for offset in range(0, len(pixels), 4):
        red, green, blue, alpha = pixels[offset:offset + 4]
        if alpha and blue > red + 10 and blue >= green:
            hue, lightness, saturation = colorsys.rgb_to_hls(red / 255, green / 255, blue / 255)
            if 0.50 <= hue <= 0.75 and saturation >= 0.12:
                saturation = min(0.88, saturation * 1.04)
                red, green, blue = colorsys.hls_to_rgb(target_hue, lightness, saturation)
                recolored.append((round(red * 255), round(green * 255), round(blue * 255), alpha))
                continue
        recolored.append((red, green, blue, alpha))
    result = Image.new("RGBA", image.size)
    result.putdata(recolored)
    return result


def load_source_frames(assets):
    pack_path = assets / "pack.json"
    if not pack_path.is_file():
        raise SystemExit(f"Missing whale-girl pack: {pack_path}; run install.py first or pass --assets")
    pack = json.loads(pack_path.read_text(encoding="utf-8"))
    canvas = pack.get("canvas", {})
    if (canvas.get("w"), canvas.get("h")) != LOGICAL_SIZE:
        raise SystemExit("The installed whale-girl pack does not use the expected 69x66 canvas")
    animation = pack["animations"]["idle"]
    sheet_path = assets / animation["sheet"]
    if not sheet_path.is_file():
        raise SystemExit(f"Missing local source sheet: {sheet_path}")
    width = animation["frameW"]
    height = animation["frameH"]
    columns = animation["cols"]
    box = animation["box"]
    frames = []
    with Image.open(sheet_path) as sheet:
        sheet = sheet.convert("RGBA")
        for index in SOURCE_SEQUENCE:
            x = (index % columns) * width
            y = (index // columns) * height
            if x + width > sheet.width or y + height > sheet.height:
                raise SystemExit(f"Source frame {index} is outside {sheet_path}")
            frames.append((sheet.crop((x, y, x + width, y + height)), (box["x"], box["y"])))
    return pack, frames


def draw_planner(draw, frame, dx, dy, accent):
    violet = (137, 87, 229, 255)
    dark = (23, 20, 38, 255)
    x, y = 1 + dx, 35 + dy
    draw.rectangle((x, y, x + 13, y + 18), fill=dark, outline=violet)
    draw.rectangle((x + 4, y - 2, x + 9, y + 1), fill=accent)
    for row in range(3):
        line_y = y + 4 + row * 5
        draw.rectangle((x + 2, line_y, x + 4, line_y + 2), outline=(95, 77, 129, 255))
        draw.line((x + 7, line_y + 1, x + 11, line_y + 1), fill=(106, 90, 139, 255))
        if row <= frame // 2:
            draw_check(draw, x + 1, line_y - 1, accent)
    pencil_y = y + 3 + frame % 4
    draw.line((x + 15, pencil_y, x + 15, pencil_y + 6), fill=accent)
    draw.point((x + 15, pencil_y + 7), fill=(240, 246, 252, 255))
    star_x, star_y = 50 + dx, 18 + dy
    draw.line((star_x - 2, star_y, star_x + 2, star_y), fill=accent)
    draw.line((star_x, star_y - 2, star_x, star_y + 2), fill=accent)
    draw.point((star_x, star_y), fill=(255, 223, 128, 255))


def draw_coder(draw, frame, dx, dy, accent):
    blue = (31, 111, 235, 255)
    dark = (1, 4, 9, 255)
    draw.rectangle((19 + dx, 29 + dy, 22 + dx, 36 + dy), fill=(13, 17, 23, 255), outline=blue)
    draw.point((20 + dx, 30 + dy), fill=accent if frame % 2 else blue)
    x, y = 18 + dx, 47 + dy
    draw.rectangle((x, y, x + 32, y + 12), fill=dark, outline=blue)
    draw.point((x + 2, y + 2), fill=(248, 81, 73, 255))
    draw.point((x + 4, y + 2), fill=(227, 179, 65, 255))
    for row in range(3):
        line_y = y + 4 + row * 3
        start = x + 3 + ((frame + row) % 3)
        length = 7 + ((frame * 3 + row * 5) % 14)
        draw.line((start, line_y, min(x + 28, start + length), line_y), fill=accent if row != 1 else blue)
    if frame % 2 == 0:
        draw.line((x + 27, y + 5, x + 27, y + 8), fill=(240, 246, 252, 255))
    draw.polygon(((x - 3, y + 14), (x + 35, y + 14), (x + 31, y + 11), (x + 1, y + 11)), fill=(48, 54, 61, 255))
    draw.line((x + 9, y + 13, x + 23, y + 13), fill=(125, 133, 144, 255))


def draw_researcher(draw, frame, dx, dy, accent):
    teal = (57, 197, 207, 255)
    glass_y = 35 + dy
    draw.rectangle((28 + dx, glass_y, 36 + dx, glass_y + 7), outline=teal)
    draw.rectangle((39 + dx, glass_y, 47 + dx, glass_y + 7), outline=teal)
    draw.line((36 + dx, glass_y + 2, 39 + dx, glass_y + 2), fill=teal)
    draw.point((30 + dx, glass_y + 1), fill=(199, 244, 255, 255))
    offset = (0, -1, 0, 1, 1, 0, -1, 0)[frame]
    x, y = 54 + dx, 29 + dy + offset
    draw.rectangle((x, y, x + 10, y + 10), fill=(7, 28, 36, 220), outline=teal)
    draw.rectangle((x + 2, y + 2, x + 8, y + 8), outline=(45, 112, 123, 255))
    draw.line((x + 1, y + 11, x - 4, y + 16), fill=teal, width=2)
    glint = frame % 4
    draw.line((x + 2 + glint, y + 2, x + 2 + glint, y + 5), fill=accent)
    draw.point((65 - frame % 3, 24 + frame % 2), fill=(126, 231, 135, 210))


def draw_reviewer(draw, frame, dx, dy, accent):
    orange = (240, 136, 62, 255)
    red = (248, 81, 73, 255)
    dark = (37, 19, 18, 255)
    press = (0, 0, 1, 2, 2, 1, 0, 0)[frame]
    x, y = 2 + dx, 40 + dy + press
    draw.rectangle((x + 3, y, x + 9, y + 3), fill=orange, outline=dark)
    draw.line((x + 6, y + 3, x + 6, y + 7), fill=orange, width=2)
    draw.rectangle((x, y + 7, x + 13, y + 11), fill=dark, outline=red)
    draw.line((x + 2, y + 12, x + 11, y + 12), fill=(109, 52, 45, 190))
    draw_check(draw, 51 + dx, 18 + dy, accent)
    status_x, status_y = ((56, 25), (58, 24), (60, 25), (61, 27), (60, 29), (58, 30), (56, 29), (55, 27))[frame]
    draw.point((status_x + dx, status_y + dy), fill=accent if frame % 2 else orange)
    if frame in (3, 4, 5):
        draw_check(draw, x + 3, y + 15, accent)
        draw.point((x + 14, y + 15), fill=accent)
        draw.point((x + 16, y + 13), fill=accent)


ACCESSORY_DRAWERS = {
    "planner": draw_planner,
    "coder": draw_coder,
    "researcher": draw_researcher,
    "reviewer": draw_reviewer,
}


def make_agent_frame(source, origin, role, index):
    dx = DRIFT_X[index]
    dy = BOB_Y[index]
    frame = Image.new("RGBA", LOGICAL_SIZE, (0, 0, 0, 0))
    draw = ImageDraw.Draw(frame)
    bubble_color = (*hex_color(ROLES[role]["color"]), 125)
    for bubble in range(2):
        x = 62 + bubble * 3 - (index + bubble * 2) % 3
        y = 12 + bubble * 7 - index % 2
        draw.rectangle((x, y, x + 1, y + 1), outline=bubble_color)
    whale = recolor_whale(source, ROLES[role]["color"])
    frame.alpha_composite(whale, (origin[0] + dx, origin[1] + dy))
    draw = ImageDraw.Draw(frame)
    ACCESSORY_DRAWERS[role](draw, index, dx, dy, (*hex_color(ROLES[role]["accent"]), 255))
    return frame.resize((LOGICAL_SIZE[0] * SPRITE_SCALE, LOGICAL_SIZE[1] * SPRITE_SCALE), Image.Resampling.NEAREST)


def make_background():
    randomizer = random.Random(0xD5A11)
    width, height = BACKGROUND_SIZE
    image = Image.new("RGB", BACKGROUND_SIZE)
    draw = ImageDraw.Draw(image)
    top = hex_color("0d1117")
    middle = hex_color("071421")
    bottom = hex_color("010409")
    for y in range(height):
        if y < height * 0.58:
            color = mix(top, middle, y / (height * 0.58))
        else:
            color = mix(middle, bottom, (y - height * 0.58) / (height * 0.42))
        draw.line((0, y, width, y), fill=color)

    draw.ellipse((68, 282, 202, 348), fill=(7, 20, 32))
    draw.polygon(((72, 297), (52, 282), (56, 305), (43, 319), (73, 321)), fill=(7, 20, 32))
    draw.ellipse((94, 323, 176, 346), fill=(7, 23, 35))
    draw.polygon(((135, 337), (158, 358), (120, 344)), fill=(6, 18, 29))
    draw.point((181, 304), fill=(24, 47, 62))
    draw.arc((170, 304, 190, 320), 20, 100, fill=(10, 28, 41))
    for x, y in ((191, 272), (198, 259), (194, 246)):
        draw.rectangle((x, y, x + 2, y + 2), outline=(20, 43, 59))

    star_colors = ((26, 43, 57), (33, 52, 70), (39, 65, 86), (48, 77, 102))
    for _ in range(108):
        x = randomizer.randrange(5, width - 5)
        y = randomizer.randrange(8, 470)
        color = randomizer.choice(star_colors)
        draw.point((x, y), fill=color)
        if randomizer.random() < 0.16:
            draw.point((x - 1, y), fill=color)
            draw.point((x + 1, y), fill=color)
            draw.point((x, y - 1), fill=color)
            draw.point((x, y + 1), fill=color)

    glyphs = tuple(GLYPHS)
    for _ in range(48):
        if randomizer.random() < 0.5:
            x = randomizer.randrange(5, 54)
        else:
            x = randomizer.randrange(218, 264)
        y = randomizer.randrange(24, 520)
        draw_glyph(draw, randomizer.choice(glyphs), x, y, randomizer.choice(((22, 43, 57), (26, 51, 66), (31, 57, 72))))

    for base_y, amplitude, color in ((92, 2, (20, 38, 52)), (188, 3, (17, 39, 55)), (388, 3, (15, 38, 54)), (474, 4, (15, 42, 60))):
        for x in range(0, width, 3):
            y = base_y + round(math.sin(x / 24 + base_y) * amplitude)
            draw.line((x, y, x + 1, y), fill=color)
            if x % 12 == 0:
                draw.point((x + 1, y + 2), fill=color)

    back_wave = [(x, 521 + round(math.sin(x / 21) * 5)) for x in range(width + 1)]
    draw.polygon(back_wave + [(width, height), (0, height)], fill=(3, 12, 22))
    front_wave = [(x, 557 + round(math.sin(x / 17 + 1.4) * 6)) for x in range(width + 1)]
    draw.polygon(front_wave + [(width, height), (0, height)], fill=(2, 9, 17))
    for x in range(0, width, 4):
        y = 521 + round(math.sin(x / 21) * 5)
        draw.line((x, y, x + 2, y), fill=(15, 39, 55))
        y = 557 + round(math.sin(x / 17 + 1.4) * 6)
        draw.line((x, y, x + 2, y), fill=(13, 34, 49))

    for _ in range(24):
        x = randomizer.randrange(width)
        y = randomizer.randrange(height)
        if image.getpixel((x, y)) in (top, middle, bottom):
            draw.point((x, y), fill=(12, 26, 38))

    image = image.quantize(colors=64, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE)
    return image.resize((width * BACKGROUND_SCALE, height * BACKGROUND_SCALE), Image.Resampling.NEAREST)


def generate(assets, output):
    pack, source_frames = load_source_frames(assets)
    output.mkdir(parents=True, exist_ok=True)
    background = make_background()
    background.save(output / "background.png", optimize=True)

    manifest = {
        "schema": 1,
        "generator": "make_agent_art.py",
        "source": {
            "pack": pack.get("id", "whale-girl"),
            "animation": "idle",
            "method": "local pixel recoloring with original accessories and work animation",
        },
        "logicalCanvas": {"width": LOGICAL_SIZE[0], "height": LOGICAL_SIZE[1]},
        "scale": SPRITE_SCALE,
        "spriteSize": {"width": LOGICAL_SIZE[0] * SPRITE_SCALE, "height": LOGICAL_SIZE[1] * SPRITE_SCALE},
        "background": {
            "file": "background.png",
            "width": BACKGROUND_SIZE[0] * BACKGROUND_SCALE,
            "height": BACKGROUND_SIZE[1] * BACKGROUND_SCALE,
            "logicalWidth": BACKGROUND_SIZE[0],
            "logicalHeight": BACKGROUND_SIZE[1],
            "scale": BACKGROUND_SCALE,
            "theme": "GitHub Dark pixel deep sea",
        },
        "animation": {
            "loop": True,
            "frameCount": 8,
            "frameDurationMs": FRAME_DURATION_MS,
            "totalDurationMs": FRAME_DURATION_MS * 8,
            "motion": "breathing, swimming bob and role-specific work actions",
        },
        "agents": {},
    }

    for role, definition in ROLES.items():
        role_directory = output / "agent-frames" / role
        role_directory.mkdir(parents=True, exist_ok=True)
        frame_paths = []
        for index, (source, origin) in enumerate(source_frames):
            frame = make_agent_frame(source, origin, role, index)
            relative_path = Path("agent-frames") / role / f"{index}.png"
            frame.save(output / relative_path, optimize=True)
            frame_paths.append(relative_path.as_posix())
        manifest["agents"][role] = {
            "label": definition["label"],
            "color": definition["color"],
            "accent": definition["accent"],
            "accessory": definition["accessory"],
            "frameDurationMs": FRAME_DURATION_MS,
            "frames": frame_paths,
        }

    manifest_path = output / "agent-art.json"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    generated = [output / "background.png", manifest_path]
    generated.extend(output / path for role in ROLES for path in manifest["agents"][role]["frames"])
    total_bytes = sum(path.stat().st_size for path in generated)
    print(f"Generated background, {len(ROLES) * 8} agent frames and agent-art.json in {output}")
    print(f"Sprites: {LOGICAL_SIZE[0]}x{LOGICAL_SIZE[1]} nearest-neighbor x{SPRITE_SCALE}; total: {total_bytes:,} bytes")


def main():
    parser = argparse.ArgumentParser(description="Generate original deep-sea art and derived whale agent animations")
    parser.add_argument("output", type=Path, help="Directory for background.png, agent-frames and agent-art.json")
    parser.add_argument("--assets", type=Path, default=DEFAULT_ASSETS, help="Installed .dsh-whale asset directory")
    args = parser.parse_args()
    generate(args.assets.expanduser().resolve(), args.output.expanduser().resolve())


if __name__ == "__main__":
    main()
