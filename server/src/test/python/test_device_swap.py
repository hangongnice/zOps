"""使用临时目录和命令桩验证 Swap 回滚；不执行系统 swap 命令。"""
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import MagicMock, patch


spec = importlib.util.spec_from_file_location(
    "device_swap", Path(__file__).resolve().parents[2] / "main/resources/remote/device_swap.py")
swap = importlib.util.module_from_spec(spec)
with patch.dict(sys.modules, {"fcntl": MagicMock()}):
    spec.loader.exec_module(swap)


class DeviceSwapTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        base = Path(self.directory.name).resolve()
        for name, path in {
            "ROOT": base / "opsmind", "SWAP": base / "opsmind/swapfile",
            "MARKER": base / "opsmind/swapfile.managed.json", "FSTAB": base / "fstab",
            "SWAPS": base / "swaps", "MEMINFO": base / "meminfo",
        }.items():
            patch.object(swap, name, path).start()
        swap.ROOT.mkdir()
        swap.FSTAB.write_text("UUID=system / ext4 defaults 0 1\n")
        swap.SWAPS.write_text("Filename Type Size Used Priority\n/dev/sda2 partition 1048576 0 -2\n")
        swap.MEMINFO.write_text("SwapTotal: 1048576 kB\nSwapFree: 1048576 kB\nMemAvailable: 4194304 kB\n")
        patch.object(swap, "ensure_root", return_value=None).start()
        patch.object(swap.os, "fchown", create=True).start()
        patch.object(swap.os, "statvfs", create=True,
                     return_value=SimpleNamespace(f_bavail=10 * 1024**3, f_frsize=1)).start()
        self.run = patch.object(swap, "command", side_effect=self.command).start()
        self.addCleanup(patch.stopall)
        self.fail_activation = False

    def command(self, *args):
        if args[0] == "fallocate":
            Path(args[-1]).write_bytes(b"new-swap")
        if args[0] == "swapon" and self.fail_activation:
            self.fail_activation = False
            raise RuntimeError("模拟 swapon 失败")

    def create_existing(self, active=True):
        swap.SWAP.write_bytes(b"original-swap")
        details = swap.SWAP.stat()
        swap.MARKER.write_text(json.dumps([details.st_dev, details.st_ino]))
        if active:
            with swap.SWAPS.open("a") as output:
                output.write(str(swap.SWAP) + " file 65536 0 -3\n")
        swap.FSTAB.write_text(swap.FSTAB.read_text() + str(swap.SWAP) + " none swap sw 0 0 " + swap.TAG + "\n")

    def test_create_marks_owned_file_and_preserves_system_entries(self):
        with swap.FSTAB.open("a") as output:
            output.write("/dev/other none swap sw 0 0 " + swap.TAG + " external-note\n")
        swap.update(64)
        self.assertTrue(swap.owned())
        self.assertIn("UUID=system", swap.FSTAB.read_text())
        self.assertIn(swap.TAG, swap.FSTAB.read_text())
        self.assertIn("/dev/other", swap.FSTAB.read_text())
        self.run.assert_any_call("swapon", str(swap.SWAP))

    def test_unowned_file_is_never_overwritten(self):
        swap.SWAP.write_bytes(b"not-owned")
        with self.assertRaisesRegex(RuntimeError, "不属于平台"):
            swap.update(64)
        self.assertEqual(b"not-owned", swap.SWAP.read_bytes())
        self.run.assert_not_called()

    def test_activation_failure_restores_old_file_fstab_and_swap(self):
        self.create_existing()
        original_fstab = swap.FSTAB.read_text()
        self.fail_activation = True
        with self.assertRaisesRegex(RuntimeError, "swapon 失败"):
            swap.update(128)
        self.assertEqual(b"original-swap", swap.SWAP.read_bytes())
        self.assertEqual(original_fstab, swap.FSTAB.read_text())
        self.assertTrue(swap.owned())
        self.assertEqual(2, sum(call.args == ("swapon", str(swap.SWAP)) for call in self.run.call_args_list))

    def test_disable_only_touches_managed_swap(self):
        self.create_existing()
        swap.update(0)
        self.assertFalse(swap.SWAP.exists())
        self.assertNotIn(swap.TAG, swap.FSTAB.read_text())
        self.assertIn("UUID=system", swap.FSTAB.read_text())
        self.run.assert_called_once_with("swapoff", str(swap.SWAP))

    def test_preparation_failure_does_not_modify_existing_swap_or_fstab(self):
        self.create_existing()
        original = swap.FSTAB.read_text()
        self.run.side_effect = RuntimeError("磁盘分配失败")
        with patch.object(swap, "write_fstab", wraps=swap.write_fstab) as write:
            with self.assertRaisesRegex(RuntimeError, "磁盘分配失败"):
                swap.update(64)
            write.assert_not_called()
        self.assertEqual(b"original-swap", swap.SWAP.read_bytes())
        self.assertEqual(original, swap.FSTAB.read_text())

    def test_invalid_sizes_and_low_memory_are_rejected_before_swapoff(self):
        for size in [-1, 1, 63, 32769]:
            with self.assertRaises(ValueError):
                swap.update(size)
        self.create_existing()
        swap.SWAPS.write_text("Filename Type Size Used Priority\n" + str(swap.SWAP) + " file 65536 50000 -3\n")
        swap.MEMINFO.write_text("SwapTotal: 65536 kB\nSwapFree: 15536 kB\nMemAvailable: 100 kB\n")
        with self.assertRaisesRegex(RuntimeError, "可用内存不足"):
            swap.update(0)
        self.run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
