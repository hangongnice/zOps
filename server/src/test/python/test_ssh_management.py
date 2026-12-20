"""只操作临时目录；systemctl、sshd 和进程信号全部模拟。"""
import hashlib
import importlib.util
import os
from pathlib import Path
import shutil
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import MagicMock, patch

modules = {}
for name in ('fcntl', 'pwd'):
    try:
        __import__(name)
    except ImportError:
        modules[name] = MagicMock()
spec = importlib.util.spec_from_file_location('ssh_management', Path(__file__).resolve().parents[2] / 'main/resources/remote/ssh_management.py')
ssh = importlib.util.module_from_spec(spec)
with patch.dict(sys.modules, modules):
    spec.loader.exec_module(ssh)


class SshManagementTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.config = self.root / 'sshd_config'
        self.directory = self.root / 'sshd_config.d'
        self.directory.mkdir()
        self.keys = self.root / '.ssh'
        self.keys.mkdir()
        self.config.write_text('Include /etc/ssh/sshd_config.d/*.conf\n')
        for name, value in {'CONFIG': self.config, 'DROP_DIR': self.directory, 'DROP_IN': self.directory / '00-aiops-managed.conf'}.items():
            patch.object(ssh, name, value).start()
        patch.object(ssh, 'ssh_dir', return_value=self.keys).start()
        patch.object(ssh.pwd, 'getpwuid', return_value=SimpleNamespace(pw_name='qa', pw_dir=str(self.root))).start()
        patch.object(ssh.os, 'geteuid', return_value=1000, create=True).start()
        # Windows 回归仍使用真实临时文件替换；Linux 专属权限位和 no-follow 单独验证。
        for name in ('O_NOFOLLOW', 'O_NONBLOCK'):
            if not hasattr(os, name):
                patch.object(ssh.os, name, 0, create=True).start()
        if not hasattr(os, 'fchmod'):
            patch.object(ssh.os, 'fchmod', create=True).start()
        self.addCleanup(patch.stopall)

    def test_syntax_failure_restores_original_and_does_not_reload(self):
        original = self.config.read_text()
        def invalid():
            raise ValueError('sshd -t: Bad configuration option')
        for text in ('invalid configuration', 'test-2', 'test' * 1024):
            with self.assertRaisesRegex(ValueError, 'Bad configuration'):
                ssh.transaction(self.config, text, invalid)
            self.assertEqual(self.config.read_text(), original)

    def test_failed_new_file_is_removed_and_conflict_never_overwrites(self):
        target = self.directory / 'new.conf'
        with self.assertRaises(ValueError):
            ssh.transaction(target, 'invalid', lambda: (_ for _ in ()).throw(ValueError('failed')))
        self.assertFalse(target.exists())
        previous = self.config.read_text()
        with self.assertRaisesRegex(ValueError, '其他操作'):
            ssh.transaction(self.config, 'Port 2222', lambda: None, '0' * 64)
        self.assertEqual(self.config.read_text(), previous)

    def test_single_setting_preserves_other_managed_values_and_default_port(self):
        ssh.DROP_IN.write_text('# aiops-managed\nPasswordAuthentication yes\nPort 2222\n')
        with patch.object(ssh, 'run'), patch.object(ssh, 'unit', return_value='ssh.service'), patch.object(ssh, 'socket_unit', return_value=None), patch.object(ssh, 'sshd', return_value='sshd'), \
             patch.object(ssh, 'config_values', return_value=[{'key': 'port', 'value': '22'}]):
            result = ssh.save_setting({'key': 'port', 'value': '22'})
        self.assertTrue(result['needsReload'])
        self.assertIn('PasswordAuthentication yes', ssh.DROP_IN.read_text())
        self.assertIn('Port 22\n', ssh.DROP_IN.read_text())
        self.assertNotIn('Port 2222', ssh.DROP_IN.read_text())

    def test_precedence_failure_rolls_back_and_missing_include_writes_nothing(self):
        with patch.object(ssh, 'run'), patch.object(ssh, 'unit', return_value='ssh.service'), patch.object(ssh, 'socket_unit', return_value=None), patch.object(ssh, 'sshd', return_value='sshd'), \
             patch.object(ssh, 'config_values', return_value=[{'key': 'passwordauthentication', 'value': 'yes'}]):
            with self.assertRaisesRegex(ValueError, '覆盖'):
                ssh.save_setting({'key': 'passwordauthentication', 'value': 'no'})
        self.assertFalse(ssh.DROP_IN.exists())
        self.config.write_text('# no Include\n')
        with self.assertRaisesRegex(ValueError, '未启用 Include'):
            ssh.save_setting({'key': 'port', 'value': '22'})
        self.assertFalse(ssh.DROP_IN.exists())

    def test_addresses_and_injection_validation(self):
        self.assertEqual(ssh.setting_lines('listenaddress', '0.0.0.0,::'), ['ListenAddress 0.0.0.0', 'ListenAddress ::'])
        for key, value in [('port', '22;reboot'), ('port', '0'), ('listenaddress', 'example.com'), ('usedns', 'yes\nInclude /tmp/x')]:
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                ssh.setting_lines(key, value)

    @unittest.skipUnless(shutil.which('ssh-keygen'), '需要本地 ssh-keygen，仅生成临时测试密钥')
    def test_real_key_roundtrip_and_invalid_authorized_key_rollback(self):
        created = ssh.dispatch('create-key', {'name': 'temporary', 'algorithm': 'ed25519', 'passphrase': ''})
        self.assertEqual(created['items'][0]['name'], 'aiops-temporary')
        public = created['items'][0]['publicKey']
        exported = ssh.dispatch('private-key', {'name': 'temporary'})
        self.assertIn('OPENSSH PRIVATE KEY', exported['content'])
        empty_revision = hashlib.sha256(b'').hexdigest()
        ssh.dispatch('save-authorized-keys', {'content': public + '\n', 'revision': empty_revision})
        revision = hashlib.sha256((public + '\n').encode()).hexdigest()
        with self.assertRaises(ValueError):
            ssh.dispatch('save-authorized-keys', {'content': 'invalid public key', 'revision': revision})
        self.assertEqual((self.keys / 'authorized_keys').read_text(encoding='utf-8'), public + '\n')
        ssh.dispatch('delete-key', {'name': 'temporary'})
        self.assertFalse((self.keys / 'aiops-temporary').exists())
        self.assertTrue((self.keys / 'authorized_keys').exists())

    def test_cannot_delete_system_key_or_traverse_directory(self):
        for name in ('../id_rsa', '/etc/ssh/key', 'x\ny'):
            with self.assertRaises(ValueError):
                ssh.dispatch('delete-key', {'name': name})

    def test_stop_is_scheduled_and_stops_active_socket(self):
        calls = []
        def command(args, check=True):
            calls.append(args)
            if 'LoadState' in ' '.join(args):
                return 'loaded'
            if args[:2] == ['systemctl', 'is-active']:
                return 'active'
            return ''
        with patch.object(ssh, 'run', side_effect=command):
            self.assertEqual(ssh.dispatch('service', {'operation': 'stop'}), {'scheduled': True})
        self.assertTrue(any(call[0] == 'systemd-run' and '--on-active=3s' in call and 'ssh.socket' in call for call in calls))
        self.assertFalse(any(call[:2] == ['systemctl', 'stop'] for call in calls))

    def test_disabling_autostart_also_disables_enabled_socket(self):
        calls = []
        def command(args, check=True):
            calls.append(args)
            if 'LoadState' in ' '.join(args):
                return 'loaded'
            if args[:2] == ['systemctl', 'is-active']:
                return 'active'
            return 'disabled'
        with patch.object(ssh, 'run', side_effect=command):
            self.assertEqual(ssh.dispatch('service', {'operation': 'disable'}), {'scheduled': False})
        self.assertIn(['systemctl', 'disable', 'ssh.service', 'ssh.socket'], calls)

    def test_socket_controlled_port_change_is_not_reported_as_success(self):
        with patch.object(ssh, 'unit', return_value='ssh.service'), \
             patch.object(ssh, 'socket_unit', return_value='ssh.socket'), \
             patch.object(ssh, 'run', return_value='active'):
            with self.assertRaisesRegex(ValueError, 'socket'):
                ssh.save_setting({'key': 'port', 'value': '2222'})
        self.assertFalse(ssh.DROP_IN.exists())

    def test_sessions_use_logind_for_remote_ssh_tty_without_utmp(self):
        def command(args, check=True):
            if args == ['who', '-u']:
                return ''
            if args[1] == 'list-sessions':
                return '21 1000 alice - pts/1\n22 1000 alice - pts/2\n23 1000 alice - -\n'
            session = next(x for x in args[1:] if x.isdecimal())
            return {
                '21': 'Remote=yes\nService=sshd\nTTY=pts/1\nLeader=301\nName=alice\nRemoteHost=192.0.2.10\nTimestamp=2026-11-25 03:00:00',
                '22': 'Remote=no\nService=login\nTTY=pts/2\nLeader=302\nName=alice',
                '23': 'Remote=yes\nService=sshd\nTTY=tty1\nLeader=303\nName=alice',
            }[session]

        with patch.object(ssh, 'run', side_effect=command), \
             patch.object(ssh, 'process_identity', return_value='120') as identity:
            self.assertEqual(ssh.sessions(), [
                {'user': 'alice', 'terminal': 'pts/1', 'address': '192.0.2.10',
                 'loginTime': '2026-11-25 03:00:00', 'pid': 301, 'identity': '120'},
            ])
        identity.assert_called_once_with(301)

    def test_logind_without_tty_uses_the_verified_ssh_child(self):
        def command(args, check=True):
            if args == ['who', '-u']:
                return ''
            if args[1] == 'list-sessions':
                return '41 1000 alice - -'
            return ('Remote=yes\nService=sshd\nTTY=\nLeader=301\nName=alice\n'
                    'RemoteHost=192.0.2.10\nTimestamp=2026-11-25 03:00:00')

        def title(path):
            return {
                '/proc/402/cmdline': b'sshd-session: alice@pts/3\0',
                '/proc/403/cmdline': b'sshd-session: bob@pts/4\0',
            }[path.as_posix()]

        with patch.object(ssh, 'run', side_effect=command), \
             patch.object(ssh, 'process_identity', side_effect=lambda pid: str(pid + 10)), \
             patch.object(ssh.pathlib.Path, 'read_text', return_value='402 403 404'), \
             patch.object(ssh.pathlib.Path, 'read_bytes', autospec=True, side_effect=title), \
             patch.object(ssh.os.path, 'samefile', side_effect=lambda a, b: '/404/' not in str(b)):
            self.assertEqual(ssh.sessions(), [
                {'user': 'alice', 'terminal': 'pts/3', 'address': '192.0.2.10',
                 'loginTime': '2026-11-25 03:00:00', 'pid': 402, 'identity': '412'},
            ])

    def test_ambiguous_ssh_children_do_not_select_a_disconnect_target(self):
        titles = {
            '/proc/402/cmdline': b'sshd-session: alice@pts/3\0',
            '/proc/403/cmdline': b'sshd-session: alice@pts/4\0',
        }
        with patch.object(ssh.pathlib.Path, 'read_text', return_value='402 403'), \
             patch.object(ssh.pathlib.Path, 'read_bytes', autospec=True,
                          side_effect=lambda path: titles[path.as_posix()]), \
             patch.object(ssh.os.path, 'samefile', return_value=True), \
             patch.object(ssh, 'process_identity', side_effect=lambda pid: str(pid)):
            self.assertIsNone(ssh.ssh_child_pty(301, 'alice'))

    def test_sessions_keep_who_when_it_already_lists_ssh(self):
        with patch.object(ssh, 'run', return_value='alice pts/1 2026-11-25 03:00 . 301 (192.0.2.10)') as command, \
             patch.object(ssh, 'process_identity', return_value='120'):
            self.assertEqual(ssh.sessions(), [
                {'user': 'alice', 'terminal': 'pts/1', 'address': '192.0.2.10',
                 'loginTime': '2026-11-25 03:00', 'pid': 301, 'identity': '120'},
            ])
        command.assert_called_once_with(['who', '-u'], False)

    def test_changed_session_identity_never_sends_signal(self):
        row = {'pid': 123, 'identity': '10'}
        with patch.object(ssh, 'sessions', return_value=[row]), \
             patch.object(ssh, 'process_identity', return_value='11'), \
             patch.object(ssh.os, 'pidfd_open', return_value=99, create=True), \
             patch.object(ssh.os, 'close'), \
             patch.object(ssh.signal, 'pidfd_send_signal', create=True) as send:
            with self.assertRaisesRegex(ValueError, '已变化'):
                ssh.dispatch('disconnect', row)
            send.assert_not_called()

    @unittest.skipUnless(os.name == 'posix', 'O_NOFOLLOW 的真实校验需要 Linux')
    def test_symlink_target_is_rejected(self):
        target = self.root / 'outside'
        target.write_text('keep')
        link = self.directory / 'linked'
        link.symlink_to(target)
        with self.assertRaises(ValueError):
            ssh.replace_file(link, 'changed')
        self.assertEqual(target.read_text(), 'keep')


if __name__ == '__main__':
    unittest.main()
