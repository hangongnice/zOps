import contextlib
import importlib.util
import io
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location(
    'database_manage', Path(__file__).resolve().parents[2] / 'main/resources/remote/database_manage.py')
database = importlib.util.module_from_spec(spec)
spec.loader.exec_module(database)


class DatabaseBackupRestoreTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.file = Path(temporary.name) / 'opsmind_e2e_sample-20261125-010000.sql'
        self.dump = (b'-- Current Database: `opsmind_e2e_sample`\nUSE `opsmind_e2e_sample`;\n'
                     b'SELECT 1;\n-- Dump completed on 2026-11-25 01:00:00\n')
        self.file.write_bytes(self.dump)
        backup_dir = patch.object(database, 'BACKUP_DIR', temporary.name)
        backup_dir.start()
        self.addCleanup(backup_dir.stop)

    def restore(self):
        return database.do_backup_restore(
            {'engine': 'mysql', 'source': 'docker', 'name': 'opsmind-e2e-mariadb'}, None,
            {'file': self.file.name, 'database': 'opsmind_e2e_sample'})

    def test_missing_mysql_client_is_probed_before_backup_is_opened(self):
        def run(args, *, stdin, **kwargs):
            if args[4] == 'mysql':
                self.assertEqual('--version', args[-1])
                self.assertEqual(subprocess.DEVNULL, stdin)
                return subprocess.CompletedProcess(args, 126, b'', b'exec: "mysql": executable file not found in $PATH')
            if args[-1] == '--version':
                self.assertEqual(subprocess.DEVNULL, stdin)
            else:
                self.assertEqual(self.dump, stdin.read())
            return subprocess.CompletedProcess(args, 0, b'', b'')

        with patch.object(database.subprocess, 'run', side_effect=run) as cli:
            self.assertEqual(self.restore()[0]['name'], self.file.name)
        self.assertEqual([call.args[0][4] for call in cli.call_args_list], ['mysql', 'mariadb', 'mariadb'])

    def test_lists_and_deletes_only_backups_of_the_selected_engine(self):
        pg = self.file.with_name("inventory-20261202-010000.sql")
        pg.write_bytes(b"-- PostgreSQL database dump\n")
        self.assertEqual([pg.name], [f["name"] for f in database.do_backups_list({}, "postgres")])
        self.assertEqual([self.file.name], [f["name"] for f in database.do_backups_list({}, "mysql")])
        with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()):
            database.do_backup_delete({"file": pg.name}, "mysql")
        self.assertTrue(pg.exists())

    def test_sql_error_does_not_replay_backup(self):
        failure = subprocess.CompletedProcess([], 1, b'', b'ERROR 1146: table not found')
        found = subprocess.CompletedProcess([], 0, b'mysql client', b'')
        with patch.object(database.subprocess, 'run', side_effect=[found, failure]) as cli:
            with contextlib.redirect_stdout(io.StringIO()) as output, self.assertRaises(SystemExit):
                self.restore()
        self.assertEqual([call.args[0][4] for call in cli.call_args_list], ['mysql', 'mysql'])
        self.assertEqual(cli.call_args_list[0].args[0][-1], '--version')
        self.assertIn('ERROR 1146: table not found', output.getvalue())

    def test_old_dump_must_be_complete_and_match_its_original_database(self):
        for dump, target in ((self.dump, 'other'), (self.dump[:-27], 'opsmind_e2e_sample'),
                             (self.dump.replace(b'SELECT 1;', b'USE `other`;'), 'opsmind_e2e_sample'),
                             (b'SELECT 1;', 'opsmind_e2e_sample')):
            with self.subTest(target=target, dump=dump), self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()):
                database.validate_restore_file(io.BytesIO(dump), target)

    def test_unpublished_output_is_never_listed_and_retries_cannot_clobber_an_older_backup(self):
        target = {'engine': 'mysql', 'source': 'systemd'}
        payload = {'database': 'opsmind_e2e_sample'}
        def dump(cmd, *, stdout, **kwargs):
            self.assertNotIn('--databases', cmd)
            self.assertEqual(payload['database'], cmd[-1])
            self.assertFalse(any(name['name'].endswith('.part') for name in database.do_backups_list({})))
            stdout.write(b'SELECT 1;\n')
            return subprocess.CompletedProcess(cmd, 0, stderr=b'')

        with patch.object(database.shutil, 'which', return_value='mysqldump'), patch.object(database.subprocess, 'run', side_effect=dump):
            database.do_backup_create(target, None, payload)
            files = database.do_backup_create(target, None, payload)
        self.assertEqual(3, len(files))
        new = next(row['name'] for row in files if row['name'] != self.file.name)
        with self.file.with_name(new).open('rb') as fp:
            database.validate_restore_file(fp, payload['database'])
            with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()):
                database.validate_restore_file(fp, 'drill')
            fp.seek(0)
            partial = io.BytesIO(fp.read()[:-24])
            with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()):
                database.validate_restore_file(partial, payload['database'])

        def interrupt(cmd, *, stdout, timeout, **kwargs):
            stdout.write(b'partial')
            self.assertEqual({row['name'] for row in files}, {row['name'] for row in database.do_backups_list({})})
            raise subprocess.TimeoutExpired(cmd, timeout)
        with patch.object(database.shutil, 'which', return_value='mysqldump'), patch.object(database.subprocess, 'run', side_effect=interrupt):
            with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()):
                database.do_backup_create(target, None, payload)
        self.assertEqual({row['name'] for row in files}, {p.name for p in self.file.parent.iterdir()})
        self.assertEqual(self.dump, self.file.read_bytes())


class DatabaseTuningResultTest(unittest.TestCase):
    def test_partial_runtime_failure_only_persists_confirmed_parameters(self):
        with tempfile.TemporaryDirectory() as temp:
            config = Path(temp) / 'my.cnf'
            config.write_text('[mysqld]\n', encoding='utf8')
            result = [(True, '', ''), (True, '250', ''), (False, '', 'read only')]
            with patch.object(database, 'host_config_path', return_value=str(config)), patch.object(database, 'mysql_exec', side_effect=result):
                with contextlib.redirect_stdout(io.StringIO()) as output, self.assertRaises(SystemExit):
                    database.do_update_variables({'engine':'mysql'}, None, {'variables':[
                        {'param':'max_connections','value':250}, {'param':'thread_stack','value':32768}]})
            self.assertIn('read only', output.getvalue())
            self.assertIn('max_connections', output.getvalue())
            self.assertEqual('[mysqld]\nmax_connections=250\n', config.read_text(encoding='utf8'))

    def test_rejection_and_adjusted_readback_do_not_claim_runtime_success(self):
        for calls in ([(False, '', 'access denied')], [(True, '', ''), (True, '10', '')]):
            with self.subTest(calls=calls), patch.object(database, 'host_config_path', return_value=''), patch.object(database, 'mysql_exec', side_effect=calls):
                with contextlib.redirect_stdout(io.StringIO()) as output, self.assertRaises(SystemExit):
                    database.do_update_variables({'engine':'mysql'}, None, {'variables':[{'param':'max_connections','value':150}]})
                self.assertIn('"ok": false', output.getvalue())

