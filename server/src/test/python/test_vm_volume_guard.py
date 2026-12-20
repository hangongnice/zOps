import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

script = Path(__file__).resolve().parents[2] / "main/resources/remote/vm_volume_guard.py"
spec = importlib.util.spec_from_file_location("volume_guard", script)
guard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)


class VolumeGuardTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.volume = Path(temp.name) / "sample.iso"
        self.volume.touch()
        self.other = Path(temp.name) / "other.iso"
        self.other.touch()

    def inventory(self, active, saved):
        def respond(action, *args):
            if action == "vol-path":
                return str(self.volume if args[-1] == self.volume.name else self.other)
            if action == "list":
                return "guest"
            self.assertEqual(action, "dumpxml")
            xml = saved if "--inactive" in args else active
            return "<domain><devices><disk>" + xml + "</disk></devices></domain>"

        with patch.object(guard, "virsh", side_effect=respond):
            guard.check_volume("default", self.volume.name)

    def test_unreferenced_regular_volume(self):
        other = f'<source file="{self.other}"/>'
        self.inventory(other, other)

    def test_active_and_persistent_references(self):
        with self.assertRaises(SystemExit):
            self.inventory(f'<source file="{self.volume}"/>', "")
        with self.assertRaises(SystemExit):
            self.inventory("", '<source pool="default" volume="sample.iso"/>')

    def test_unknown_storage_is_not_safe_to_remove(self):
        with self.assertRaises(ValueError):
            self.inventory('<source protocol="unknown"/>', "")
        with patch.object(guard, "virsh", return_value=""):
            with self.assertRaises(ValueError):
                guard.check_volume("default", self.volume.name)
