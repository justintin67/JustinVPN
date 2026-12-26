#!/usr/bin/env python3
"""Conservative public-tree checks; not a substitute for review or a secret audit."""
import argparse
import hashlib
import ipaddress
import json
from pathlib import Path
import re

FORBIDDEN_SUFFIXES = {'.apk', '.aab', '.aar', '.so', '.jar', '.jks', '.keystore', '.key',
                      '.pem', '.p12', '.pfx', '.db', '.sqlite', '.sqlite3', '.log', '.dat', '.zip'}
TOKEN_PATTERNS = (
    re.compile(r'\b[0-9]{5,16}:[A-Za-z0-9_-]{30,}\b'),
    re.compile(r'\bgh[pousr]_[A-Za-z0-9]{20,}\b'),
    re.compile(r'\bgithub_pat_[A-Za-z0-9_]{30,}\b'),
    re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----'),
)
IPV4 = re.compile(r'(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?![\w.])')
PUBLIC_RESOLVERS_AND_LOCAL_TESTS = {
    '0.0.0.0', '127.0.0.1', '10.8.0.2', '10.0.0.1', '192.168.1.1',
    '1.1.1.1', '8.8.8.8', '9.9.9.9', '94.140.14.14', '77.88.8.8',
}
EXAMPLE_NETWORKS = tuple(ipaddress.ip_network(n) for n in ('192.0.2.0/24', '198.51.100.0/24', '203.0.113.0/24'))
ROOT_FILES = {'README.md', 'CONTRIBUTING.md', 'SECURITY.md', '.gitignore', '.gitattributes',
              'build.gradle.kts', 'settings.gradle.kts', 'gradle.properties', 'PUBLICATION-MANIFEST.json', 'index.html'}
SYNTHETIC_KEYS = {'fixture', 'test', 'demo', 'demo-key', 'test-key', 'new-key', 'changed',
                  'rotated', 'second', 'third', 'obsolete', 'testPublicKey', 'new-test-key', 'test-public-key', 'xhttp-test-key',
                  'xhttp-test-public-key', 'structure-test-key', 'routing-test-key', 'tcp-test-public-key', 'key'}


def included(root):
    return sorted(p for p in root.rglob('*') if p.is_file()
                  and not any(part in ('.git', '__pycache__', '.gradle', '.idea') for part in p.relative_to(root).parts))


def inspect(root):
    root = Path(root)
    findings = []
    files = included(root)
    for path in files:
        relative = path.relative_to(root).as_posix()
        parts = path.relative_to(root).parts
        allowed = (relative in ROOT_FILES or relative.startswith(('app/src/', 'docs/', 'assets/'))
                   or relative in ('app/build.gradle.kts', 'app/proguard-rules.pro', 'app/libs/README.md',
                                   'gradle/libs.versions.toml', '.github/workflows/public-audit.yml',
                                   'routing/Justin-RU-Routing.domains.txt', 'routing/Justin-RU-Routing.happ.json')
                   or relative.startswith('tools/') and path.suffix == '.py')
        if not allowed or any(p in ('server', 'build', 'backups') for p in parts):
            findings.append((relative, 'not_in_public_allowlist'))
        if path.is_symlink():
            findings.append((relative, 'symlink'))
        if path.suffix.lower() in FORBIDDEN_SUFFIXES or path.name in ('local.properties', 'release.json', 'google-services.json') or path.name.startswith('.env'):
            findings.append((relative, 'private_or_binary_artifact'))
        raw = path.read_bytes()
        if relative == 'assets/justin-logo.webp' and hashlib.sha256(raw).hexdigest() == '7e942935e76655e2a45081261c8c4400d6e932ca08566bf5cd8c1e7628fc6d9f':
            continue
        if path.suffix in ('.webp', '.png'):
            approved = {'assets/justin-logo.png', 'app/src/main/res/drawable-nodpi/justin_brand_mark.png'}
            if relative not in approved or not raw.startswith(bytes.fromhex('89504e470d0a1a0a')):
                findings.append((relative, 'unreviewed_binary'))
            continue
        try:
            text = raw.decode('utf-8-sig')
        except UnicodeDecodeError:
            findings.append((relative, 'unexpected_binary'))
            continue
        if any(pattern.search(text) for pattern in TOKEN_PATTERNS):
            findings.append((relative, 'credential_pattern'))
        if relative == 'gradle.properties' and re.search(r'^\s*JUSTIN_(?:ACCOUNT_API|CATALOG_SIGNER|BOT_URL)\s*=\s*\S', text, re.M):
            findings.append((relative, 'nonempty_service_configuration'))
        if relative.startswith('app/src/'):
            for value in set(IPV4.findall(text)):
                try:
                    address = ipaddress.IPv4Address(value)
                except ipaddress.AddressValueError:
                    continue
                if value not in PUBLIC_RESOLVERS_AND_LOCAL_TESTS and not any(address in n for n in EXAMPLE_NETWORKS):
                    findings.append((relative, 'unreviewed_ip_literal'))
            for value in re.findall(r'publicKey\s*=\s*"([^"]+)"', text):
                if not (re.fullmatch(r'A{20,}[0-9]*', value) or value in SYNTHETIC_KEYS):
                    findings.append((relative, 'non_synthetic_public_key_literal'))
    return files, findings


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args()
    files, findings = inspect(args.root)
    for path, kind in findings:
        print(kind + ': ' + path)  # Do not echo a possible credential.
    if findings:
        raise SystemExit(1)
    print('PUBLIC_EXPORT_CHECK_OK; files=' + str(len(files)))


if __name__ == '__main__':
    main()
