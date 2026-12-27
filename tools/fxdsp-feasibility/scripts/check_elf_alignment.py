#!/usr/bin/env python3
"""Enforce Android 16 KiB ELF PT_LOAD alignment and segment congruence.

Exits non-zero if:
- Program-header output is malformed, unparseable, or contains no PT_LOAD segments.
- Any PT_LOAD segment alignment is not a positive power of two.
- Any PT_LOAD segment alignment is < 16384 bytes (0x4000).
- Any PT_LOAD segment violates (p_offset % p_align) == (p_vaddr % p_align).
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
    r"(0x[0-9a-fA-F]+)\s+"       # p_offset
    r"(0x[0-9a-fA-F]+)\s+"       # p_vaddr
    r"(0x[0-9a-fA-F]+)\s+"       # p_paddr
    r"(0x[0-9a-fA-F]+)\s+"       # p_filesz
    r"(0x[0-9a-fA-F]+)\s+"       # p_memsz
    r"([RWE](?: ?[RWE])*)\s+"    # flags (R, RW, R E, RWE, etc.)
    r"(0x[0-9a-fA-F]+)\s*$"      # p_align
)

# Detects any line attempting to represent a PT_LOAD program header entry.
LOAD_PREFIX_RE = re.compile(r"^\s*LOAD(?:\s|$)")


def is_power_of_two(value: int) -> bool:
    return value > 0 and (value & (value - 1)) == 0


def parse_load_segments(readelf_output: str) -> list[tuple[int, int, int, str]]:
    """Parse PT_LOAD rows from `readelf -l -W` output.

    Raises ValueError on malformed PT_LOAD lines or unrecognized non-empty output
    lacking a valid `Program Headers:` section.
    """
    segments: list[tuple[int, int, int, str]] = []
    malformed_lines: list[str] = []

    for lineno, line in enumerate(readelf_output.splitlines(), start=1):
        if not LOAD_PREFIX_RE.match(line):
            continue
        m = LOAD_LINE_RE.match(line)
        if not m:
            malformed_lines.append(f"line {lineno}: {line.strip()!r}")
            continue
        offset = int(m.group(1), 16)
        vaddr = int(m.group(2), 16)
        flags = m.group(6).strip()
        align = int(m.group(7), 16)
        segments.append((offset, vaddr, align, flags))

    if malformed_lines:
        details = "; ".join(malformed_lines)
        raise ValueError(f"Malformed PT_LOAD program-header entry detected: {details}")

    if not segments and readelf_output.strip() and "Program Headers:" not in readelf_output:
        raise ValueError("Unparseable ELF program-header output (missing 'Program Headers:' section).")

    return segments


def verify_segments(segments: list[tuple[int, int, int, str]], required: int) -> list[str]:
    if not is_power_of_two(required):
        return [f"Invalid required minimum alignment {hex(required)} ({required}B): must be a positive power of two."]

    if not segments:
        return ["No PT_LOAD segments found in readelf output."]

    errors: list[str] = []
    for idx, (offset, vaddr, align, flags) in enumerate(segments):
        if not is_power_of_two(align):
            errors.append(
                f"LOAD[{idx}] ({flags}): invalid non-power-of-two p_align={hex(align)} ({align}B) "
                f"[p_offset={hex(offset)}, p_vaddr={hex(vaddr)}]"
            )
            continue

        if align < required:
            errors.append(
                f"LOAD[{idx}] ({flags}): p_align={hex(align)} ({align}B) < required "
                f"{hex(required)} ({required}B) [p_offset={hex(offset)}, p_vaddr={hex(vaddr)}]"
            )

        offset_mod = offset % align
        vaddr_mod = vaddr % align
        if offset_mod != vaddr_mod:
            errors.append(
                f"LOAD[{idx}] ({flags}): congruence failure modulo p_align={hex(align)}: "
                f"p_offset {hex(offset)} % {hex(align)} = {hex(offset_mod)} != "
                f"p_vaddr {hex(vaddr)} % {hex(align)} = {hex(vaddr_mod)}"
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
        if not args.input_text.is_file():
            print(f"ERROR: Input text file not found: {args.input_text}", file=sys.stderr)
            return 2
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

    try:
        segments = parse_load_segments(text)
    except ValueError as exc:
        print(f"ELF alignment check: {source_label} (min_align={hex(args.min_align)} / {args.min_align}B)")
        print(f"\nFAIL — {exc}", file=sys.stderr)
        return 1

    print(f"ELF alignment check: {source_label} (min_align={hex(args.min_align)} / {args.min_align}B)")
    for idx, (offset, vaddr, align, flags) in enumerate(segments):
        print(f"  LOAD[{idx}] flags='{flags}' p_offset={hex(offset)} p_vaddr={hex(vaddr)} p_align={hex(align)}")

    errors = verify_segments(segments, args.min_align)
    if errors:
        print("\nFAIL — ELF 16 KiB alignment violations:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(
        f"\nPASS — All {len(segments)} PT_LOAD segment(s) satisfy power-of-two "
        f"p_align >= {hex(args.min_align)} ({args.min_align}B) and modulo p_align congruence."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
