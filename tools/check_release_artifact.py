#!/usr/bin/env python3
"""Fail-closed, offline release gates. ELF checks are structural, not runtime tests."""
import argparse
import hashlib
import json
import re
import struct
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

# Android's supported native ABIs; the required ones cover phone and TV builds.
ABI = {"armeabi-v7a": (1, 40), "arm64-v8a": (2, 183),
       "x86": (1, 3), "x86_64": (2, 62)}
REQUIRED = {"armeabi-v7a", "arm64-v8a", "x86_64"}
PAGE = 16384
LIVE = {"RealSubscriptionDiagnosticsTest", "RealSubscriptionPipelineTest"}


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def elf_loads(data, abi):
    require(len(data) >= 64 and data[:4] == b"\x7fELF", "not an ELF library")
    klass, machine = ABI[abi]
    min_alignment = PAGE if klass == 2 else 4096
    require(data[4:7] == bytes([klass, 1, 1]), "ELF class/endian/version mismatch")
    if klass == 1:
        header = struct.unpack_from("<HHIIIIIHHHHHH", data, 16)
        fmt = "<IIIIIIII"
    else:
        header = struct.unpack_from("<HHIQQQIHHHHHH", data, 16)
        fmt = "<IIQQQQQQ"
    require(header[0] == 3 and header[1] == machine and header[2] == 1,
            "ELF type/machine/version mismatch")
    off, entsize, num = header[4], header[8], header[9]
    require(0 < num <= 4096 and entsize == struct.calcsize(fmt)
            and off >= (52 if klass == 1 else 64)
            and off + entsize * num <= len(data), "invalid program header table")
    loads = []
    for i in range(num):
        fields = struct.unpack_from(fmt, data, off + i * entsize)
        if fields[0] != 1:
            continue
        if klass == 1:
            _, pos, va, _, filesz, memsz, _, align = fields
        else:
            _, _, pos, va, _, filesz, memsz, align = fields
        require(filesz <= memsz and pos + filesz <= len(data), "invalid load segment")
        require(align >= min_alignment and align & (align - 1) == 0
                and va % align == pos % align, f"PT_LOAD not {min_alignment // 1024} KiB aligned")
        loads.append(align)
    require(loads, "ELF has no load segments")
    return min(loads)


def native(apk, aar):
    packaged = {}
    seen = set()
    with zipfile.ZipFile(apk) as archive:
        for item in archive.infolist():
            name = item.filename
            if not name.startswith("lib/") or not name.endswith(".so"):
                continue
            parts = name.split("/")
            require(len(parts) == 3 and parts[1] in ABI and parts[2] and
                    name not in seen, "malformed or duplicate native APK entry")
            seen.add(name)
            try:
                alignment = elf_loads(archive.read(item), parts[1])
            except (ValueError, struct.error) as error:
                raise ValueError(f"{name}: {error}") from None
            packaged.setdefault(parts[1], {})[parts[2]] = alignment
    require(REQUIRED <= packaged.keys(), "APK missing a required native ABI")
    inputs = {}
    with zipfile.ZipFile(aar) as archive:
        for item in archive.infolist():
            parts = item.filename.split("/")
            if item.filename.startswith("jni/") and item.filename.endswith(".so"):
                require(len(parts) == 3 and parts[1] in ABI and parts[2]
                        and parts[2] not in inputs.get(parts[1], set()),
                        "invalid or duplicate AAR native entry")
                inputs.setdefault(parts[1], set()).add(parts[2])
    require(REQUIRED <= inputs.keys(), "configured AAR missing a required native ABI")
    for abi, libraries in inputs.items():
        require(libraries <= packaged.get(abi, {}).keys(),
                "configured AAR library missing in APK ABI: " + abi)
    return {"schema": 1, "apk_sha256": digest(apk), "aar_sha256": digest(aar),
            "required_abis": sorted(REQUIRED), "native_min_pt_load_align": packaged,
            "device_runtime_verified": False, "artifact_reproducibility_verified": False}


def junit(results, sources):
    files = sorted(results.glob("TEST-*.xml"))
    require(files, "no JUnit XML results")
    expected = {}
    for path in sources.rglob("*Test.kt"):
        methods = len(re.findall(r"@Test\b", path.read_text(encoding="utf-8-sig")))
        if methods:
            require(path.stem not in expected, "duplicate source test class")
            expected[path.stem] = methods
    require(expected and LIVE <= expected.keys(), "unit test source inventory incomplete")
    actual = {}
    skips = {}
    for path in files:
        node = ET.parse(path).getroot()
        name = node.get("name", "").split(".")[-1]
        cases = node.findall("testcase")
        require(name not in actual and node.tag == "testsuite", "invalid duplicate JUnit suite")
        require(int(node.get("tests", "-1")) == len(cases)
                and int(node.get("errors", "-1")) == int(node.get("failures", "-1")) == 0,
                "JUnit failures/errors or incorrect count")
        count = sum(case.find("skipped") is not None for case in cases)
        require(int(node.get("skipped", "-1")) == count and
                all(case.get("classname", "").split(".")[-1] == name
                    and case.find("failure") is None and case.find("error") is None for case in cases)
                and len({case.get("name") for case in cases}) == len(cases),
                "JUnit testcase mismatch")
        actual[name] = len(cases)
        if count:
            skips[name] = count
    require(expected == actual, "JUnit source/result inventory mismatch: "
            + str(sorted(key for key in expected.keys() | actual.keys()
                         if expected.get(key) != actual.get(key))))
    require(skips == {name: 1 for name in LIVE}, "unexpected skipped tests")
    return {"tests": sum(actual.values()), "failures": 0, "errors": 0,
            "skipped": sum(skips.values()), "suites": len(actual)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("native")
    p.add_argument("apk", type=Path)
    p.add_argument("aar", type=Path)
    p.add_argument("--report", type=Path)
    p = sub.add_parser("junit")
    p.add_argument("results", type=Path)
    p.add_argument("sources", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "native":
            report = native(args.apk, args.aar)
            if args.report:
                args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        else:
            report = junit(args.results, args.sources)
        print("RELEASE_GATE_OK " + json.dumps(report, sort_keys=True))
    except (ValueError, OSError, zipfile.BadZipFile, struct.error, ET.ParseError) as error:
        parser.exit(2, f"RELEASE_GATE_FAILED: {error}\n")


if __name__ == "__main__":
    main()
