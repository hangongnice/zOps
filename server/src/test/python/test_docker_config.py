import importlib.util
import json
from contextlib import nullcontext
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location(
    "docker_config", Path(__file__).resolve().parents[2] / "main/resources/remote/docker_config.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class DockerConfigTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "daemon.json"
        self.original = b'{"debug":true,"log-opts":{"max-size":"10m"}}'
        self.path.write_bytes(self.original)
        patch.object(module, "lock", side_effect=lambda _: nullcontext()).start()
        patch.object(module.os, "chown", create=True).start()
        self.run = patch.object(module, "run", return_value="OK").start()
        self.addCleanup(patch.stopall)
        self.args = ["dockerd", "-H", "fd://"]

    def save(self, value):
        before = module.view(self.path)
        return module.save(self.path, self.args, {"content": json.dumps(value), "revision": before["revision"]})

    def test_save_validates_before_write_and_keeps_private_backup(self):
        result = self.save({"debug": True, "registry-mirrors": ["https://mirror.example"]})
        self.assertTrue(result["pendingRestart"])
        self.assertEqual(Path(result["backupPath"]).read_bytes(), self.original)
        self.assertEqual(json.loads(self.path.read_text())["registry-mirrors"], ["https://mirror.example"])
        self.assertEqual(self.run.call_args.args[0][:3], ["dockerd", "-H", "fd://"])
        self.assertIn("--validate", self.run.call_args.args[0])
        self.assertFalse(any("restart" in call.args[0] for call in self.run.call_args_list))

    def test_daemon_respects_custom_config_path_and_preserves_startup_flags(self):
        for option in (["--config-file=/srv/docker/custom.json"], ["--config-file", "/srv/docker/custom.json"]):
            with self.subTest(option=option):
                self.run.side_effect = ["unix:///var/run/docker.sock", "123"]
                arguments = ["dockerd", "-H", "fd://"] + option + ["--containerd=/run/containerd/containerd.sock"]
                with patch.dict(module.os.environ, {"DOCKER_HOST": ""}), \
                        patch.object(Path, "read_bytes", return_value=("\0".join(arguments) + "\0").encode()), \
                        patch.object(Path, "resolve", return_value=Path("/usr/bin/dockerd")), \
                        patch.object(Path, "is_symlink", return_value=False):
                    config, flags = module.daemon()
                self.assertEqual(config.as_posix(), "/srv/docker/custom.json")
                self.assertEqual(flags, [str(Path("/usr/bin/dockerd")), "-H", "fd://", "--containerd=/run/containerd/containerd.sock"])

    def test_validation_failure_leaves_original_and_no_pending_change(self):
        self.run.side_effect = ValueError("unknown option")
        with self.assertRaisesRegex(ValueError, "unknown option"):
            self.save({"log-driver": "test-invalid"})
        self.assertEqual(self.path.read_bytes(), self.original)
        self.assertFalse(module.pending_path(self.path).exists())

    def test_unmanaged_settings_must_be_preserved(self):
        with self.assertRaisesRegex(ValueError, "原值"):
            self.save({"unmanaged-option": True})
        self.assertEqual(self.path.read_bytes(), self.original)
        self.run.assert_not_called()

    def test_stale_revision_is_rejected_before_validation(self):
        revision = module.view(self.path)["revision"]
        self.path.write_bytes(b'{"debug":false}')
        with self.assertRaisesRegex(ValueError, "其他操作修改"):
            module.save(self.path, self.args, {"content": "{}", "revision": revision})
        self.assertEqual(self.path.read_bytes(), b'{"debug":false}')
        self.run.assert_not_called()

    def test_manual_write_during_validation_is_preserved(self):
        def validate(_args):
            self.path.write_bytes(b'{"debug":false}')
            return "OK"
        self.run.side_effect = validate
        with self.assertRaisesRegex(ValueError, "校验期间"):
            self.save({"live-restore": True})
        self.assertEqual(self.path.read_bytes(), b'{"debug":false}')
        self.assertFalse(module.pending_path(self.path).exists())

    def test_repeated_saves_keep_backup_of_original_running_config(self):
        first = self.save({"debug": False})
        second = self.save({"live-restore": True})
        self.assertEqual(first["backupPath"], second["backupPath"])
        self.assertEqual(Path(second["backupPath"]).read_bytes(), self.original)

    def test_restart_success_clears_pending_and_keeps_saved_config(self):
        saved = self.save({"live-restore": True})
        result = module.restart(self.path, self.args, {"revision": saved["revision"]})
        self.assertFalse(result["pendingRestart"])
        self.assertEqual(json.loads(self.path.read_text()), {"live-restore": True})
        self.assertTrue(Path(saved["backupPath"]).exists())

    def test_failed_restart_restores_original_and_recovers_service(self):
        saved = self.save({"debug": False})
        self.run.side_effect = ["OK", ValueError("daemon failed"), "OK", "29.9.2"]
        with self.assertRaisesRegex(ValueError, "已恢复原配置和服务"):
            module.restart(self.path, self.args, {"revision": saved["revision"]})
        self.assertEqual(self.path.read_bytes(), self.original)
        self.assertFalse(module.pending_path(self.path).exists())

    def test_failed_restart_removes_new_config_when_original_was_missing(self):
        self.path.unlink()
        saved = self.save({"debug": False})
        self.run.side_effect = ["OK", ValueError("daemon failed"), "OK", "29.9.2"]
        with self.assertRaisesRegex(ValueError, "已恢复原配置和服务"):
            module.restart(self.path, self.args, {"revision": saved["revision"]})
        self.assertFalse(self.path.exists())

    def test_restart_never_overwrites_later_manual_changes(self):
        saved = self.save({"debug": False})
        self.path.write_bytes(b'{"log-driver":"local"}')
        with self.assertRaisesRegex(ValueError, "配置已变化"):
            module.restart(self.path, self.args, {"revision": saved["revision"]})
        self.assertEqual(self.path.read_bytes(), b'{"log-driver":"local"}')

    def test_restart_failure_does_not_overwrite_concurrent_manual_edit(self):
        saved = self.save({"debug": False})

        def run(args, **_):
            if "restart" in args:
                self.path.write_bytes(b'{"log-driver":"local"}')
                raise ValueError("restart failed")
            return "OK"

        self.run.side_effect = run
        with self.assertRaisesRegex(ValueError, "新的配置修改"):
            module.restart(self.path, self.args, {"revision": saved["revision"]})
        self.assertEqual(self.path.read_bytes(), b'{"log-driver":"local"}')

    def test_backup_metadata_write_failure_keeps_original(self):
        with patch.object(module, "replace", side_effect=OSError("disk full")):
            with self.assertRaisesRegex(OSError, "disk full"):
                self.save({"debug": False})
        self.assertEqual(self.path.read_bytes(), self.original)

    def test_config_write_failure_removes_new_pending_record(self):
        original_replace = module.replace

        def replace(path, data, source=None):
            if path == self.path:
                raise OSError("disk full")
            return original_replace(path, data, source)

        with patch.object(module, "replace", side_effect=replace):
            with self.assertRaisesRegex(OSError, "disk full"):
                self.save({"debug": False})
        self.assertEqual(self.path.read_bytes(), self.original)
        self.assertFalse(module.pending_path(self.path).exists())


if __name__ == "__main__":
    unittest.main()
