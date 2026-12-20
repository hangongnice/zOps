import builtins
import io
import os
import runpy
import signal
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

SCRIPT = Path(__file__).parents[2] / 'main' / 'resources' / 'remote' / 'process_signal.py'
BOOT = 'a1234567-1234-1234-1234-123456789012'


class SignalTest(unittest.TestCase):
    def execute(self, boot=BOOT, ticks='42', process_missing=False):
        stat = '123 (test process) S ' + '0 ' * 18 + ticks + ' 0'
        def fake_open(path, *args, **kwargs):
            if path.endswith('boot_id'):
                return io.StringIO(boot)
            if path.endswith('/stat'):
                return io.StringIO(stat)
            return builtins.open(path, *args, **kwargs)
        with patch.object(sys, 'argv', [str(SCRIPT), '123', BOOT, '42', '0']), \
             patch('builtins.open', side_effect=fake_open), \
             patch.object(os, 'pidfd_open', side_effect=ProcessLookupError if process_missing else None, return_value=77, create=True), \
             patch.object(os, 'close') as close, \
             patch.object(signal, 'pidfd_send_signal', create=True) as send, \
             patch('sys.stdout', new_callable=io.StringIO):
            try:
                runpy.run_path(str(SCRIPT), run_name='__main__')
                code = 0
            except SystemExit as exc:
                code = exc.code
            return code, send.call_args_list, close.call_args_list

    def test_matching_process_uses_held_pidfd(self):
        code, sent, closed = self.execute()
        self.assertEqual(0, code)
        self.assertEqual(77, sent[0].args[0])
        self.assertEqual(77, closed[0].args[0])

    def test_changed_pid_or_boot_cannot_receive_signal(self):
        for values in ({'ticks': '43'}, {'boot': 'different'}, {'process_missing': True}):
            code, sent, _ = self.execute(**values)
            self.assertEqual(1, code)
            self.assertEqual([], sent)


if __name__ == '__main__':
    unittest.main()
