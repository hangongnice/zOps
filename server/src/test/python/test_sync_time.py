"""模拟 NTP 响应和系统时钟，绝不修改运行测试的机器时间。"""
import importlib.util
from pathlib import Path
import struct
import unittest
from unittest.mock import MagicMock, patch


spec = importlib.util.spec_from_file_location(
    "sync_time", Path(__file__).resolve().parents[2] / "main/resources/remote/sync_time.py")
sync_time = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sync_time)


class SyncTimeTest(unittest.TestCase):
    def setUp(self):
        self.response = bytearray(48)
        self.response[0] = 0x24
        self.response[1] = 2
        self.response[24:32] = b"12345678"
        self.response[40:48] = struct.pack("!II", 2208988800 + 1794792000, 2**31)
        self.client = MagicMock()
        self.client.recv.side_effect = lambda _: bytes(self.response)
        self.socket = patch.object(sync_time.socket, "socket")
        self.socket.start().return_value.__enter__.return_value = self.client
        self.nonce = patch.object(sync_time.os, "urandom", return_value=b"12345678")
        self.nonce.start()
        self.clock = patch.object(sync_time.time, "clock_settime", create=True)
        self.set_time = self.clock.start()
        self.clock_id = patch.object(sync_time.time, "CLOCK_REALTIME", 0, create=True)
        self.clock_id.start()
        self.addCleanup(patch.stopall)

    def test_sets_time_once_after_valid_response(self):
        with patch.object(sync_time.time, "monotonic", side_effect=[10, 10.2]):
            sync_time.sync_once("pool.ntp.org")
        self.client.connect.assert_called_once_with(("pool.ntp.org", 123))
        self.set_time.assert_called_once()
        self.assertAlmostEqual(self.set_time.call_args.args[1], 1794792000.6, places=5)

    def test_invalid_responses_never_set_clock(self):
        valid = bytes(self.response)
        for index, value in [(0, 0x23), (0, 0xE4), (1, 0), (1, 16), (24, 0)]:
            with self.subTest(index=index, value=value):
                self.response = bytearray(valid)
                self.response[index] = value
                with self.assertRaises(ValueError):
                    sync_time.sync_once("pool.ntp.org")
                self.set_time.assert_not_called()

    def test_short_or_empty_timestamp_never_sets_clock(self):
        for packet in [b"short", bytes(self.response[:40]) + bytes(8)]:
            self.client.recv.side_effect = None
            self.client.recv.return_value = packet
            with self.assertRaises(ValueError):
                sync_time.sync_once("pool.ntp.org")
            self.set_time.assert_not_called()

    def test_network_failure_never_sets_clock(self):
        self.client.recv.side_effect = TimeoutError("NTP 超时")
        with self.assertRaises(TimeoutError):
            sync_time.sync_once("pool.ntp.org")
        self.set_time.assert_not_called()

    def test_permission_failure_is_propagated(self):
        self.set_time.side_effect = PermissionError("无校时权限")
        with self.assertRaises(PermissionError):
            sync_time.sync_once("pool.ntp.org")


if __name__ == "__main__":
    unittest.main()
