"""采样小米路由器 host_info 的速率字段，看它的刷新周期有多粗。

每 200ms 查一次 34-fa-1c 那台门锁的 up_speed/down_speed，值一变化就打一行，
用来判断「按压后流量多久才会反映到路由器统计里」，以及加快轮询到底有没有用。

用法：python router_speed_sample.py [seconds]
"""
import json
import sys
import time
import urllib.request

ROUTER = "http://192.168.1.1"
PASSWORD = "743grg4u9TefbwK"
MAC = "34-fa-1c"
seconds = int(sys.argv[1]) if len(sys.argv) > 1 else 30


def login():
    req = urllib.request.Request(
        ROUTER + "/cgi-bin/luci/admin/login",
        data=json.dumps({"method": "do", "login": {"password": PASSWORD}}).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    return json.loads(urllib.request.urlopen(req, timeout=5).read().decode()).get("stok", "")


def read(stok):
    req = urllib.request.Request(
        "%s/stok=%s/admin/uci" % (ROUTER, stok),
        data=json.dumps({"method": "get", "hosts_info": {"table": "host_info"}}).encode(),
        headers={"Content-Type": "application/json", "Referer": ROUTER + "/"},
        method="POST",
    )
    d = json.loads(urllib.request.urlopen(req, timeout=3).read().decode())
    for h in d.get("hosts_info", {}).get("host_info", []):
        info = list(h.values())[0]
        if MAC in info.get("mac", "").lower():
            return info.get("up_speed"), info.get("down_speed")
    return None, None


stok = login()
print("login ok=%s" % bool(stok), flush=True)
last = None
end = time.time() + seconds
while time.time() < end:
    t0 = time.time()
    try:
        up, down = read(stok)
    except Exception as exc:
        print("%.3f 读取失败 %r" % (t0 % 60, exc), flush=True)
        time.sleep(0.4)
        continue
    if (up, down) != last:
        print("%.3f up=%s down=%s   (响应 %.0fms)" % (t0 % 60, up, down, (time.time() - t0) * 1000), flush=True)
        last = (up, down)
    time.sleep(0.2)
print("done", flush=True)
