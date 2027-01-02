#!/usr/bin/env python3
"""Report file/load-command metadata from one explicitly selected apksim pack.

Never launches pack code, reads phone data, copies binaries, or disassembles.
Output belongs in a private scratch file, not in the implementation tree.
"""
import argparse
from collections import deque
import json
import os
from pathlib import Path
import subprocess
import sys


class AuditError(Exception):
    """Missing or unsafe input, or a failed metadata command."""


COMMANDS = {
    "file": ["/usr/bin/file", "-b"],
    "otool": ["/usr/bin/otool", "-L"],
    "du": ["/usr/bin/du", "-sk"],
}
MAX_NODES = 128
COMPONENTS = ("host", "sysroot", "webview", "config", "tools", "licenses")


def metadata(tool, path):
    # Absolute executable and input paths; no shell, inherited DYLD settings,
    # pack execution, network operation or following symbolic links with du.
    try:
        result = subprocess.run(
            [*COMMANDS[tool], str(path)], capture_output=True, text=True,
            errors="replace", stdin=subprocess.DEVNULL, timeout=15, check=True,
            env={"PATH": "/usr/bin:/bin", "LC_ALL": "C"},
        )
    except (OSError, subprocess.SubprocessError) as exc:
        raise AuditError(f"{tool} metadata command failed: {exc}") from exc
    return result.stdout


def inside(root, path):
    """Resolve a known path without permitting inspection outside this pack."""
    try:
        canonical = path.resolve(strict=True)
        canonical.relative_to(root)
    except (OSError, ValueError, RuntimeError) as exc:
        raise AuditError(f"Missing path or path outside pack: {path}") from exc
    return canonical


def regular(root, path):
    canonical = inside(root, path)
    if not canonical.is_file():
        raise AuditError(f"Expected a regular file: {path}")
    return canonical


def load_names(output):
    names = []
    for line in output.splitlines():
        if line.startswith(("\t", " ")):
            name, separator, _ = line.strip().partition(" (compatibility version ")
            if not separator or not name:
                raise AuditError(f"Unrecognized otool load-command line: {line!r}")
            names.append(name)
    return names


def resolve_load(root, source, name):
    """Conservative candidates, not Apple's dyld runpath resolution."""
    if name.startswith(("/usr/lib/", "/System/Library/")):
        return "system", None
    prefix, _, suffix = name.partition("/")
    relative_bases = {
        "@rpath": root / "host/lib64",
        "@loader_path": source.parent,
        "@executable_path": root / "host/bin",
    }
    if prefix not in relative_bases or not suffix:
        # Never scan a literal external path, even if it currently exists.
        return "unresolved", None
    try:
        return "pack-local-candidate", regular(root, relative_bases[prefix] / suffix)
    except AuditError:
        return "unresolved", None


def disk_kib(tool, path):
    try:
        size = int(tool("du", path).split()[0])
        if size < 0:
            raise ValueError
        return size
    except (ValueError, IndexError) as exc:
        raise AuditError("Unrecognized du output") from exc


def audit_pack(root, tool=metadata, limit=MAX_NODES):
    if not 1 <= limit <= MAX_NODES:
        raise AuditError(f"Node limit must be between 1 and {MAX_NODES}")
    root = Path(root).resolve(strict=True)
    alias = root / "host/lib64/libart.so"
    if not alias.is_symlink():
        raise AuditError("Expected host/lib64/libart.so symbolic link")
    art = regular(root, alias)
    engine = regular(root, root / "host/bin/apksim_engine")
    # Require the two known native entries, not a directory of unrelated files.
    if art != regular(root, root / "host/lib64/libart.dylib"):
        raise AuditError("libart.so does not designate the expected libart.dylib")
    alias_target = os.readlink(alias)
    if os.path.isabs(alias_target):
        alias_target = str(art.relative_to(root))
    report = {
        "schema": 1,
        "scope": "read-only Mach-O metadata; static candidates, not runtime dyld closure",
        "art": {
            "alias_target": alias_target,
            "canonical": str(art.relative_to(root)),
            "bytes": art.stat().st_size,
        },
        "disk_kib": {"total": disk_kib(tool, root)},
        "nodes": {},
        "unresolved": [],
        "truncated": False,
    }
    for component in COMPONENTS:
        directory = root / component
        if directory.exists() or directory.is_symlink():
            report["disk_kib"][component] = disk_kib(tool, inside(root, directory))
    queue = deque((art, engine))
    visited = {art, engine}
    while queue and len(report["nodes"]) < limit:
        source = queue.popleft()
        key = str(source.relative_to(root))
        loads = []
        report["nodes"][key] = {
            "file": tool("file", source).strip(),
            "bytes": source.stat().st_size,
            "loads": loads,
        }
        for name in load_names(tool("otool", source)):
            kind, candidate = resolve_load(root, source, name)
            entry = {"name": name, "kind": kind}
            if candidate is not None:
                entry["candidate"] = str(candidate.relative_to(root))
                if candidate not in visited:
                    visited.add(candidate)
                    queue.append(candidate)
            elif kind == "unresolved":
                report["unresolved"].append({"from": key, "load": name})
            loads.append(entry)
    report["truncated"] = bool(queue)
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", type=Path, help="Installed apksim/lib/apksim root")
    args = parser.parse_args(argv)
    try:
        report = audit_pack(args.pack)
    except (AuditError, OSError) as exc:
        print(f"audit_pack: {exc}", file=sys.stderr)
        return 1
    print(json.dumps(report, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
