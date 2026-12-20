"""从指定的 NTP 源单次校时，不启停或修改目标机的自动校时服务。"""
import os
import socket
import struct
import sys
import time


def sync_once(server):
    request = bytearray(48)
    request[0] = 0x23
    request[40:48] = os.urandom(8)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as client:
        client.settimeout(5)
        client.connect((server, 123))
        started = time.monotonic()
        client.send(request)
        response = client.recv(512)
        received = time.monotonic()
    if (len(response) < 48 or response[0] & 7 != 4
            or (response[0] >> 3) & 7 not in (3, 4)
            or response[0] >> 6 == 3 or not 1 <= response[1] <= 15
            or response[24:32] != request[40:48]):
        raise ValueError("NTP 返回无效或未同步的时间，未修改系统时间")
    seconds, fraction = struct.unpack("!II", response[40:48])
    if not seconds:
        raise ValueError("NTP 未返回有效时间，未修改系统时间")
    timestamp = seconds - 2208988800 + fraction / 2**32
    # 用往返耗时的一半补偿传输延迟；校时只调用一次系统时钟接口。
    time.clock_settime(time.CLOCK_REALTIME, timestamp + (received - started) / 2)
    return time.strftime("%Y-%m-%d %H:%M:%S %Z %z")


if __name__ == "__main__":
    try:
        print(sync_once(sys.argv[1]))
    except PermissionError:
        sys.exit("时间同步失败：SSH 账号需要 root 或 CAP_SYS_TIME 权限")
    except (OSError, ValueError) as error:
        sys.exit("时间同步失败：" + str(error))
