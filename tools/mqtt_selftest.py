"""门铃 MQTT 自测：连 NAS broker → 订阅 yototv/doorbell → 自己发一条样例 → 校验往返。

用于在没有电视的情况下先确认链路、账号和主题都对。
"""
import json
import sys
import time

import paho.mqtt.client as mqtt

HOST = "192.168.1.105"
PORT = 1883
USER = "yototv"
PASSWORD = "YotoTV2026"
TOPIC = "yototv/doorbell"

got = {}


def on_connect(client, userdata, flags, rc, properties=None):
    print("connected rc=%s" % rc)
    client.subscribe(TOPIC, qos=1)


def on_message(client, userdata, msg):
    got["payload"] = msg.payload.decode("utf-8", "replace")
    got["at"] = time.time()
    print("received:", got["payload"])


def main():
    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="yunuo-pc-selftest")
    client.username_pw_set(USER, PASSWORD)
    client.on_connect = on_connect
    client.on_message = on_message
    client.connect(HOST, PORT, 15)
    client.loop_start()
    time.sleep(1.2)

    payload = json.dumps(
        {"event": "doorbell", "ts": int(time.time()), "title": "门铃",
         "message": "有客人来了", "device": "凯迪仕门锁"},
        ensure_ascii=False,
    )
    sent = time.time()
    client.publish(TOPIC, payload, qos=1)

    for _ in range(40):
        if "payload" in got:
            break
        time.sleep(0.05)

    client.loop_stop()
    client.disconnect()

    if "payload" not in got:
        print("FAIL: subscribed but got no message in 2s")
        return 1
    latency_ms = (got["at"] - sent) * 1000
    print("OK payload=%s latency=%.0fms" % (got["payload"], latency_ms))
    return 0


if __name__ == "__main__":
    sys.exit(main())
