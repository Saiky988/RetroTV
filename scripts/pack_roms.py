#!/usr/bin/env python3
"""Scan app/src/main/assets/roms/<system>/, generate catalog.json, and enforce APK ROM budget."""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path

SYSTEM_EXTS = {
    "nes": {"nes", "fds", "unf", "unif"},
    "snes": {"sfc", "smc", "fig", "swc"},
    "n64": {"z64", "n64", "v64", "ndd"},
    "psx": {"chd", "pbp", "iso", "cue", "m3u", "ccd"},
    "genesis": {"md", "gen", "smd", "bin", "sms", "gg"},
    "gb": {"gb"},
    "gbc": {"gbc"},
    "gba": {"gba"},
    "nds": {"nds", "dsi"},
    "pce": {"pce"},
    "atari2600": {"a26"},
    "fbneo": {"neo"},
}


def format_title(stem: str) -> str:
    title = re.sub(r"\s*\([^)]*\)", "", stem)
    title = re.sub(r"\s*\[[^]]*]", "", title)
    title = title.replace("_", " ").replace("-", " ")
    title = re.sub(r"\s+", " ", title).strip()
    return title or stem


def inspect_zip_ext(zip_path: Path, valid_exts: set[str], sys_id: str) -> str | None:
    if sys_id == "fbneo":
        return "zip"
    try:
        with zipfile.ZipFile(zip_path, "r") as zf:
            for info in zf.infolist():
                if info.is_dir():
                    continue
                name = info.filename.rsplit("/", 1)[-1]
                ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
                if ext in valid_exts:
                    return ext
    except zipfile.BadZipFile:
        return None
    return None


def find_cover_asset(covers_dir: Path, game_id: str, stem: str) -> str | None:
    for base in (game_id, stem):
        for ext in ("png", "jpg", "jpeg", "webp"):
            candidate = covers_dir / f"{base}.{ext}"
            if candidate.is_file():
                return f"covers/{candidate.name}"
    return None


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--roms-dir",
        type=Path,
        default=Path(__file__).resolve().parent.parent / "app/src/main/assets/roms",
    )
    parser.add_argument("--warn-mb", type=float, default=150.0)
    parser.add_argument("--max-mb", type=float, default=180.0)
    parser.add_argument("--zip-raw", action="store_true", help="Compress raw ROMs into .zip in place")
    args = parser.parse_args()

    roms_dir: Path = args.roms_dir
    roms_dir.mkdir(parents=True, exist_ok=True)
    covers_dir = roms_dir.parent / "covers"

    metadata_path = roms_dir / "metadata.json"
    overrides: dict[str, dict] = {}
    if metadata_path.exists():
        overrides = json.loads(metadata_path.read_text(encoding="utf-8"))

    games = []
    per_system_bytes: dict[str, int] = {sys_id: 0 for sys_id in SYSTEM_EXTS}

    for sys_id, valid_exts in SYSTEM_EXTS.items():
        sys_dir = roms_dir / sys_id
        if not sys_dir.is_dir():
            continue
        for file_path in sorted(sys_dir.iterdir()):
            if not file_path.is_file():
                continue
            ext = file_path.suffix.lstrip(".").lower()
            if ext in valid_exts and args.zip_raw and sys_id not in ("psx", "fbneo"):
                zip_target = file_path.with_suffix(".zip")
                with zipfile.ZipFile(zip_target, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
                    zf.write(file_path, arcname=file_path.name)
                file_path.unlink()
                file_path = zip_target
                ext = "zip"

            if ext == "zip":
                entry_ext = inspect_zip_ext(file_path, valid_exts, sys_id)
                if not entry_ext:
                    print(f"[warn] Skipping {file_path}: no valid {sys_id} ROM inside zip")
                    continue
            elif ext in valid_exts:
                entry_ext = ext
            else:
                continue

            rel_key = f"{sys_id}/{file_path.name}"
            meta = overrides.get(rel_key, {})
            size_bytes = file_path.stat().st_size
            per_system_bytes[sys_id] += size_bytes

            gid = meta.get("id") or f"{sys_id}_{hashlib.sha1(rel_key.encode()).hexdigest()[:10]}"
            cover_asset = meta.get("coverAssetPath") or find_cover_asset(covers_dir, gid, file_path.stem)

            games.append(
                {
                    "id": gid,
                    "title": meta.get("title") or format_title(file_path.stem),
                    "system": sys_id,
                    "assetPath": f"roms/{rel_key}",
                    "entryExt": entry_ext,
                    "coverAssetPath": cover_asset,
                    "sizeBytes": size_bytes,
                    "players": int(meta.get("players", 1)),
                    "license": meta.get("license", ""),
                    "author": meta.get("author", ""),
                    "description": meta.get("description", ""),
                }
            )

    total_bytes = sum(per_system_bytes.values())
    total_mb = total_bytes / (1024 * 1024)

    manifest = {
        "version": 2,
        "generatedAt": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "totalBytes": total_bytes,
        "games": games,
    }
    catalog_path = roms_dir / "catalog.json"
    catalog_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    print(f"Generated {catalog_path} with {len(games)} games ({total_mb:.2f} MB total ROMs):")
    for sys_id, b in per_system_bytes.items():
        if b > 0:
            print(f"  - {sys_id:10s}: {b / (1024 * 1024):.2f} MB")

    if total_mb > args.max_mb:
        print(
            f"ERROR: Bundled ROMs ({total_mb:.2f} MB) exceed hard cap ({args.max_mb:.1f} MB)!",
            file=sys.stderr,
        )
        return 1
    if total_mb > args.warn_mb:
        print(
            f"WARNING: Bundled ROMs ({total_mb:.2f} MB) exceed target ({args.warn_mb:.1f} MB)."
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
