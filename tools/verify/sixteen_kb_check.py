#!/usr/bin/env python3
"""16 KB page-size checker for Android APK/AAR artifacts.

Checks the two independent properties Android requires for 16 KB page
support:

1. ELF ``PT_LOAD`` alignment (the loader requirement). Every native ``.so``
   inside an APK or AAR is parsed directly from its ELF header and program
   headers (ELF32/ELF64, little- or big-endian). Each ``PT_LOAD`` segment's
   ``p_align`` is printed and anything below 16 KB is flagged. 32-bit ABIs
   (armeabi-v7a, x86) are reported as warnings by default because 16 KB-page
   Android devices are 64-bit only; ``--strict`` turns them into failures.

2. APK ZIP entry alignment. For every ZIP entry the data offset is computed
   from the local file header (``header offset + 30 + name length + extra
   length``) and reported modulo 16 KB and 4 KB. Unaligned ``.so`` entries are
   failures because the dynamic linker maps them straight out of the APK.

Standard library only: argparse, dataclasses, pathlib, struct, sys, zipfile.

Usage:
  python tools/verify/sixteen_kb_check.py app/build/outputs/apk/debug/app-debug.apk
  python tools/verify/sixteen_kb_check.py app-debug.apk geckoview.aar --all-entries
  python tools/verify/sixteen_kb_check.py app-debug.apk --strict

Exit codes:
  0  every checked property passed (32-bit warnings allowed unless --strict)
  1  at least one failure (64-bit ELF p_align < 16 KB, unaligned .so entry,
     unreadable native library, or any warning with --strict)
  2  usage error or unreadable artifact
"""

from __future__ import annotations

import argparse
import struct
import sys
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

PT_LOAD = 1
DEFAULT_THRESHOLD = 16384
SECONDARY_THRESHOLD = 4096

ELF_CLASS_NAMES = {1: "ELF32", 2: "ELF64"}
MACHINE_NAMES = {
    3: "x86",
    8: "mips",
    10: "mips64",
    40: "arm",
    62: "x86_64",
    183: "arm64",
    243: "riscv64",
}
KNOWN_ABIS = {
    "armeabi",
    "armeabi-v7a",
    "arm64-v8a",
    "x86",
    "x86_64",
    "mips",
    "mips64",
    "riscv64",
}
SIXTY_FOUR_BIT_ABIS = {"arm64-v8a", "x86_64", "mips64", "riscv64"}


# --------------------------------------------------------------------------- ELF


@dataclass
class ElfInfo:
    elf_class: int
    endian: str
    machine: int
    load_aligns: list[int] = field(default_factory=list)

    @property
    def class_name(self) -> str:
        return ELF_CLASS_NAMES[self.elf_class]

    @property
    def machine_name(self) -> str:
        return MACHINE_NAMES.get(self.machine, f"machine-{self.machine}")

    @property
    def min_align(self) -> int:
        return min(self.load_aligns)


