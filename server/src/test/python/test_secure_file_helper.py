"""Linux真实临时目录回归；Windows缺少dir_fd时明确跳过。"""
import importlib.util
import os
import pathlib
import tempfile
import tarfile
import zipfile
import unittest


@unittest.skipUnless(os.name == "posix" and hasattr(os, "O_NOFOLLOW"), "需要POSIX目录句柄")
class SecureFileHelperTest(unittest.TestCase):
    def setUp(self):
        path = pathlib.Path(__file__).resolve().parents[2] / "main/resources/remote/secure_file_helper.py"
        spec = importlib.util.spec_from_file_location("secure_file_helper", path)
        self.helper = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.helper)
        self.temp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.temp.name)
        self.trash = self.root / "trash"
        self.trash.mkdir()
        self.helper.TRASH_DIR = str(self.trash)

    def tearDown(self):
        self.temp.cleanup()

    def item(self, destination, token="item"):
        (self.trash / token).write_text("original", encoding="utf-8")
        (self.trash / (token + ".origin")).write_text(str(destination), encoding="utf-8")
        return token

    def test_restore_regular_and_directory_without_overwrite(self):
        target = self.root / "restored/sub/file"
        self.helper.trash_restore(self.item(target), str(target))
        self.assertEqual("original", target.read_text())
        self.assertFalse((self.trash / "item.origin").exists())
        source = self.root / "source-dir"
        source.mkdir()
        (source / "child").write_text("child")
        self.helper.trash_put(str(source), "directory")
        self.helper.trash_restore("directory", str(source))
        self.assertEqual("child", (source / "child").read_text())

    def test_existing_destination_is_never_overwritten(self):
        target = self.root / "existing"
        target.write_text("keep")
        self.item(target)
        with self.assertRaises(OSError):
            self.helper.trash_restore("item", str(target))
        self.assertEqual("keep", target.read_text())
        self.assertEqual("original", (self.trash / "item").read_text())

    def test_protected_or_changed_metadata_fails_before_move(self):
        self.item("/etc/opsmind-must-never-write")
        with self.assertRaises(ValueError):
            self.helper.trash_restore("item", "/etc/opsmind-must-never-write")
        expected = self.root / "expected"
        (self.trash / "item.origin").write_text(str(self.root / "changed"))
        with self.assertRaises(ValueError):
            self.helper.trash_restore("item", str(expected))
        self.assertFalse(expected.exists())
        self.assertTrue((self.trash / "item").exists())

    def test_symlink_parent_and_metadata_alias_are_rejected(self):
        outside = self.root / "outside"
        outside.mkdir()
        alias = self.root / "alias"
        alias.symlink_to(outside, target_is_directory=True)
        self.item(alias / "file")
        with self.assertRaises(OSError):
            self.helper.trash_restore("item", str(alias / "file"))
        self.assertFalse((outside / "file").exists())
        alias.unlink()
        alias.symlink_to(self.trash, target_is_directory=True)
        incoming = self.root / "incoming"
        incoming.write_text("tampered")
        with self.assertRaises(OSError):
            self.helper.copy_path(str(incoming), str(alias / "item.origin"), True)
        self.assertNotEqual("tampered", (self.trash / "item.origin").read_text())

    def test_copy_move_and_no_clobber(self):
        source = self.root / "source"
        source.write_text("data")
        target = self.root / "copy"
        self.helper.copy_path(str(source), str(target), False)
        self.assertEqual("data", target.read_text())
        with self.assertRaises(OSError):
            self.helper.move_path(str(source), str(target), False)
        self.assertTrue(source.exists())
        self.helper.move_path(str(source), str(self.root / "moved"), False)
        self.assertFalse(source.exists())

    def test_internal_metadata_and_hardlinks_are_rejected(self):
        self.item(self.root / "target")
        with self.assertRaises(ValueError):
            self.helper.check(str(self.trash / "item.origin"), True)
        os.link(self.trash / "item", self.root / "hardlink")
        with self.assertRaises(ValueError):
            self.helper.trash_restore("item", str(self.root / "target"))

    def test_copy_readonly_directory_preserves_mode_and_modified_time(self):
        source = self.root / "readonly"
        source.mkdir()
        (source / "child").write_text("content")
        stamp = 1_700_000_000_000_000_000
        os.utime(source / "child", ns=(stamp, stamp))
        os.chmod(source, 0o500)
        target = self.root / "copied"
        try:
            self.helper.copy_path(str(source), str(target), False)
            self.assertEqual("content", (target / "child").read_text())
            self.assertEqual(0o500, target.stat().st_mode & 0o777)
            self.assertEqual(stamp, (target / "child").stat().st_mtime_ns)
        finally:
            os.chmod(source, 0o700)
            if target.exists():
                os.chmod(target, 0o700)

    def test_archive_roundtrip_keeps_relative_names_and_creates_target(self):
        source = self.root / "source"
        source.mkdir()
        original = source / "文件 验收.txt"
        original.write_text("中文 roundtrip", encoding="utf-8")
        for fmt in ("zip", "tar.gz"):
            with self.subTest(format=fmt):
                archive = self.root / ("bundle." + fmt)
                self.helper.compress(fmt, str(archive), [str(original)])
                if fmt == "zip":
                    with zipfile.ZipFile(archive) as bundle:
                        self.assertEqual([original.name], bundle.namelist())
                else:
                    with tarfile.open(archive) as bundle:
                        self.assertEqual([original.name], bundle.getnames())
                target = self.root / ("new-" + fmt) / "nested"
                self.helper.extract(str(archive), str(target))
                self.assertEqual(original.read_bytes(), (target / original.name).read_bytes())
                with self.assertRaises(OSError):
                    self.helper.extract(str(archive), str(target))
                self.assertEqual(original.read_bytes(), (target / original.name).read_bytes())

    def test_extract_rejects_link_target_and_parent_traversal(self):
        archive = self.root / "unsafe.zip"
        with zipfile.ZipFile(archive, "w") as bundle:
            bundle.writestr("../escaped.txt", "must not escape")
        target = self.root / "extract-target"
        target.mkdir()
        with self.assertRaises(ValueError):
            self.helper.extract(str(archive), str(target))
        self.assertFalse((self.root / "escaped.txt").exists())
        outside = self.root / "outside"
        outside.mkdir()
        alias = self.root / "alias"
        alias.symlink_to(outside, target_is_directory=True)
        with self.assertRaises(OSError):
            self.helper.extract(str(archive), str(alias / "nested"))
        self.assertEqual([], list(outside.iterdir()))


if __name__ == "__main__":
    unittest.main()

class PathRulesTest(unittest.TestCase):
    def test_guarded_directories_and_members(self):
        path = pathlib.Path(__file__).resolve().parents[2] / "main/resources/remote/secure_file_helper.py"
        spec = importlib.util.spec_from_file_location("secure_path_test", path)
        helper = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(helper)
        for value in ("/home/fixture", "/root", "/var/lib", "/var/spool", "/home/fixture/.profile"):
            with self.assertRaises(ValueError):
                helper.mutable_source(value)
        for suffix in ("demo", "sample-2", "folder/file", "中文"):
            candidate = "/srv/" + suffix
            self.assertEqual(helper.mutable_source(candidate), candidate)
