#!/usr/bin/env python3
import argparse
import hashlib
import shutil
from pathlib import Path
from urllib.request import Request, urlopen

DSH_GO_COMMIT = "af88cdd9c2ae4ad9a1baee61945eaed7d75a2139"
DSH_GO_ROOT = f"https://raw.githubusercontent.com/ccch1mneyyy/dsh-Go/{DSH_GO_COMMIT}/app/assets/pets/whale-girl"
ZPIX_URL = "https://github.com/SolidZORO/zpix-pixel-font/releases/download/v3.1.11/zpix.ttf"
ZPIX_SHA256 = "ed39f02845e8c0b8cdba275432250fb03e8528826f058bc151753bd62b44b744"
SPECS = {
    "idle": (52, 49, 13),
    "thinking": (55, 60, 16),
    "typing": (53, 57, 14),
    "building": (63, 59, 24),
    "music": (55, 50, 8),
    "conducting": (68, 60, 12),
    "happy": (59, 55, 11),
    "notification": (52, 52, 7),
    "error": (57, 57, 10),
    "compacting": (66, 59, 10),
    "sleeping": (51, 57, 6),
    "waking": (55, 50, 10),
}


def download(url, destination):
    request = Request(url, headers={"User-Agent": "dsh-whale-widget-installer"})
    with urlopen(request, timeout=90) as response:
        data = response.read()
    temporary = destination.with_suffix(destination.suffix + ".part")
    temporary.write_bytes(data)
    temporary.replace(destination)


def main():
    parser = argparse.ArgumentParser(description="Install the DSH whale Omalauncher face")
    parser.add_argument("--dest", type=Path, default=Path.home() / ".config/omalauncher/widgets")
    args = parser.parse_args()
    try:
        from PIL import Image
    except ImportError:
        raise SystemExit("Install Pillow first: pacman -S --needed python python-pillow") from None

    source = Path(__file__).resolve().parent
    destination = args.dest.expanduser().resolve()
    assets = destination / ".dsh-whale"
    frames = assets / "frames"
    frames.mkdir(parents=True, exist_ok=True)

    for name in SPECS:
        download(f"{DSH_GO_ROOT}/{name}.png", assets / f"{name}.png")
    font = assets / "zpix.ttf"
    download(ZPIX_URL, font)
    if hashlib.sha256(font.read_bytes()).hexdigest() != ZPIX_SHA256:
        raise SystemExit("Zpix download failed its SHA-256 check")

    for name, (width, height, count) in SPECS.items():
        sheet = Image.open(assets / f"{name}.png")
        for index in range(count):
            frame = sheet.crop((index * width, 0, (index + 1) * width, height))
            frame = frame.resize((width * 8, height * 8), Image.Resampling.NEAREST)
            frame.save(frames / f"{name}-{index}.png", optimize=True)

    for name in ("80-dsh-whale.owl", "dsh-whale-bridge.py"):
        shutil.copy2(source / name, destination / name)
    print(f"Installed the face, bridge, font and 141 high-resolution frames in {destination}")


if __name__ == "__main__":
    main()
