"""Local protocol fixture. Requires the development machine's existing paramiko."""
import base64
import hashlib
import pathlib
import socket
import sys
import threading
import paramiko

directory = pathlib.Path(sys.argv[1])
expected = (directory / 'client.pub').read_text().split()[1]
host_key = paramiko.RSAKey.generate(2048)

class Server(paramiko.ServerInterface):
    def get_allowed_auths(self, username):
        return 'publickey'

    def check_auth_publickey(self, username, key):
        with (directory / 'auth.log').open('a') as log:
            log.write('publickey\n')
        return paramiko.AUTH_SUCCESSFUL if username == 'fixture' and key.get_base64() == expected else paramiko.AUTH_FAILED

    def check_auth_password(self, username, password):
        with (directory / 'auth.log').open('a') as log:
            log.write('password\n')
        return paramiko.AUTH_FAILED

def serve(connection):
    transport = paramiko.Transport(connection)
    try:
        transport.add_server_key(host_key)
        transport.start_server(server=Server())
        while transport.is_active():
            transport.accept(1)
    except Exception:
        pass
    finally:
        transport.close()

listener = socket.socket()
listener.bind(('0.0.0.0', 0))
listener.listen(5)
fingerprint = 'SHA256:' + base64.b64encode(hashlib.sha256(host_key.asbytes()).digest()).decode().rstrip('=')
print(str(listener.getsockname()[1]) + ' ' + fingerprint, flush=True)
while True:
    connection, _ = listener.accept()
    threading.Thread(target=serve, args=(connection,), daemon=True).start()
