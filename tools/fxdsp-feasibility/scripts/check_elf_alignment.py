#!/usr/bin/env python3
"""Enforce Android 16 KiB ELF PT_LOAD alignment and page congruence.

Exits non-zero if:
- No PT_LOAD segments are found / output cannot be parsed.
- Any PT_LOAD segment alignment is < 16384 bytes (0x4000).
- Any PT_LOAD segment alignment is not a power of two.
- Any PT_LOAD segment violates (p_offset % 0x4000) == (p_vaddr % 0x4000).
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from pathlib import Path

REQUIRED_ALIGN = 16384  # 16 KiB (0x4000)

# Matches `readelf -l -W` single-line PT_LOAD format:
#   LOAD  0x000000 0x0000000000000000 0x0000000000000000 0x012345 0x012345 R E 0x4000
LOAD_LINE_RE = re.compile(
    r"^\s*LOAD\s+"
    r"(0x[0-9a-fA-F]+)\s+"  # p_offset
    r"(0x[0-9a-fA-F]+)\s+"  # p_vaddr
    r"(0x[0-9a-fA-F]+)\s+"  # p_paddr
    r"(0x[0-9a-fA-F]+)\s+"  # p_filesz
    r"(0x[0-9a-fA-F]+)\s+"  # p_memsz
    r"(.+?)\s+"             # flags (R, RW, R E, etc.)
    r"(0x[0-9a-fA-F]+)\s*$" # p_align
)


def parse_load_segments(readelf_output: str) -> list[tuple[int, int, int, str]]:
    segments: list[tuple[int, int, int, str]] = []
    for line in readelf_output.splitlines():
        m = LOAD_LINE_RE.match(line)
        if not m:
            continue
        offset = int(m.group(1), 16)
        vaddr = int(m.group(2), 16)
        flags = m.group(6).strip()
        align = int(m.group(7), 16)
        segments.append((offset, vaddr, align, flags))
    return segments


def verify_segments(segments: list[tuple[int, int, int, str]], required: int) -> list[str]:
    errors: list[str] = []
    if not segments:
        return ["No PT_LOAD segments found in readelf output."]

    for idx, (offset, vaddr, align, flags) in enumerate(segments):
        if align <= 0 or (align & (align - 1)) != 0:
            errors.append(f"LOAD[{idx}] ({flags}): invalid non-power-of-two align={hex(align)}")
            continue
        if align < required:
            errors.append(
                f"LOAD[{idx}] ({flags}): align={hex(align)} ({align}B) < required {hex(required)} ({required}B)"
            )
        if (offset % required) != (vaddr % required):
            errors.append(
                f"LOAD[{idx}] ({flags}): offset {hex(offset)} mod {hex(required)} != "
                f"vaddr {hex(vaddr)} mod {hex(required)}"
            )
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("elf_path", nargs="?", type=Path, help="Path to ELF shared library or binary")
    parser.add_argument("--readelf", default="readelf", help="readelf / llvm-readelf executable")
    parser.add_argument("--input-text", type=Path, help="Parse pre-captured `readelf -l -W` text instead")
    parser.add_argument("--min-align", type=int, default=REQUIRED_ALIGN, help="Minimum required align in bytes")
    args = parser.parse_args()

    if args.input_text is not None:
        text = args.input_text.read_text(encoding="utf-8")
        source_label = str(args.input_text)
    elif args.elf_path is not None:
        if not args.elf_path.is_file():
            print(f"ERROR: ELF file not found: {args.elf_path}", file=sys.stderr)
            return 2
        proc = subprocess.run(
            [args.readelf, "-l", "-W", str(args.elf_path)],
            capture_output=True,
            text=True,
            check=False,
        )
        if proc.returncode != 0:
            print(f"ERROR: {args.readelf} failed (rc={proc.returncode}): {proc.stderr}", file=sys.stderr)
            return 2
        text = proc.stdout
        source_label = str(args.elf_path)
    else:
        parser.error("Provide either elf_path or --input-text")
        return 2

    segments = parse_load_segments(text)
    print(f"ELF alignment check: {source_label} (min_align={hex(args.min_align)} / {args.min_align}B)")
    for idx, (offset, vaddr, align, flags) in enumerate(segments):
        print(f"  LOAD[{idx}] flags='{flags}' offset={hex(offset)} vaddr={hex(vaddr)} align={hex(align)}")

    errors = verify_segments(segments, args.min_align)
    if errors:
        print("\nFAIL — ELF 16 KiB alignment violations:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(f"\nPASS — All {len(segments)} PT_LOAD segment(s) satisfy >= {args.min_align}B alignment.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
