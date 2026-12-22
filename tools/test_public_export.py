import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('public_check', Path(__file__).with_name('check_public_export.py'))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class ExportChecks(unittest.TestCase):
    def check_file(self, path, text):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            target = root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text)
            return module.inspect(root)[1]

    def test_database_not_allowed(self):
        self.assertTrue(self.check_file('users.sqlite3', 'synthetic data'))

    def test_private_service_configuration_not_allowed(self):
        self.assertTrue(self.check_file('gradle.properties', 'JUSTIN_ACCOUNT_API=https://service.example.invalid/'))

    def test_token_not_echoed_and_detected(self):
        token = '123456789:' + 'A' * 35
        findings = self.check_file('README.md', token)
        self.assertIn(('README.md', 'credential_pattern'), findings)
        self.assertNotIn(token, repr(findings))

    def test_backend_folder_not_allowed(self):
        self.assertTrue(self.check_file('server/main.py', 'pass'))

    def test_real_ip_literal_is_flagged(self):
        value = '.'.join(('91', '11', '22', '33'))
        self.assertTrue(self.check_file('app/src/main/Example.kt', 'val ip="' + value + '"'))

    def test_documentation_ip_is_allowed(self):
        self.assertFalse(self.check_file('app/src/main/Example.kt', 'val ip="192.0.2.1"'))

    def test_signing_file_not_allowed(self):
        self.assertTrue(self.check_file('app/test.jks', 'not an actual key'))


if __name__ == '__main__':
    unittest.main()
