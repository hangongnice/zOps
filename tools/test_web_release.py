"""Release verification uses disposable fixtures, never the live deployment directory."""
from pathlib import Path
from zipfile import ZipFile
import shutil
import subprocess
import sys
import tempfile
import unittest

from build import verify_archive


class WebReleaseTest(unittest.TestCase):
    def test_distribution_requires_exact_paths_and_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            dist = root / 'dist'
            dist.mkdir()
            for name in ('index.html', 'team-index.html'):
                (dist / name).write_bytes(b'current')
            jar = root / 'test.jar'
            for extra, content in [('', b'current'), ('static/stale.js', b'current'),
                                   ('application-prod.yml', b'current'), ('', b'old')]:
                with ZipFile(jar, 'w') as out:
                    prefix = 'BOOT-INF/classes/'
                    for name in ('static/index.html', 'static/team-index.html',
                                 'com/aiops/config/DesktopLifecycle.class', 'com/aiops/monitor/MonitorController.class'):
                        out.writestr(prefix + name, content)
                    if extra:
                        out.writestr(prefix + extra, b'')
                if not extra and content == b'current':
                    self.assertEqual(2, verify_archive(jar, dist))
                else:
                    with self.assertRaises(SystemExit):
                        verify_archive(jar, dist)

    def test_base_and_template_import(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            dist = root / 'web/dist'
            (dist / 'assets').mkdir(parents=True)
            (dist / 'robots.txt').touch()
            router = root / 'web/src/router'
            router.mkdir(parents=True)
            (router / 'index.ts').write_text("const route = {path:'hosts/:id'}")
            check = root / 'tools/check_web_release.py'
            check.parent.mkdir()
            shutil.copyfile(Path(__file__).with_name(check.name), check)
            entry = '<base href="{}"><title>Page</title><meta name="robots" content="noindex"><meta name="description" content="entry"><link rel="icon" href="./icon.svg"><script src="./assets/page.js"></script>'
            (dist / 'index.html').write_text(entry.format('/'))
            (dist / 'team-index.html').write_text(entry.format('/team-edition/'))
            (dist / 'icon.svg').touch()
            (dist / 'assets/page.js').write_text('import(\x60./missing.js\x60)')
            def result():
                return subprocess.run([sys.executable, '-B', str(check)], capture_output=True, text=True)
            self.assertIn('missing-static-reference', result().stdout)
            (dist / 'assets/missing.js').touch()
            self.assertEqual(0, result().returncode)
            (dist / 'team-index.html').write_text(entry.format('/'))
            self.assertIn('invalid-entry-base', result().stdout)


if __name__ == '__main__':
    unittest.main()
