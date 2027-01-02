"""Metadata audit tests use only made-up packs, never an installed runtime."""
import importlib.util

from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location(
    "audit_pack", Path(__file__).resolve().parents[1] / "tools" / "audit_pack.py"
)
audit = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(audit)


class AuditPackTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve() / "pack"
        self.lib = self.root / "host" / "lib64"
        self.lib.mkdir(parents=True)
        self.engine = self.root / "host" / "bin" / "apksim_engine"
        self.engine.parent.mkdir()
        self.art = self.lib / "libart.dylib"
        self.dep = self.lib / "libdep.dylib"
        for file in (self.art, self.dep, self.engine):
            file.write_bytes(b"owned fixture")
        (self.lib / "libart.so").symlink_to("libart.dylib")

    def fake_tool(self, tool, path):
        self.calls.append((tool, path))
        if tool == "du":
            return f"4\t{path}\n"
        if tool == "file":
            return "Mach-O 64-bit arm64\n"
        dependencies = {
            self.art: ["@rpath/libart.dylib", "@rpath/libdep.dylib", "/usr/lib/libSystem.B.dylib"],
            self.dep: ["@rpath/libart.dylib", "@rpath/libmissing.dylib"],
            self.engine: ["@rpath/libdep.dylib"],
        }
        return str(path) + ":\n" + "".join(
            f"\t{item} (compatibility version 0.0.0, current version 0.0.0)\n"
            for item in dependencies[path]
        )

    def snapshot(self):
        return {
            str(p.relative_to(self.root)): (p.lstat().st_mtime_ns, p.lstat().st_size)
            for p in self.root.rglob("*")
        }

    def test_fixture_report_is_relative_read_only_and_detects_dependency_cycle(self):
        self.calls = []
        before = self.snapshot()
        report = audit.audit_pack(self.root, tool=self.fake_tool)
        self.assertEqual(before, self.snapshot())
        self.assertEqual(report["art"]["alias_target"], "libart.dylib")
        self.assertEqual(report["art"]["canonical"], "host/lib64/libart.dylib")
        self.assertEqual(report["art"]["bytes"], len(b"owned fixture"))
        self.assertEqual(report["disk_kib"]["total"], 4)
        self.assertEqual(set(report["nodes"]), {
            "host/lib64/libart.dylib", "host/lib64/libdep.dylib", "host/bin/apksim_engine"
        })
        self.assertEqual(report["unresolved"], [{
            "from": "host/lib64/libdep.dylib", "load": "@rpath/libmissing.dylib"
        }])
        self.assertNotIn(str(self.root), str(report))
        self.assertEqual(sum(call == ("otool", self.art) for call in self.calls), 1)

    def test_rejects_external_alias_before_invoking_metadata_tools(self):
        self.calls = []
        outside = self.root.parent / "outside.dylib"
        outside.write_bytes(b"unrelated fixture")
        alias = self.lib / "libart.so"
        alias.unlink()
        alias.symlink_to(outside)
        with self.assertRaisesRegex(audit.AuditError, "outside"):
            audit.audit_pack(self.root, tool=self.fake_tool)
        self.assertEqual(self.calls, [])

    def test_rejects_wrong_pack(self):
        with self.assertRaises(audit.AuditError):
            audit.audit_pack(self.root.parent, tool=self.fake_tool)

    def test_rejects_external_dependency_as_unresolved_without_inspection(self):
        self.calls = []
        outside = self.root.parent / "outside.dylib"
        outside.write_bytes(b"private fixture")
        self.dep.unlink()
        self.dep.symlink_to(outside)
        report = audit.audit_pack(self.root, tool=self.fake_tool)
        self.assertIn({"from": "host/lib64/libart.dylib", "load": "@rpath/libdep.dylib"},
                      report["unresolved"])
        self.assertNotIn(outside, [path for _, path in self.calls])

    def test_report_marks_truncated_bounded_scan(self):
        self.calls = []
        report = audit.audit_pack(self.root, tool=self.fake_tool, limit=1)
        self.assertTrue(report["truncated"])
        self.assertEqual(len(report["nodes"]), 1)


if __name__ == "__main__":
    unittest.main()
