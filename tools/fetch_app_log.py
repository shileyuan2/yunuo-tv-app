"""向电视上的 App 发 dump 指令，把 doorbell.log 全文取回来存成文件。

用法： python fetch_app_log.py <输出路径>
没有回应（说明电视上还跑着旧版本，没有 cmd 通道）时会明确退出码 2。
"""
import json
import os
import sys
import time

import paho.mqtt.client as mqtt

HOST, PORT = "192.168.1.105", 1883
USER, PASS = "yototv", "YotoTV2026"
DIAG, CMD = "yototv/diag", "yototv/cmd"

out_path = sys.argv[1] if len(sys.argv) > 1 else "doorbell.log.txt"
got = {"text": None, "ver": None}


def on_connect(c, u, f, rc):
    c.subscribe(DIAG, 0)


def on_message(c, u, msg):
    try:
        obj = json.loads(msg.payload.decode("utf-8", "replace"))
    except Exception:
        return
    if obj.get("ver"):
        got["ver"] = obj["ver"]
    if obj.get("step") == "log":
        got["text"] = obj.get("text") or ""
    elif obj.get("step") == "hb":
        print("hb ver=%s connect=%s fg=%s" % (obj.get("ver"), obj.get("connect"), obj.get("fg")), flush=True)


client = mqtt.Client(client_id="yunuo-logfetch")
client.username_pw_set(USER, PASS)
client.on_connect = on_connect
client.on_message = on_message
client.connect(HOST, PORT, 10)
client.loop_start()
time.sleep(1.5)
client.publish(CMD, json.dumps({"cmd": "dump", "n": 120}, ensure_ascii=False), qos=1)
print("dump 指令已发送，等待回传…", flush=True)

deadline = time.time() + 20
while time.time() < deadline and got["text"] is None:
    time.sleep(0.5)
client.loop_stop()
client.disconnect()

if got["text"] is None:
    print("没有收到回传（电视上可能还是旧版本，未装 1.9.8）", flush=True)
    sys.exit(2)

with open(out_path, "w", encoding="utf-8") as f:
    f.write(got["text"].rstrip() + "\n")
print("已保存 %s（%d 字节，版本 %s）" % (out_path, os.path.getsize(out_path), got["ver"]), flush=True)
print("---- 尾部预览 ----", flush=True)
print("\n".join(got["text"].splitlines()[-20:]), flush=True)
