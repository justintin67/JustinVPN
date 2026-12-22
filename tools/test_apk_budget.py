from pathlib import Path
import tempfile
import unittest
import zipfile
from check_apk_budget import inspect


class ApkBudgetTests(unittest.TestCase):
    def test_exact_budget_boundary_and_one_byte_over(self):
        with tempfile.TemporaryDirectory() as name:
            apk = Path(name)/'sample.apk'
            with zipfile.ZipFile(apk,'w') as archive:
                archive.writestr('classes.dex',b'dex-fixture')
            size = apk.stat().st_size
            self.assertTrue(inspect(apk,size,0)['within_budget'])
            self.assertFalse(inspect(apk,size-1,0)['within_budget'])

    def test_native_architectures_are_counted_separately_from_apk_size(self):
        with tempfile.TemporaryDirectory() as name:
            apk = Path(name)/'sample.apk'
            with zipfile.ZipFile(apk,'w',zipfile.ZIP_DEFLATED) as archive:
                archive.writestr('lib/arm64-v8a/libcore.so',b'x'*1000)
                archive.writestr('lib/x86_64/libcore.so',b'x'*2000)
                archive.writestr('classes.dex',b'x'*100)
            result = inspect(apk,apk.stat().st_size,0)
            self.assertEqual({'arm64-v8a':1000,'x86_64':2000},result['native_uncompressed_bytes_by_abi'])
            self.assertEqual(100,result['dex_uncompressed_bytes'])
            self.assertEqual(apk.stat().st_size,result['actual_apk_bytes'])

    def test_source_file_is_not_accepted_as_an_apk(self):
        with tempfile.TemporaryDirectory() as name:
            source = Path(name)/'source.kt'
            source.write_text('not an APK')
            with self.assertRaises(zipfile.BadZipFile): inspect(source,1,1)


if __name__=='__main__': unittest.main()
