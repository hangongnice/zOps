import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location(
    "project_release", Path(__file__).resolve().parents[2] / "main/resources/remote/project_release.py")
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


class ReleaseRuntimeTest(unittest.TestCase):
    def test_checks_only_the_selected_runtime(self):
        with patch.object(release.os, "access", return_value=False), patch.object(release.shutil, "which", return_value=None):
            release.check_runtime("ZIP")
            with self.assertRaisesRegex(ValueError, "Java|java"):
                release.check_runtime("JAR")
            with self.assertRaisesRegex(ValueError, "Docker"):
                release.check_runtime("DOCKER")
        with patch.object(release.os, "access", return_value=True), patch.object(release.shutil, "which", return_value="systemctl"):
            with patch.object(Path, "is_dir", return_value=False):
                with self.assertRaisesRegex(ValueError, "systemd"):
                    release.check_runtime("JAR")
            with patch.object(Path, "is_dir", return_value=True):
                release.check_runtime("JAR")