def parse_elf_load_aligns(stream) -> ElfInfo:
    """Parse an ELF header + program header table and return PT_LOAD p_aligns.

    ``stream`` only needs ``read`` and ``seek``; nothing past the program
    header table is consumed, so multi-hundred-MB libraries are cheap to scan.
    """
    ident = stream.read(16)
    if len(ident) < 16 or ident[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    elf_class, data_encoding = ident[4], ident[5]
    if elf_class not in ELF_CLASS_NAMES:
        raise ValueError(f"unsupported ELF class {elf_class}")
    if data_encoding not in (1, 2):
        raise ValueError(f"unsupported ELF data encoding {data_encoding}")
    endian = "<" if data_encoding == 1 else ">"
    endian_name = "little" if data_encoding == 1 else "big"

    if elf_class == 1:  # ELF32, 52-byte header
        rest = stream.read(36)
        if len(rest) < 36:
            raise ValueError("truncated ELF32 header")
        (machine,) = struct.unpack(endian + "H", rest[2:4])
        (phoff,) = struct.unpack(endian + "I", rest[12:16])
        phentsize, phnum = struct.unpack(endian + "HH", rest[26:30])
        program_header_size, align_offset, align_format = 32, 28, "I"
    else:  # ELF64, 64-byte header
        rest = stream.read(48)
        if len(rest) < 48:
            raise ValueError("truncated ELF64 header")
        (machine,) = struct.unpack(endian + "H", rest[2:4])
        (phoff,) = struct.unpack(endian + "Q", rest[16:24])
        phentsize, phnum = struct.unpack(endian + "HH", rest[38:42])
        program_header_size, align_offset, align_format = 56, 48, "Q"

    if phnum == 0:
        raise ValueError("no program headers")
    if phnum > 1024:
        raise ValueError(f"implausible program header count {phnum}")
    if phentsize < program_header_size:
        raise ValueError(
            f"program header entry size {phentsize} < {program_header_size}"
        )

    try:
        stream.seek(phoff)
    except (AttributeError, OSError) as exc:
        raise ValueError("stream is not seekable") from exc
    table = stream.read(phnum * phentsize)
    if len(table) < phnum * phentsize:
        raise ValueError("truncated program header table")

    align_size = struct.calcsize(align_format)
    aligns: list[int] = []
    for index in range(phnum):
        base = index * phentsize
        (p_type,) = struct.unpack(endian + "I", table[base : base + 4])
        if p_type != PT_LOAD:
            continue
        (p_align,) = struct.unpack(
            endian + align_format,
            table[base + align_offset : base + align_offset + align_size],
        )
        aligns.append(p_align)
    if not aligns:
        raise ValueError("no PT_LOAD segments")
    return ElfInfo(
        elf_class=elf_class,
        endian=endian_name,
        machine=machine,
        load_aligns=aligns,
    )


# --------------------------------------------------------------------------- ZIP


@dataclass
class EntryAlignment:
    name: str
    data_offset: int
    is_native: bool
    compressed: bool


@dataclass
class LibraryResult:
    container: Path
    entry: str
    abi: str | None
    info: ElfInfo | None = None
    error: str | None = None
    compressed: bool = False

    @property
    def is_sixty_four_bit(self) -> bool:
        if self.abi is not None:
            return self.abi in SIXTY_FOUR_BIT_ABIS
        return self.info is not None and self.info.elf_class == 2


def abi_of(entry_name: str) -> str | None:
    """Return the ABI directory (arm64-v8a, x86_64, ...) found in a path."""
    for part in entry_name.split("/"):
        if part in KNOWN_ABIS:
            return part
    return None


def scan_archive(path: Path) -> tuple[list[EntryAlignment], list[LibraryResult]]:
    """Compute data offsets for every entry and ELF alignment for every .so."""
    entries: list[EntryAlignment] = []
    libraries: list[LibraryResult] = []
    with zipfile.ZipFile(path) as archive, open(path, "rb") as raw:
        for info in archive.infolist():
            raw.seek(info.header_offset)
            local = raw.read(30)
            if len(local) < 30 or local[:4] != b"PK\x03\x04":
                raise ValueError(f"bad local file header for {info.filename!r}")
            name_len, extra_len = struct.unpack("<HH", local[26:30])
            data_offset = info.header_offset + 30 + name_len + extra_len
            is_native = info.filename.lower().endswith(".so")
            compressed = info.compress_type != zipfile.ZIP_STORED
            entries.append(
                EntryAlignment(
                    name=info.filename,
                    data_offset=data_offset,
                    is_native=is_native,
                    compressed=compressed,
                )
            )
            if not is_native:
                continue
            result = LibraryResult(
                container=path,
                entry=info.filename,
                abi=abi_of(info.filename),
                compressed=compressed,
            )
            try:
                with archive.open(info) as stream:
                    result.info = parse_elf_load_aligns(stream)
            except Exception as exc:  # one bad library must not abort the scan
                result.error = f"{type(exc).__name__}: {exc}" if not isinstance(
                    exc, ValueError
                ) else str(exc)
            libraries.append(result)
    return entries, libraries


# -------------------------------------------------------------------------- report


def _align_word(value: int, threshold: int) -> str:
    return "aligned" if value % threshold == 0 else f"mod={value % threshold}"


def report_zip(path: Path, entries: list[EntryAlignment], threshold: int,
               all_entries: bool) -> tuple[int, int, int, int]:
    """Print ZIP alignment. Returns (failures, so_total, so_aligned, entries)."""
    native = [entry for entry in entries if entry.is_native]
    aligned_16k = sum(1 for entry in entries if entry.data_offset % threshold == 0)
    aligned_4k = sum(
        1 for entry in entries if entry.data_offset % SECONDARY_THRESHOLD == 0
    )
    stored = [entry for entry in entries if not entry.compressed]
    aligned_4b = sum(1 for entry in stored if entry.data_offset % 4 == 0)
    so_aligned_16k = sum(
        1 for entry in native if entry.data_offset % threshold == 0
    )
    so_aligned_4k = sum(
        1 for entry in native if entry.data_offset % SECONDARY_THRESHOLD == 0
    )

    print(f"\n== APK ZIP entry alignment: {path.name} ==")
    print(f"entries={len(entries)}  native .so={len(native)}")
    print(
        f"all entries      : {threshold} B aligned {aligned_16k}/{len(entries)}"
        f"  |  {SECONDARY_THRESHOLD} B aligned {aligned_4k}/{len(entries)}"
        f"  |  stored 4 B aligned {aligned_4b}/{len(stored)}"
    )
    print(
        f"native .so       : {threshold} B aligned {so_aligned_16k}/{len(native)}"
        f"  |  {SECONDARY_THRESHOLD} B aligned {so_aligned_4k}/{len(native)}"
    )

    failures = 0
    for entry in entries:
        if not entry.is_native and not all_entries:
            continue
        ok_16k = entry.data_offset % threshold == 0
        ok_4k = entry.data_offset % SECONDARY_THRESHOLD == 0
        if entry.is_native:
            marker = "OK  " if ok_16k else "FAIL"
            if not ok_16k:
                failures += 1
        else:
            marker = "OK  " if ok_16k else "----"
        note = " (compressed)" if entry.compressed else ""
        print(
            f"  [{marker}] {entry.name:<48}"
            f" offset={entry.data_offset:<12}"
            f" %{threshold}={entry.data_offset % threshold:<5}"
            f" %{SECONDARY_THRESHOLD}={entry.data_offset % SECONDARY_THRESHOLD:<4}"
            f" [{_align_word(entry.data_offset, threshold)}/"
            f"{_align_word(entry.data_offset, SECONDARY_THRESHOLD)}]{note}"
        )
    if not all_entries:
        hidden = len(entries) - len(native)
        print(f"  ({hidden} non-.so entries summarised above; --all-entries prints each)")
    return failures, len(native), so_aligned_16k, len(entries)


def report_elf(path: Path, libraries: list[LibraryResult], threshold: int,
               strict: bool) -> tuple[int, int, int, list[int], list[int]]:
    """Print ELF PT_LOAD alignment.

    Returns (failures, 64-bit count, 32-bit count, 64-bit min aligns,
    32-bit min aligns).
    """
    print(f"\n== ELF PT_LOAD alignment: {path.name} ==")
    failures = 0
    sixty_four_aligns: list[int] = []
    thirty_two_aligns: list[int] = []
    per_abi: dict[str, list[LibraryResult]] = {}
    for library in libraries:
        per_abi.setdefault(library.abi or "unknown", []).append(library)

    for library in libraries:
        label = library.entry
        if library.error is not None:
            print(f"  [ERROR] {label:<48} {library.error}")
            failures += 1
            continue
        assert library.info is not None
        info = library.info
        aligns = ",".join(str(align) for align in info.load_aligns)
        below = info.min_align < threshold
        if library.is_sixty_four_bit:
            sixty_four_aligns.append(info.min_align)
            if below:
                marker = "FAIL"
                failures += 1
            else:
                marker = "OK  "
        else:
            thirty_two_aligns.append(info.min_align)
            if below:
                marker = "WARN"
                if strict:
                    failures += 1
            else:
                marker = "OK  "
        abi = library.abi or "unknown"
        note = ""
        if not library.is_sixty_four_bit and below:
            note = " (32-bit ABI)"
        if library.compressed:
            note += " (compressed)"
        print(
            f"  [{marker}] {label:<48} {info.class_name} {info.machine_name:<7}"
            f" PT_LOAD p_align=[{aligns}] min={info.min_align}{note}"
        )

    if per_abi:
        print("ABI summary:")
        for abi in sorted(per_abi):
            group = per_abi[abi]
            errors = sum(1 for library in group if library.error is not None)
            mins = [
                library.info.min_align
                for library in group
                if library.info is not None
            ]
            min_text = str(min(mins)) if mins else "n/a"
            bits = "64-bit" if abi in SIXTY_FOUR_BIT_ABIS else "32-bit"
            print(
                f"  {abi:<12} {bits:<7} libs={len(group):<3}"
                f" min p_align={min_text}"
                + (f" errors={errors}" if errors else "")
            )
    return failures, len(sixty_four_aligns), len(thirty_two_aligns), \
        sixty_four_aligns, thirty_two_aligns


# --------------------------------------------------------------------------- main


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="sixteen_kb_check.py",
        description=(
            "Check ELF PT_LOAD and APK ZIP alignment for 16 KB page-size support."
        ),
        epilog=(
            "Exit codes: 0 pass, 1 failure, 2 usage/unreadable artifact. "
            "32-bit ABI ELF alignment is a warning unless --strict is given."
        ),
    )
    parser.add_argument(
        "artifacts",
        nargs="+",
        metavar="APK_OR_AAR",
        help="APK and/or AAR files to scan (detected by extension)",
    )
    parser.add_argument(
        "--threshold",
        type=int,
        default=DEFAULT_THRESHOLD,
        help=f"page-size alignment threshold in bytes (default {DEFAULT_THRESHOLD})",
    )
    parser.add_argument(
        "--all-entries",
        action="store_true",
        help="print alignment for every ZIP entry, not only native .so entries",
    )
    parser.add_argument(
        "--strict",
        action="store_true",
        help="treat 32-bit ABI ELF warnings as failures",
    )
    args = parser.parse_args(argv)

    if args.threshold <= 0:
        parser.error("--threshold must be positive")

    all_failures = 0
    all_sixty_four: list[int] = []
    all_thirty_two: list[int] = []
    so_total = so_aligned = 0
    apk_count = 0

    for artifact_arg in args.artifacts:
        artifact = Path(artifact_arg)
        if not artifact.is_file():
            print(f"error: not a file: {artifact}", file=sys.stderr)
            return 2
        if artifact.suffix.lower() not in (".apk", ".aar"):
            print(
                f"error: expected a .apk or .aar file: {artifact}",
                file=sys.stderr,
            )
            return 2
        try:
            entries, libraries = scan_archive(artifact)
        except (OSError, zipfile.BadZipFile, ValueError) as exc:
            print(f"error: cannot read {artifact}: {exc}", file=sys.stderr)
            return 2

        if artifact.suffix.lower() == ".apk":
            apk_count += 1
            failures, native_total, native_aligned, _ = report_zip(
                artifact, entries, args.threshold, args.all_entries
            )
            all_failures += failures
            so_total += native_total
            so_aligned += native_aligned
        failures, _, _, sixty_four, thirty_two = report_elf(
            artifact, libraries, args.threshold, args.strict
        )
        all_failures += failures
        all_sixty_four.extend(sixty_four)
        all_thirty_two.extend(thirty_two)

    print("\n== Summary ==")
    print(f"APKs scanned      : {apk_count}")
    print(
        f"native libraries  : {len(all_sixty_four) + len(all_thirty_two)}"
        f" (64-bit {len(all_sixty_four)}, 32-bit {len(all_thirty_two)})"
    )
    if all_sixty_four:
        min_64 = min(all_sixty_four)
        status = "PASS" if min_64 >= args.threshold else "FAIL"
        print(f"64-bit min p_align: {min_64}  {status}")
    if all_thirty_two:
        min_32 = min(all_thirty_two)
        status = "OK" if min_32 >= args.threshold else "WARN"
        print(
            f"32-bit min p_align: {min_32}  {status}"
            " (32-bit ABIs are not loaded on 16 KB devices; --strict fails them)"
        )
    if apk_count:
        status = "PASS" if so_aligned == so_total else "FAIL"
        print(f"APK .so ZIP align : {so_aligned}/{so_total} at {args.threshold} B  {status}")

    if all_failures:
        print(f"RESULT: FAIL ({all_failures} failure(s))")
        return 1
    warnings = len(all_thirty_two)
    print(f"RESULT: PASS ({warnings} warning(s))")
    return 0


if __name__ == "__main__":
    sys.exit(main())
