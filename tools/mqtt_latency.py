"""量一下「PC 发出指令 -> 电视上开始播放」的端到端延迟。

做法：发 cmd=test，记录 PC 侧发送时刻（毫秒），再等 diag 里 parsed/banner/sound 三条回报，
用它们的 at 字段减去发送时刻。前提是 PC 与电视时钟一致（都走 NTP，同一局域网）。
"""
import json
import sys
import time

import paho.mqtt.client as mqtt

HOST, PORT = "192.168.1.105", 1883
USER, PASS = "yototv", "YotoTV2026"
DIAG, CMD = "yototv/diag", "yototv/cmd"

send_at = None
rows = []


def on_connect(c, u, f, rc):
    c.subscribe([(DIAG, 0)], qos=0)


def on_message(c, u, msg):
    try:
        data = json.loads(msg.payload.decode("utf-8", "replace"))
    except Exception:
        return
    if send_at is None:
        return
    step = data.get("step")
    if step in ("parsed", "banner", "sound"):
        rows.append((step, data.get("at", 0) - send_at))


client = mqtt.Client(client_id="yunuo-latency-pc")
client.username_pw_set(USER, PASS)
client.on_connect = on_connect
client.on_message = on_message
client.connect(HOST, PORT, 10)
client.loop_start()
time.sleep(1.2)

send_at = int(time.time() * 1000)
client.publish(CMD, json.dumps({"cmd": "test"}, ensure_ascii=False), qos=1)
print("sent at %d" % send_at, flush=True)

time.sleep(10)
client.loop_stop()
client.disconnect()

names = {"parsed": "解出事件", "banner": "横幅窗口拉起", "sound": "开始播放"}
for step, delta in rows:
    print("%-14s +%d ms" % (names.get(step, step), delta))
if not rows:
    print("没收到 diag 回报：电视可能没连上 broker")
    sys.exit(2)
