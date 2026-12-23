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

    def test_host_client_credentials_are_temporary_even_on_failure(self):
        for engine, program in [('mysql', 'mysql'), ('postgres', 'psql')]:
            with self.subTest(engine=engine), self.assertRaises(subprocess.TimeoutExpired):
                with database.client_login({'engine': engine}, 'fixture-credential', program, []) as cmd:
                    self.assertNotIn('fixture-credential', str(cmd))
                    path = Path(cmd[1].split('=', 1)[1])
                    self.assertTrue(path.is_file())
                    if database.os.name == 'posix':
                        self.assertEqual(0o600, path.stat().st_mode & 0o777)
                        self.assertIn('fixture-credential', path.read_text())
                    raise subprocess.TimeoutExpired(program, 10)
            self.assertFalse(path.exists())

    def test_container_credentials_use_stdin_and_cleanup_on_timeout(self):
        file = '/tmp/zops-db.0123456789'
        for engine, program in [('mysql', 'mysqldump'), ('postgres', 'pg_dump')]:
            target = {'engine': engine, 'source': 'docker', 'name': 'fixture-db'}
            with self.subTest(engine=engine), patch.object(database, 'run_cmd') as run:
                run.return_value = subprocess.CompletedProcess([], 0, file, '')
                with self.assertRaises(subprocess.TimeoutExpired):
                    with database.client_login(target, 'fixture:a\\b', program, []) as cmd:
                        self.assertIn(file, str(cmd))
                        self.assertNotIn('fixture:a', str(cmd))
                        raise subprocess.TimeoutExpired(program, 10)
                first = run.call_args_list[0]
                self.assertNotIn('fixture:a', str(first.args))
                expected = '*:*:*:*:fixture\\:a\\\\b\n' if engine == 'postgres' else '[client]\npassword="fixture:a\\\\b"\n'
                self.assertEqual(expected, first.kwargs['stdin_text'])
                self.assertEqual(['rm', '-f', '--', file], run.call_args.args[0][-4:])

    def test_account_management_sql_is_not_in_client_arguments(self):
        with patch.object(database.shutil, 'which', return_value='mysql'), patch.object(database, 'run_cmd') as run:
            run.return_value = subprocess.CompletedProcess([], 0, '', '')
            sql = "SELECT 'fixture-argument'"
            database.mysql_exec({'engine': 'mysql', 'dbUser': 'reader', 'dbPassword': 'fixture-pass'}, None, sql)
            self.assertNotIn('fixture-', str(run.call_args.args))
            self.assertEqual(sql + '\n', run.call_args.kwargs['stdin_text'])

    def test_redis_password_is_read_from_stdin_and_mongo_uses_private_file(self):
        for engine in ['redis', 'mongodb', 'postgres']:
            target = {'engine': engine, 'source': 'docker', 'name': 'fixture-db',
                      'dbUser': 'reader', 'dbPassword': 'fixture-secret'}
            calls = []

            def run(args, **kwargs):
                self.assertNotIn('fixture-secret', ' '.join(args))
                self.assertNotIn('fixture-secret', str(kwargs.get('env')))
                calls.append((args, kwargs.get('stdin_text')))
                out = '/tmp/zops-db.0123456789' if 'sh' in args else 'OK'
                return subprocess.CompletedProcess(args, 0, out, '')

            with self.subTest(engine=engine), patch.object(database, 'run_cmd', side_effect=run):
                if engine == 'redis':
                    self.assertTrue(database.redis_exec(target, {}, ['PING'])[0])
                    self.assertIn('--askpass', calls[0][0])
                    self.assertEqual('fixture-secret\n', calls[0][1])
                else:
                    if engine == 'mongodb':
                        self.assertTrue(database.mongo_exec(target, {}, 'db.version()')[0])
                        self.assertIn('readFileSync', calls[1][0][-1])
                    else:
                        self.assertTrue(database.pg_exec(target, {}, 'SELECT 1')[0])
                        self.assertIn('PGPASSFILE=/tmp/zops-db.0123456789', calls[1][0])
                    self.assertIn('fixture-secret', calls[0][1])
                    self.assertEqual('rm', calls[-1][0][-4])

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

