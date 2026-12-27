#!/usr/bin/env python3
"""Automated regression tests for check_elf_alignment.py (Stage 2.1.1)."""

from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parent
CHECK_SCRIPT = SCRIPTS_DIR / "check_elf_alignment.py"
sys.path.insert(0, str(SCRIPTS_DIR))

import check_elf_alignment as checker  # noqa: E402


def legacy_mod_16k_verify(segments: list[tuple[int, int, int, str]], required: int = 0x4000) -> list[str]:
    """Reproduces the defective Stage 2.1 check that only tested congruence mod 16 KiB."""
    errors: list[str] = []
    for idx, (offset, vaddr, align, flags) in enumerate(segments):
        if align <= 0 or (align & (align - 1)) != 0:
            errors.append(f"LOAD[{idx}] ({flags}): non-power-of-two")
            continue
        if align < required:
            errors.append(f"LOAD[{idx}] ({flags}): align < required")
        if (offset % required) != (vaddr % required):
            errors.append(f"LOAD[{idx}] ({flags}): mod 16k mismatch")
    return errors


class CheckElfAlignmentTests(unittest.TestCase):
    def _run_cli(self, content: str) -> subprocess.CompletedProcess[str]:
        with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8") as tmp:
            tmp.write(content)
            tmp_path = Path(tmp.name)
        try:
            return subprocess.run(
                [sys.executable, str(CHECK_SCRIPT), "--input-text", str(tmp_path)],
                capture_output=True,
                text=True,
                check=False,
            )
        finally:
            tmp_path.unlink(missing_ok=True)

    def test_1_valid_16k_aligned_segments(self) -> None:
        text = (
            "Program Headers:\n"
            "  Type           Offset   VirtAddr           PhysAddr           FileSiz  MemSiz   Flg Align\n"
            "  LOAD           0x000000 0x0000000000000000 0x0000000000000000 0x012340 0x012340 R E 0x4000\n"
            "  LOAD           0x014000 0x0000000000014000 0x0000000000014000 0x002000 0x004000 RW  0x4000\n"
            "  LOAD           0x018200 0x000000000001c200 0x000000000001c200 0x001000 0x001000 R   0x4000\n"
        )
        res = self._run_cli(text)
        self.assertEqual(res.returncode, 0, msg=res.stderr)
        self.assertIn("PASS — All 3 PT_LOAD segment(s)", res.stdout)

    def test_2_valid_alignment_greater_than_16k(self) -> None:
        text = (
            "Program Headers:\n"
            "  Type           Offset   VirtAddr           PhysAddr           FileSiz  MemSiz   Flg Align\n"
            "  LOAD           0x000000 0x0000000000000000 0x0000000000000000 0x012340 0x012340 R E 0x10000\n"
            "  LOAD           0x004000 0x0000000000014000 0x0000000000014000 0x002000 0x004000 RW  0x10000\n"
            "  LOAD           0x020000 0x0000000000040000 0x0000000000040000 0x001000 0x001000 R   0x20000\n"
        )
        res = self._run_cli(text)
        self.assertEqual(res.returncode, 0, msg=res.stderr)
        self.assertIn("PASS — All 3 PT_LOAD segment(s)", res.stdout)

    def test_3_alignment_below_16k_rejected(self) -> None:
        text = (
            "Program Headers:\n"
            "  Type           Offset   VirtAddr           PhysAddr           FileSiz  MemSiz   Flg Align\n"
            "  LOAD           0x000000 0x0000000000000000 0x0000000000000000 0x012340 0x012340 R E 0x1000\n"
        )
        res = self._run_cli(text)
        self.assertNotEqual(res.returncode, 0)
        self.assertIn("LOAD[0] (R E)", res.stderr)
        self.assertIn("p_align=0x1000 (4096B) < required 0x4000 (16384B)", res.stderr)

    def test_4_non_power_of_two_alignment_rejected(self) -> None:
        text = (
            "Program Headers:\n"
            "  Type           Offset   VirtAddr           PhysAddr           FileSiz  MemSiz   Flg Align\n"
            "  LOAD           0x000000 0x0000000000000000 0x0000000000000000 0x012340 0x012340 R E 0x6000\n"
            "  LOAD           0x010000 0x0000000000010000 0x0000000000010000 0x002000 0x002000 RW  0x0\n"
        )
        res = self._run_cli(text)
        self.assertNotEqual(res.returncode, 0)
        self.assertIn("LOAD[0] (R E): invalid non-power-of-two p_align=0x6000", res.stderr)
        self.assertIn("LOAD[1] (RW): invalid non-power-of-two p_align=0x0", res.stderr)

    def test_5_congruence_failure_mod_actual_align_even_when_mod_16k_passes(self) -> None:
        text = (
            "Program Headers:\n"
            "  Type           Offset   VirtAddr           PhysAddr           FileSiz  MemSiz   Flg Align\n"
            "  LOAD           0x004000 0x0000000000008000 0x0000000000008000 0x002000 0x002000 RW  0x10000\n"
        )
        # Prove the old modulo-16-KiB-only check would incorrectly accept this segment.
        segments = checker.parse_load_segments(text)
        self.assertEqual(len(segments), 1)
        offset, vaddr, align, _ = segments[0]
        self.assertEqual(offset % 0x4000, vaddr % 0x4000)
        self.assertNotEqual(offset % align, vaddr % align)
        self.assertEqual(legacy_mod_16k_verify(segments), [])

        # Confirm the corrected validator rejects it with offending segment and values.
        res = self._run_cli(text)
        self.assertNotEqual(res.returncode, 0)
        self.assertIn("LOAD[0] (RW)", res.stderr)
        self.assertIn("congruence failure modulo p_align=0x10000", res.stderr)
        self.assertIn("0x4000", res.stderr)
        self.assertIn("0x8000", res.stderr)

    def test_6_missing_pt_load_entries_rejected(self) -> None:
        headers_only = (
            "Program Headers:\n"
            "  Type           Offset   VirtAddr           PhysAddr           FileSiz  MemSiz   Flg Align\n"
            "  NOTE           0x000200 0x0000000000000200 0x0000000000000200 0x000024 0x000024 R   0x4\n"
        )
        for label, payload in [("empty", ""), ("headers_only", headers_only)]:
            with self.subTest(case=label):
                res = self._run_cli(payload)
                self.assertNotEqual(res.returncode, 0)
                self.assertIn("No PT_LOAD segments found", res.stderr)

    def test_7_malformed_program_header_output_rejected(self) -> None:
        cases = {
            "garbage_text": "not an elf program header dump\n12345\n",
            "truncated_load": (
                "Program Headers:\n"
                "  LOAD           0x000000 0x0000000000000000\n"
            ),
            "bad_hex_alongside_valid": (
                "Program Headers:\n"
                "  LOAD           0x000000 0x0000000000000000 0x0000000000000000 0x012340 0x012340 R E 0x4000\n"
                "  LOAD           0x014000 0x0000000000014000 0x0000000000014000 0x002000 0x004000 RW  NOTHEX\n"
            ),
            "invalid_flags": (
                "Program Headers:\n"
                "  LOAD           0x000000 0x0000000000000000 0x0000000000000000 0x012340 0x012340 XYZ 0x4000\n"
            ),
        }
        for label, payload in cases.items():
            with self.subTest(case=label):
                res = self._run_cli(payload)
                self.assertNotEqual(res.returncode, 0, msg=f"{label} unexpectedly passed")
                self.assertTrue(
                    "Malformed PT_LOAD" in res.stderr or "Unparseable ELF" in res.stderr,
                    msg=f"Unexpected stderr for {label}: {res.stderr}",
                )

    def test_real_host_elf_4k_rejected(self) -> None:
        host_bin = SCRIPTS_DIR.parent / "native" / "build-stage2" / "stage2_eq_tests"
        if not host_bin.is_file():
            self.skipTest(f"Host test binary not built at {host_bin}")
        res = subprocess.run(
            [sys.executable, str(CHECK_SCRIPT), str(host_bin)],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res.returncode, 0)
        self.assertIn("p_align=0x1000 (4096B) < required 0x4000 (16384B)", res.stderr)


if __name__ == "__main__":
    unittest.main()
