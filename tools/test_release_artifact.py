import struct
import tempfile
import unittest
from pathlib import Path
import zipfile
import check_release_artifact as gate


def elf(abi, alignment=16384, address=0):
    klass, machine = gate.ABI[abi]
    ident = b"\x7fELF" + bytes([klass, 1, 1]) + b"\0" * 9
    if klass == 1:
        header = struct.pack("<HHIIIIIHHHHHH", 3, machine, 1, 0, 52, 0, 0, 52, 32, 1, 0, 0, 0)
        ph = struct.pack("<IIIIIIII", 1, 0, address, 0, 84, 84, 5, alignment)
    else:
        header = struct.pack("<HHIQQQIHHHHHH", 3, machine, 1, 0, 64, 0, 0, 64, 56, 1, 0, 0, 0)
        ph = struct.pack("<IIQQQQQQ", 1, 5, 0, address, 0, 120, 120, alignment)
    return ident + header + ph


class NativeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.aar = self.root / "fixture.aar"
        self.apk = self.root / "fixture.apk"
        self.write_files()

    def write_files(self, omit=None, broken=None, duplicate=False):
        with zipfile.ZipFile(self.aar, "w") as a, zipfile.ZipFile(self.apk, "w") as p:
            for abi in gate.REQUIRED:
                a.writestr(f"jni/{abi}/libfixture.so", elf(abi))
                if abi != omit:
                    data = elf(abi, 4096 if abi == broken else 16384)
                    p.writestr(f"lib/{abi}/libfixture.so", data)
            if duplicate:
                import warnings
                with warnings.catch_warnings():
                    warnings.simplefilter("ignore")
                    p.writestr("lib/arm64-v8a/libfixture.so", elf("arm64-v8a"))

    def test_alignment_is_abi_specific(self):
        for abi in ('armeabi-v7a', 'x86'):
            with self.subTest(abi=abi):
                self.assertEqual(gate.elf_loads(elf(abi, alignment=4096), abi), 4096)
                with self.assertRaises(ValueError):
                    gate.elf_loads(elf(abi, alignment=2048), abi)
                with self.assertRaises(ValueError):
                    gate.elf_loads(elf(abi, alignment=4096, address=64), abi)
        for abi in ('arm64-v8a', 'x86_64'):
            with self.subTest(abi=abi), self.assertRaisesRegex(ValueError, '16 KiB'):
                gate.elf_loads(elf(abi, alignment=4096), abi)

    def test_alignment_and_abi_valid(self):
        result = gate.native(self.apk, self.aar)
        self.assertEqual(len(result["aar_sha256"]), 64)
        self.assertFalse(result["device_runtime_verified"])
        self.assertEqual(set(result["native_min_pt_load_align"]), gate.REQUIRED)

    def test_missing_abi_rejected(self):
        self.write_files(omit="x86_64")
        with self.assertRaisesRegex(ValueError, "required native ABI"):
            gate.native(self.apk, self.aar)

    def test_4kb_load_rejected(self):
        self.write_files(broken="arm64-v8a")
        with self.assertRaisesRegex(ValueError, "16 KiB"):
            gate.native(self.apk, self.aar)

    def test_duplicate_entry_rejected(self):
        self.write_files(duplicate=True)
        with self.assertRaisesRegex(ValueError, "duplicate"):
            gate.native(self.apk, self.aar)

    def test_bad_elfs(self):
        for data, abi in ((elf("x86_64"), "arm64-v8a"),
                          (elf("arm64-v8a", address=64), "arm64-v8a"),
                          (elf("arm64-v8a")[:-1], "arm64-v8a"),
                          (b"\x7fELF", "arm64-v8a")):
            with self.subTest(abi=abi, size=len(data)), self.assertRaises(ValueError):
                gate.elf_loads(data, abi)


class JunitTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        self.results = root / "xml"
        self.sources = root / "src"
        self.results.mkdir()
        self.sources.mkdir()
        for name in gate.LIVE | {"SampleTest"}:
            (self.sources / f"{name}.kt").write_text("class " + name + " { @Test fun case() {} }", encoding="utf-8")
            self.suite(name, skip=name in gate.LIVE)

    def suite(self, name, skip=False, error=False):
        case = ("<skipped/>" if skip else "<error/>" if error else "")
        (self.results / f"TEST-{name}.xml").write_text(
            f'<testsuite name="{name}" tests="1" failures="0" errors="{int(error)}" skipped="{int(skip)}">'
            f'<testcase classname="{name}" name="case">{case}</testcase></testsuite>', encoding="utf-8")

    def test_complete(self):
        self.assertEqual(gate.junit(self.results, self.sources)["tests"], 3)
    def test_missing_suite(self):
        (self.results / "TEST-SampleTest.xml").unlink()
        with self.assertRaisesRegex(ValueError, "inventory mismatch"):
            gate.junit(self.results, self.sources)
    def test_unexpected_skip(self):
        self.suite("SampleTest", skip=True)
        with self.assertRaisesRegex(ValueError, "unexpected skipped"):
            gate.junit(self.results, self.sources)
    def test_error_or_new_missing_test(self):
        self.suite("SampleTest", error=True)
        with self.assertRaisesRegex(ValueError, "failures/errors"):
            gate.junit(self.results, self.sources)
        self.suite("SampleTest")
        (self.sources / "SampleTest.kt").write_text("@Test fun case() {}\n@Test fun added() {}", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "inventory mismatch"):
            gate.junit(self.results, self.sources)


if __name__ == "__main__":
    unittest.main()
