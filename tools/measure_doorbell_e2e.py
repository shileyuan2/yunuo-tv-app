"""端到端计时：真实门铃从 NAS 侦测到 App 出声。

并行记录三路：
1. NAS watcher.log 的 REAL EVENT 行（每秒抓一次 tail，用它的行时间戳）
2. broker 上 yototv/doorbell 消息到达 PC 的时刻（毫秒）+ 报文里的 ts
3. App 发到 yototv/diag 的 parsed / banner / sound 三条（带 at 毫秒）

用法：python measure_doorbell_e2e.py [seconds]
结果同时写控制台和同目录的 doorbell_e2e.log。
"""
import json
import os
import queue
import re
import sys
import threading
import time

import paramiko
import paho.mqtt.client as mqtt

HOST, PORT = "192.168.1.105", 1883
USER, PASS = "yototv", "YotoTV2026"
DIAG, DOORBELL = "yototv/diag", "yototv/doorbell"
WATCHER_LOG = "/opt/lock-watcher/watcher.log"
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "doorbell_e2e.log")

seconds = int(sys.argv[1]) if len(sys.argv) > 1 else 180

lines = []
lock = threading.Lock()


def emit(text):
    stamp = time.strftime("%H:%M:%S")
    row = "[%s.%03d] %s" % (stamp, int(time.time() * 1000) % 1000, text)
    with lock:
        lines.append(row)
        print(row, flush=True)
    with open(OUT, "a", encoding="utf-8") as f:
        f.write(row + "\n")


def watcher_thread():
    try:
        c = paramiko.SSHClient()
        c.set_missing_host_key_policy(paramiko.AutoAddPolicy())
        c.connect(os.environ["FN_HOST"], username=os.environ["FN_USER"],
                  password=os.environ["FN_PASS"], timeout=10)
    except Exception as exc:
        emit("NAS 连不上，跳过 watcher.log: %r" % exc)
        return
    seen = set()
    end = time.time() + seconds
    while time.time() < end:
        try:
            i, o, e = c.exec_command("tail -n 30 " + WATCHER_LOG, timeout=15)
            chunk = o.read().decode("utf-8", "replace")
            e.read()
        except Exception as exc:
            emit("读 watcher.log 失败: %r" % exc)
            time.sleep(3)
            continue
        for raw in chunk.splitlines():
            line = raw.strip()
            if not line or line in seen:
                continue
            seen.add(line)
            if any(k in line for k in ("REAL EVENT", "big traffic")):
                emit("NAS  watcher: " + line)
        time.sleep(1)
    try:
        c.close()
    except Exception:
        pass


msgq = queue.Queue()


def on_connect(c, u, f, rc):
    c.subscribe([(DOORBELL, 1), (DIAG, 0)])


def on_message(c, u, msg):
    msgq.put((msg.topic, msg.payload.decode("utf-8", "replace"), time.time()))


threading.Thread(target=watcher_thread, daemon=True).start()

client = mqtt.Client(client_id="yunuo-e2e-pc")
client.username_pw_set(USER, PASS)
client.on_connect = on_connect
client.on_message = on_message
client.connect(HOST, PORT, 10)
client.loop_start()

emit("开始计时，窗口 %d 秒（请现在去按门铃）" % seconds)
end = time.time() + seconds
while time.time() < end:
    try:
        topic, payload, at = msgq.get(timeout=1)
    except queue.Empty:
        continue
    ms = int(at * 1000)
    if topic == DOORBELL:
        emit("BROKER 收到门铃 %s bytes=%d" % (payload[:120], len(payload.encode("utf-8"))))
        try:
            ts = json.loads(payload).get("ts")
            if isinstance(ts, (int, float)) and ts > 0:
                emit("报文 ts=%d  与本地时钟差 %+d ms" % (ts, ts * 1000 - ms))
        except Exception:
            pass
    else:
        emit("APP   diag " + payload[:200])

client.loop_stop()
client.disconnect()
emit("计时结束")
