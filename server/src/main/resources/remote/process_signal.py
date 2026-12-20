import os
import signal
import sys

pid, expected_boot, expected_ticks, force = sys.argv[1:]
pid = int(pid)
if not hasattr(os, 'pidfd_open') or not hasattr(signal, 'pidfd_send_signal'):
    print('OPSMIND_PROCESS_UNSUPPORTED')
    sys.exit(1)
try:
    fd = os.pidfd_open(pid)
except ProcessLookupError:
    print('OPSMIND_PROCESS_CONFLICT')
    sys.exit(1)
except (OSError, NotImplementedError):
    print('OPSMIND_PROCESS_UNSUPPORTED')
    sys.exit(1)
try:
    try:
        with open('/proc/sys/kernel/random/boot_id', encoding='ascii') as f:
            current_boot = f.read().strip()
        with open('/proc/%d/stat' % pid, encoding='utf-8', errors='replace') as f:
            current_ticks = f.read().rsplit(')', 1)[1].split()[19]
    except (OSError, IndexError):
        print('OPSMIND_PROCESS_CONFLICT')
        sys.exit(1)
    if current_boot != expected_boot or current_ticks != expected_ticks:
        print('OPSMIND_PROCESS_CONFLICT')
        sys.exit(1)
    try:
        signal.pidfd_send_signal(fd, signal.SIGKILL if force == '1' else signal.SIGTERM)
    except ProcessLookupError:
        print('OPSMIND_PROCESS_CONFLICT')
        sys.exit(1)
    except (OSError, NotImplementedError):
        print('OPSMIND_PROCESS_UNSUPPORTED')
        sys.exit(1)
finally:
    os.close(fd)
