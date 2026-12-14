"""监听 yototv/diag（App 的取证通道），可选先发一条 cmd 指令。

用法： python mqtt_watch.py [seconds] [cmd]
  seconds 默认 40；cmd 可为 ping / dump / test，留空则只监听。
"""
import json
import sys
import time

import paho.mqtt.client as mqtt

HOST, PORT = "192.168.1.105", 1883
USER, PASS = "yototv", "YotoTV2026"
DIAG, CMD = "yototv/diag", "yototv/cmd"

seconds = int(sys.argv[1]) if len(sys.argv) > 1 else 40
cmd = sys.argv[2] if len(sys.argv) > 2 else ""

hits = 0


def on_connect(c, u, f, rc):
    print("connected rc=%s" % rc, flush=True)
    c.subscribe([(DIAG, 0), ("yototv/status", 1)])


def on_message(c, u, msg):
    global hits
    hits += 1
    text = msg.payload.decode("utf-8", "replace")
    ts = time.strftime("%H:%M:%S")
    print("[%s] %s %s" % (ts, msg.topic, text), flush=True)


client = mqtt.Client(client_id="yunuo-diag-pc-2")
client.username_pw_set(USER, PASS)
client.on_connect = on_connect
client.on_message = on_message
client.connect(HOST, PORT, 10)
client.loop_start()
time.sleep(1.5)

if cmd == "ping":
    client.publish(CMD, json.dumps({"cmd": "ping"}), qos=1)
elif cmd == "dump":
    client.publish(CMD, json.dumps({"cmd": "dump", "n": 60}, ensure_ascii=False), qos=1)
elif cmd == "test":
    client.publish(CMD, json.dumps({"cmd": "test"}, ensure_ascii=False), qos=1)
elif cmd:
    client.publish(CMD, cmd, qos=1)
print("sent cmd=%r, listening %ss" % (cmd, seconds), flush=True)

time.sleep(seconds)
client.loop_stop()
client.disconnect()
print("done, %d messages" % hits, flush=True)
