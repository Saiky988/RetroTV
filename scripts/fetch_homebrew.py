#!/usr/bin/env python3
"""Download legally redistributable open-source homebrew ROMs into assets/roms/."""

from __future__ import annotations

import json
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ROMS_DIR = ROOT / "app/src/main/assets/roms"

HOMEBREW_ITEMS = [
    {
        "system": "nes",
        "zipName": "nova_the_squirrel.zip",
        "entryName": "nova.nes",
        "url": "https://github.com/NovaSquirrel/NovaTheSquirrel/releases/download/v1.0.6a/nova.nes",
        "title": "Nova the Squirrel",
        "players": 1,
        "license": "GPL-3.0",
        "author": "NovaSquirrel",
        "repo": "https://github.com/NovaSquirrel/NovaTheSquirrel",
        "description": "Game platformer mã nguồn mở nổi tiếng trên NES (mỗi màn có cơ chế copy kỹ năng).",
    },
    {
        "system": "nes",
        "zipName": "8bit_table_tennis.zip",
        "entryName": "table_tennis_v1.0.nes",
        "url": "https://github.com/mike42/8bit-table-tennis/releases/download/v1.0/table_tennis_v1.0.nes",
        "title": "8-Bit Table Tennis",
        "players": 2,
        "license": "MIT",
        "author": "mike42",
        "repo": "https://github.com/mike42/8bit-table-tennis",
        "description": "Bóng bàn 2 người cổ điển trên NES — rất hợp test 2 tay cầm Flydigi Dune Fox / Xbox.",
    },
    {
        "system": "snes",
        "zipName": "gothicvania.zip",
        "entryName": "gothicvania.sfc",
        "url": "https://github.com/donth77/snes-homebrew/releases/download/v1.0.0/gothicvania.sfc",
        "title": "Gothicvania",
        "players": 1,
        "license": "MIT",
        "author": "donth77",
        "repo": "https://github.com/donth77/snes-homebrew",
        "description": "Game hành động platformer phong cách retro viết bằng C (PVSnesLib) cho SNES.",
    },
    {
        "system": "nes",
        "zipName": "240p_test_suite_nes.zip",
        "entryName": "240pee.nes",
        "url": "https://github.com/pinobatch/240p-test-mini/releases/download/v0.23/240pee.nes",
        "title": "240p Test Suite (NES)",
        "players": 1,
        "license": "GPL-2.0",
        "author": "pinobatch",
        "repo": "https://github.com/pinobatch/240p-test-mini",
        "description": "Công cụ căn chỉnh hình ảnh TV, màu sắc, độ trễ và test nút tay cầm.",
    },
    {
        "system": "gb",
        "zipName": "240p_test_suite_gb.zip",
        "entryName": "gb240p.gb",
        "url": "https://github.com/pinobatch/240p-test-mini/releases/download/v0.23/gb240p.gb",
        "title": "240p Test Suite (GB)",
        "players": 1,
        "license": "GPL-2.0",
        "author": "pinobatch",
        "repo": "https://github.com/pinobatch/240p-test-mini",
        "description": "Bản Game Boy của bộ kiểm tra hiển thị và độ phản hồi nút bấm.",
    },
    {
        "system": "gba",
        "zipName": "240p_test_suite_gba.zip",
        "entryName": "240pee_mb.gba",
        "url": "https://github.com/pinobatch/240p-test-mini/releases/download/v0.23/240pee_mb.gba",
        "title": "240p Test Suite (GBA)",
        "players": 1,
        "license": "GPL-2.0",
        "author": "pinobatch",
        "repo": "https://github.com/pinobatch/240p-test-mini",
        "description": "Bản Game Boy Advance của bộ kiểm tra màn hình và tay cầm.",
    },
]


def main() -> int:
    metadata: dict[str, dict] = {}
    license_lines = [
        "# Bundled Homebrew ROM Licenses",
        "",
        "All ROMs bundled in this public repository are legally redistributable",
        "open-source homebrew or utility ROMs from their official GitHub releases.",
        "No copyrighted commercial ROMs are included.",
        "",
        "| Game | System | Author | License | Source |",
        "| :--- | :--- | :--- | :--- | :--- |",
    ]

    for item in HOMEBREW_ITEMS:
        sys_dir = ROMS_DIR / item["system"]
        sys_dir.mkdir(parents=True, exist_ok=True)
        zip_path = sys_dir / item["zipName"]

        print(f"[fetch] {item['title']} <- {item['url']}")
        req = urllib.request.Request(item["url"], headers={"User-Agent": "RetroTV-Packager/1.0"})
        with urllib.request.urlopen(req, timeout=30) as resp:
            raw_bytes = resp.read()

        with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
            zf.writestr(item["entryName"], raw_bytes)

        rel_key = f"{item['system']}/{item['zipName']}"
        metadata[rel_key] = {
            "title": item["title"],
            "players": item["players"],
            "license": item["license"],
            "author": item["author"],
            "description": item["description"],
        }
        license_lines.append(
            f"| {item['title']} | {item['system'].upper()} | {item['author']} | {item['license']} | {item['repo']} |"
        )
        print(f"  -> {zip_path.relative_to(ROOT)} ({zip_path.stat().st_size} bytes zipped)")

    (ROMS_DIR / "metadata.json").write_text(
        json.dumps(metadata, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    (ROMS_DIR / "LICENSES.md").write_text("\n".join(license_lines) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
