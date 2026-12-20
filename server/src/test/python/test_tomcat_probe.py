import base64
import contextlib
import io
import json
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[2] / 'main/resources/managed/tomcat_probe.py'

class TomcatProbeTest(unittest.TestCase):
    def run_probe(self, root, args=None, embedded=False):
        writes = []
        def command(words, **kwargs):
            if words[1] == 'list-unit-files':
                return subprocess.CompletedProcess(words, 0, 'tomcat.service enabled\nopsmind.service enabled\n', '')
            if words[1] == 'show':
                launch = 'java -jar opsmind.jar' if embedded else root + '/bin/catalina.sh run'
                return subprocess.CompletedProcess(words, 0, 'ExecStart=' + launch + '\nMainPID=0\nActiveState=inactive\nEnvironment=\nFragmentPath=/etc/systemd/system/tomcat.service\n', '')
            writes.append(words)
            return subprocess.CompletedProcess(words, 0, '', '')
        payload = base64.b64encode(json.dumps(args or {}).encode()).decode()
        output = io.StringIO()
        with patch.object(sys, 'argv', [str(SCRIPT), payload]), patch.object(sys, 'platform', 'linux'), patch('subprocess.run', side_effect=command), patch('os.path.realpath', side_effect=lambda p:p), patch('os.path.isfile', return_value=True), patch('os.path.isdir',return_value=True), patch('os.listdir',return_value=['ROOT']), patch('xml.etree.ElementTree.parse',return_value=ET.ElementTree(ET.fromstring('<Server><Host appBase="webapps" /></Server>'))), contextlib.redirect_stdout(output):
            try: runpy.run_path(str(SCRIPT), run_name='__main__')
            except SystemExit: pass
        return json.loads(output.getvalue()), writes

    def test_external_instance_and_directory_are_not_running_evidence(self):
        with tempfile.TemporaryDirectory() as root:
            for folder in ['bin','conf','webapps/ROOT']: Path(root,folder).mkdir(parents=True,exist_ok=True)
            Path(root,'bin/bootstrap.jar').write_bytes(b'')
            Path(root,'conf/server.xml').write_text('<Server><Service><Engine><Host appBase="webapps" /></Engine></Service></Server>')
            data, writes = self.run_probe('/opt/tomcat')
            self.assertEqual(len(data['instances']),1)
            self.assertEqual(data['instances'][0]['apps'][0]['state'],'UNKNOWN')
            self.assertEqual(writes,[])
            denied, writes = self.run_probe('/opt/tomcat', {'unit':'tomcat.service','identity':'0'*64,'action':'restart'})
            self.assertIn('error',denied)
            self.assertEqual(writes,[])

    def test_embedded_boot_not_selected(self):
        data,writes = self.run_probe('/opt/opsmind',embedded=True)
        self.assertEqual(data['instances'],[])
        self.assertEqual(writes,[])

if __name__ == '__main__': unittest.main()
