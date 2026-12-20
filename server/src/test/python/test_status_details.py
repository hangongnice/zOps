"""状态解析与采样口径回归，不连接主机。"""
import importlib.util
import pathlib
import unittest

path = pathlib.Path(__file__).resolve().parents[2] / "main/resources/remote/status_details.py"
spec = importlib.util.spec_from_file_location("status_details", path)
status = importlib.util.module_from_spec(spec)
spec.loader.exec_module(status)


class StatusDetailsTest(unittest.TestCase):
    def test_guest_and_iowait_for_arbitrary_nonnegative_deltas(self):
        for busy in range(16):
            for wait in range(16):
                for guest in (0, busy // 2, busy):
                    first = status.cpu_counters("cpu0 0 0 0 0 0 0 0 0 0 0")
                    last = status.cpu_counters(f"cpu0 {busy} 0 0 0 {wait} 0 0 0 {guest} 0")
                    expected = round(100 * busy / (busy + wait), 2) if busy + wait else None
                    self.assertEqual([expected], status.cpu_usage(first, last))

    def test_cpu_guest_is_not_counted_twice_and_iowait_is_idle(self):
        before = status.cpu_counters("cpu0 10 0 10 50 5 0 0 0 10 0")
        after = status.cpu_counters("cpu0 20 0 10 60 10 0 0 0 20 0")
        self.assertEqual([40.0], status.cpu_usage(before, after))

    def test_cpu_topology_is_not_guessed_when_unavailable(self):
        result = status.cpu_info("processor: 0\nmodel name: Example CPU\ncpu MHz: 2400\n")
        self.assertEqual("Example CPU", result["model"])
        self.assertIsNone(result["physicalCores"])
        self.assertEqual(2400, result["frequencyMHz"])

    def test_hotplug_or_reset_is_unknown(self):
        self.assertEqual([None], status.cpu_usage({}, {"cpu0": (10, 5)}))
        self.assertEqual([None], status.cpu_usage({"cpu0": (20, 10)}, {"cpu0": (10, 5)}))

    def test_memory_uses_available_and_keeps_zero_swap(self):
        result = status.memory_info("MemTotal: 100 kB\nMemAvailable: 40 kB\nMemFree: 10 kB\nCached: 20 kB\nSReclaimable: 5 kB\nShmem: 2 kB\nSwapTotal: 0 kB\nSwapFree: 0 kB\n")
        self.assertEqual(60 * 1024, result["used"])
        self.assertEqual(23 * 1024, result["cached"])
        self.assertEqual(0, result["swapUsed"])

    def test_missing_memory_is_error_instead_of_fake_zero(self):
        with self.assertRaises(ValueError):
            status.memory_info("")


if __name__ == "__main__":
    unittest.main()
