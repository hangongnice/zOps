import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

spec = importlib.util.spec_from_file_location(
    "vm_domain_prepare", Path(__file__).resolve().parents[2] / "main/resources/remote/vm_domain_prepare.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class VmDomainPrepareTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.pool = self.root / "pool"
        self.pool.mkdir()
        self.disk = self.pool / "qa.qcow2"
        self.disk.write_bytes(b"test disk")
        self.iso = self.pool / "vm-iso" / "alpine.iso"
        self.iso.parent.mkdir()
        self.iso.write_bytes(b"test iso")
        self.target = self.root / "domain.xml"
        self.label = "+64055:+993"
        self.run = patch.object(module.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)).start()
        patch.object(module, "output", side_effect=self.output).start()
        self.addCleanup(patch.stopall)

    def output(self, *args):
        if args[1] == "vol-path":
            return str(self.disk)
        if args[1] == "pool-dumpxml":
            return f"<pool><target><path>{self.pool}</path></target></pool>"
        return f"<capabilities><host><secmodel><model>dac</model><baselabel type='kvm'>{self.label}</baselabel></secmodel></host></capabilities>"

    def xml(self):
        root = ET.fromstring("<domain><name>qa</name><devices><disk type='volume' device='disk'><source pool='default' volume='qa.qcow2'/></disk><disk type='file' device='cdrom'><source/></disk></devices></domain>")
        root.find("./devices/disk[@device='cdrom']/source").set("file", str(self.iso))
        return ET.tostring(root)

    def acl_targets(self):
        return [call.args[0] for call in self.run.call_args_list if call.args[0][0] == "setfacl"]

    def test_resolves_disk_and_grants_only_qemu_required_rights(self):
        module.prepare_domain(self.xml(), self.target)
        disk = ET.parse(self.target).find("./devices/disk[@device='disk']")
        self.assertEqual(disk.get("type"), "file")
        self.assertEqual(disk.find("source").attrib, {"file": str(self.disk)})
        self.assertIn(["setfacl", "-m", "u:64055:rw-", str(self.disk)], self.acl_targets())
        self.assertIn(["setfacl", "-m", "u:64055:r--", str(self.iso)], self.acl_targets())
        self.assertTrue(all(Path(command[-1]).is_relative_to(self.pool) for command in self.acl_targets()))
        self.assertTrue(all(command[2].startswith("u:64055:") for command in self.acl_targets()))

    def test_uses_selected_pool_and_prepares_every_iso(self):
        root = ET.fromstring(self.xml())
        disk = root.find("./devices/disk[@device='disk']/source")
        disk.set("pool", "ssd")
        drivers = self.pool / "drivers.iso"
        drivers.write_bytes(b"test drivers")
        cdrom = ET.SubElement(root.find("devices"), "disk", {"type": "file", "device": "cdrom"})
        ET.SubElement(cdrom, "source", {"file": str(drivers)})
        module.prepare_domain(ET.tostring(root), self.target)
        module.output.assert_any_call("virsh", "vol-path", "--pool", "ssd", "qa.qcow2")
        self.assertIn(["setfacl", "-m", "u:64055:r--", str(drivers)], self.acl_targets())

    def test_refuses_disk_outside_pool_before_changing_permissions(self):
        self.disk = self.root / "outside.qcow2"
        self.disk.write_bytes(b"not a managed volume")
        with self.assertRaisesRegex(ValueError, "不在所选存储池"):
            module.prepare_domain(self.xml(), self.target)
        self.assertEqual(self.acl_targets(), [])
        self.assertFalse(self.target.exists())

    def test_readable_external_iso_is_never_repermissioned(self):
        self.iso = self.root / "external.iso"
        self.iso.write_bytes(b"external")
        module.prepare_domain(self.xml(), self.target)
        self.assertTrue(all(Path(command[-1]).is_relative_to(self.pool) for command in self.acl_targets()))
        read = [call for call in self.run.call_args_list if call.args[0][0] == "test"][0]
        self.assertEqual(read.kwargs, {"user": 64055, "group": 993, "extra_groups": []})

    def test_unreadable_external_iso_is_rejected_without_changing_its_access(self):
        self.iso = self.root / "private.iso"
        self.iso.write_bytes(b"private")
        self.run.return_value = subprocess.CompletedProcess([], 1)
        with self.assertRaisesRegex(PermissionError, "存储池外的 ISO"):
            module.prepare_domain(self.xml(), self.target)
        self.assertEqual(self.acl_targets(), [])

    def test_missing_runtime_identity_never_grants_permissions(self):
        self.label = "unknown"
        with self.assertRaisesRegex(ValueError, "QEMU 运行账户"):
            module.prepare_domain(self.xml(), self.target)
        self.assertEqual(self.acl_targets(), [])


if __name__ == "__main__":
    unittest.main()
