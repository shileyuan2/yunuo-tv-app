"""从 PC 侧对门铃链路做一次旁路诊断：

1. 读 retained 的 yototv/status，看电视上的 App 现在是不是在线；
2. 拉 $SYS 里的订阅数、连接数，确认 broker 侧确实还有一条订阅；
3. 用与 HA 完全一致的那 108 字节报文发到 yototv/doorbell（QoS1）。

跑完让用户在电视上看有没有弹窗/响铃，就能把「App 收不到」和「HA 发的报文有问题」区分开。
"""
import sys
import time

import paho.mqtt.client as mqtt

HOST = "192.168.1.105"
PORT = 1883
USER = "yototv"
PASS = "YotoTV2026"
TOPIC = "yototv/doorbell"
STATUS_TOPIC = "yototv/status"
# HA 真实报文，逐字节照抄（用户 16:59:45 那条）
PAYLOAD = ('{"event":"doorbell","ts":1796979585,"title":"门铃",'
           '"message":"有客人来了，请开门","device":"凯迪仕门锁"}')

seen = {}


def on_connect(c, u, f, rc):
    print("connected rc=%s" % rc)
    c.subscribe([(STATUS_TOPIC, 1), ("$SYS/broker/clients/connected", 0),
                 ("$SYS/broker/subscriptions/count", 0), ("$SYS/broker/messages/received", 0)])


def on_message(c, u, msg):
    text = msg.payload.decode("utf-8", "replace")
    seen[msg.topic] = text
    print("<- [%s] retain=%s %r" % (msg.topic, msg.retain, text))


client = mqtt.Client(client_id="yunuo-diag-pc")
client.username_pw_set(USER, PASS)
client.on_connect = on_connect
client.on_message = on_message
client.connect(HOST, PORT, 10)
client.loop_start()
time.sleep(2.0)

print("payload bytes:", len(PAYLOAD.encode("utf-8")))
info = client.publish(TOPIC, PAYLOAD.encode("utf-8"), qos=1)
info.wait_for_publish(3)
print("publish rc=%s mid=%s" % (info.rc, info.mid))

time.sleep(4.0)
client.loop_stop()
client.disconnect()
print("status:", seen.get(STATUS_TOPIC))
print("subs:", seen.get("$SYS/broker/subscriptions/count"),
      "clients:", seen.get("$SYS/broker/clients/connected"))
sys.exit(0)
