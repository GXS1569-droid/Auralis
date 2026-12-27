#!/usr/bin/env python3
"""Fetch only the pinned FXDSP BiquadFilter subset and verify SHA-256 digests.

Upstream repository: https://github.com/kdrag0n/fxdsp
Pinned commit:       8e821816e1ccfeb92e6211c47d8b7b8f6e0da4c3
License:             MIT (Copyright (c) 2021-2022 Danny Lin <danny@kdrag0n.dev>)

Uses only the Python 3 standard library. Does NOT download Oboe, BoringSSL,
Boost, KissFFT, FIR/convolver sources, or JNI/sink components.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
import urllib.error
import urllib.request
from pathlib import Path

MANIFEST_REL = Path("third_party/fxdsp/MANIFEST.json")
RAW_BASE = "https://raw.githubusercontent.com/{repo}/{revision}/{path}"


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_existing(dest_root: Path, entry: dict) -> bool:
    target = dest_root / entry["path"]
    if not target.is_file():
        return False
    digest = sha256_bytes(target.read_bytes())
    return digest == entry["sha256"]


def fetch_file(repo: str, revision: str, rel_path: str, timeout: int = 30) -> bytes:
    url = RAW_BASE.format(repo=repo, revision=revision, path=rel_path)
    req = urllib.request.Request(
        url,
        headers={"User-Agent": "auralis-fxdsp-feasibility-fetcher/1.0"},
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        if resp.status != 200:
            raise RuntimeError(f"HTTP {resp.status} fetching {url}")
        return resp.read()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--project-dir",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="Path to tools/fxdsp-feasibility",
    )
    parser.add_argument(
        "--verify-only",
        action="store_true",
        help="Verify already-fetched files without accessing the network",
    )
    parser.add_argument(
        "--force",
        action="store_true",
        help="Re-download all files even if local checksums match",
    )
    args = parser.parse_args()

    project_dir = args.project_dir.resolve()
    manifest_path = project_dir / MANIFEST_REL
    if not manifest_path.is_file():
        print(f"ERROR: Manifest not found at {manifest_path}", file=sys.stderr)
        return 1

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    repo = manifest["repository_slug"]
    revision = manifest["revision"]
    dest_root = manifest_path.parent

    if len(revision) != 40 or not all(c in "0123456789abcdef" for c in revision):
        print(f"ERROR: Invalid pinned commit SHA: {revision}", file=sys.stderr)
        return 1

    failures: list[str] = []
    for entry in manifest["files"]:
        rel_path = entry["path"]
        expected_sha = entry["sha256"]
        expected_bytes = entry["bytes"]
        target = dest_root / rel_path

        if not args.force and verify_existing(dest_root, entry):
            print(f"[OK] {rel_path} (cached, sha256={expected_sha[:12]}...)")
            continue

        if args.verify_only:
            failures.append(f"{rel_path}: missing or checksum mismatch")
            print(f"[FAIL] {rel_path}: missing or checksum mismatch", file=sys.stderr)
            continue

        try:
            data = fetch_file(repo, revision, rel_path)
        except (urllib.error.URLError, RuntimeError, TimeoutError) as exc:
            failures.append(f"{rel_path}: download failed ({exc})")
            print(f"[FAIL] {rel_path}: {exc}", file=sys.stderr)
            continue

        actual_sha = sha256_bytes(data)
        if actual_sha != expected_sha or len(data) != expected_bytes:
            failures.append(
                f"{rel_path}: integrity mismatch "
                f"(expected {expected_sha}/{expected_bytes}B, got {actual_sha}/{len(data)}B)"
            )
            print(
                f"[FAIL] {rel_path}: SHA-256 or size mismatch!\n"
                f"  expected: {expected_sha} ({expected_bytes} bytes)\n"
                f"  actual:   {actual_sha} ({len(data)} bytes)",
                file=sys.stderr,
            )
            continue

        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        print(f"[FETCHED] {rel_path} ({len(data)}B, sha256={actual_sha[:12]}...)")

    if failures:
        print(f"\nFAILED ({len(failures)} error(s)).", file=sys.stderr)
        return 1

    print(
        f"\nAll {len(manifest['files'])} pinned FXDSP files verified "
        f"at revision {revision}."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
