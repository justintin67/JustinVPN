#!/usr/bin/env python3
"""Measure a real built APK and enforce a size-growth budget; estimates are not builds."""
import argparse
import json
from pathlib import Path
import zipfile


def inspect(apk, baseline_bytes, max_growth_mib):
    if baseline_bytes <= 0 or max_growth_mib < 0:
        raise ValueError('Positive baseline and non-negative growth budget required')
    size = apk.stat().st_size
    native = {}
    dex = 0
    resources = 0
    with zipfile.ZipFile(apk) as archive:
        for info in archive.infolist():
            if info.filename.startswith('lib/') and info.filename.endswith('.so'):
                abi = info.filename.split('/')[1]
                native[abi] = native.get(abi, 0) + info.file_size
            elif info.filename.endswith('.dex'):
                dex += info.file_size
            elif info.filename.startswith('res/'):
                resources += info.file_size
    limit = baseline_bytes + max_growth_mib * 1024 * 1024
    return {'apk': str(apk), 'actual_apk_bytes': size,
        'actual_apk_mb': round(size / 1_000_000, 3), 'actual_apk_mib': round(size / 1024 / 1024, 3),
        'baseline_bytes': baseline_bytes, 'growth_bytes': size - baseline_bytes,
        'maximum_apk_bytes': limit, 'within_budget': size <= limit,
        'native_uncompressed_bytes_by_abi': native, 'dex_uncompressed_bytes': dex,
        'resources_uncompressed_bytes': resources}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('apk', type=Path)
    baseline = p.add_mutually_exclusive_group(required=True)
    baseline.add_argument('--baseline-apk', type=Path)
    baseline.add_argument('--baseline-bytes', type=int)
    p.add_argument('--max-growth-mib', type=int, default=2)
    args = p.parse_args()
    value = args.baseline_apk.stat().st_size if args.baseline_apk else args.baseline_bytes
    result = inspect(args.apk, value, args.max_growth_mib)
    result['baseline_source'] = 'apk_file' if args.baseline_apk else 'provided_byte_count'
    print(json.dumps(result, indent=2))
    raise SystemExit(0 if result['within_budget'] else 2)


if __name__ == '__main__':
    main()
