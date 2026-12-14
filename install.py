#!/usr/bin/env python3
import argparse
import hashlib
import json
import shutil
import subprocess
import sys
import time
from pathlib import Path
from urllib.error import URLError
from urllib.request import Request, urlopen

DSH_GO_COMMIT = "a7f5d500f4e2ca24317b3eba840c9b19dc9499b5"
DSH_GO_ROOT = f"https://raw.githubusercontent.com/ccch1mneyyy/dsh-Go/{DSH_GO_COMMIT}/app/assets/pets/whale-girl"
ZPIX_URL = "https://github.com/SolidZORO/zpix-pixel-font/releases/download/v3.1.11/zpix.ttf"
ZPIX_SHA256 = "ed39f02845e8c0b8cdba275432250fb03e8528826f058bc151753bd62b44b744"


def download(url, destination):
    request = Request(url, headers={"User-Agent": "dsh-whale-widget-installer"})
    for attempt in range(3):
        try:
            with urlopen(request, timeout=90) as response:
                data = response.read()
            temporary = destination.with_suffix(destination.suffix + ".part")
            temporary.write_bytes(data)
            temporary.replace(destination)
            return data
        except (URLError, TimeoutError):
            if attempt == 2:
                raise
            time.sleep(2 ** attempt)
    raise AssertionError("unreachable")


def main():
    parser = argparse.ArgumentParser(description="Install the DSH whale Omalauncher face")
    parser.add_argument("--dest", type=Path, default=Path.home() / ".config/omalauncher/widgets")
    parser.add_argument("--apk", type=Path, help="Copy a built controller APK to Android Download")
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

    pack = json.loads(download(f"{DSH_GO_ROOT}/pack.json", assets / "pack.json"))
    animations = pack["animations"]
    for name, animation in animations.items():
        download(f"{DSH_GO_ROOT}/{animation['sheet']}", assets / animation["sheet"])
    font = assets / "zpix.ttf"
    download(ZPIX_URL, font)
    if hashlib.sha256(font.read_bytes()).hexdigest() != ZPIX_SHA256:
        raise SystemExit("Zpix download failed its SHA-256 check")

    total = 0
    for name, animation in animations.items():
        width = animation["frameW"]
        height = animation["frameH"]
        columns = animation["cols"]
        sheet = Image.open(assets / animation["sheet"])
        count = max(frame["i"] for frame in animation["frames"]) + 1
        for index in range(count):
            x = (index % columns) * width
            y = (index // columns) * height
            frame = sheet.crop((x, y, x + width, y + height))
            frame = frame.resize((width * 8, height * 8), Image.Resampling.NEAREST)
            frame.save(frames / f"{name}-{index}.png", optimize=True)
        total += count

    subprocess.run([sys.executable, str(source / "make_agent_art.py"), str(assets), "--assets", str(assets)], check=True)

    node_version = subprocess.run(["node", "-p", "process.versions.node"], check=True, capture_output=True, text=True).stdout.strip()
    if int(node_version.split(".", 1)[0]) < 24:
        raise SystemExit(f"OAR backend requires Node.js 24+; found {node_version}")
    oar_source = source / "oar-backend"
    oar_destination = assets / "oar"
    oar_destination.mkdir(parents=True, exist_ok=True)
    for name in ("backend.mjs", "host.mjs", "package.json", "package-lock.json"):
        shutil.copy2(oar_source / name, oar_destination / name)
    subprocess.run(["npm", "ci", "--omit=dev", "--no-audit", "--no-fund"], cwd=oar_destination, check=True)

    for name in ("80-dsh-whale.owl", "dsh-whale-bridge.py", "dsh-whale-phone-policy.mjs"):
        shutil.copy2(source / name, destination / name)
    print(f"Installed the face, bridge, OAR backend manager, font, background, 32 agent frames and {total} high-resolution frames in {destination}")
    built_apk = source / "android-controller/app/build/outputs/apk/debug/app-debug.apk"
    apk = args.apk.expanduser().resolve() if args.apk else built_apk
    if args.apk and not apk.is_file():
        raise SystemExit(f"APK not found: {apk}")
    if apk.is_file():
        download_dir = Path("/sdcard/Download")
        download_dir.mkdir(parents=True, exist_ok=True)
        target = download_dir / "dsh-whale-controller.apk"
        shutil.copy2(apk, target)
        print(f"Controller APK copied to {target}")


if __name__ == "__main__":
    main()
