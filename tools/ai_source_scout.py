#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
AI 找源侦察器（跑在云主机，不占电视资源）

流程：候选池 → 归一化成 MacCMS 根地址 → 实盘校验（能否列片、能否出播放地址）
      → 测三次延迟取中位数 → 打分 → 输出 ai_sources.json

输出格式与 App 的 ApiLine 对齐：
{"revision": 2026120601, "sources": [{"id","name","baseUrls":["https://xxx/"],"score","note"}]}

用法: python3 ai_source_scout.py [-o 输出路径] [--limit N]
"""
import argparse
import json
import os
import re
import statistics
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlsplit, urlunsplit

import requests

UA = "okhttp/4.12.0"
TIMEOUT = (5, 9)

# 兜底候选池：只在内置 pool 文件缺失时用
POOLS = [
    "https://raw.githubusercontent.com/gaotianliuyun/gao/master/0821.json",
    "https://raw.githubusercontent.com/gaotianliuyun/gao/master/js.json",
    "https://raw.githubusercontent.com/qist/tvbox/master/jsm.json",
]

POOLS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "candidate_pools.json")


def pool_urls() -> list:
    """优先读采集器产出的候选池（可达 200 个配置），没有就回退内置 3 个。"""
    try:
        with open(POOLS_FILE, encoding="utf-8") as fh:
            data = json.load(fh)
        urls = [p.get("url") for p in (data.get("pools") or []) if p.get("url")]
        if urls:
            return urls
    except Exception:
        pass
    return list(POOLS)


def normalize(raw: str) -> str:
    """把各种写法的地址归一成 MacCMS 根：https 开头、以 / 结尾、无 query。"""
    raw = (raw or "").strip()
    if not raw:
        return ""
    if raw.startswith("http://"):
        raw = "https://" + raw[len("http://"):]
    if not raw.startswith("https://"):
        return ""
    parts = urlsplit(raw)
    if not parts.netloc:
        return ""
    path = parts.path or "/"
    if not path.endswith("/"):
        path += "/"
    return urlunsplit(("https", parts.netloc, path, "", ""))


def collect() -> dict:
    """并发拉所有候选池，挖 MacCMS 地址；返回 {地址: {"name":..., "seen":出现次数}}"""
    urls = pool_urls()
    found = {}
    lock = threading.Lock()

    def fetch(url):
        try:
            data = requests.get(url, headers={"User-Agent": UA}, timeout=10).json()
        except Exception:
            return
        local = {}
        sites = data.get("sites")
        if isinstance(sites, dict):
            sites = list(sites.values())
        if isinstance(sites, str):
            sites = [sites]
        for site in sites or []:
            # 有的配置把 sites 写成字符串或字符串数组，只能当纯地址处理
            if isinstance(site, str):
                api, name = site, ""
            elif isinstance(site, dict):
                api = site.get("api") or site.get("url") or site.get("ext") or ""
                name = str(site.get("name") or "").strip()
            else:
                continue
            if not isinstance(api, str):
                continue
            base = normalize(api)
            if not base:
                continue
            name = name or urlsplit(base).netloc
            local.setdefault(base, name[:20])
        if local:
            with lock:
                for base, name in local.items():
                    cur = found.get(base)
                    if cur:
                        cur["seen"] += 1
                    else:
                        found[base] = {"name": name, "seen": 1}

    with ThreadPoolExecutor(max_workers=16) as pool:
        list(pool.map(fetch, urls))
    print(f"池子 {len(urls)} 个 → 候选 {len(found)} 个", file=sys.stderr)
    return found


def timed_get(url: str, rounds: int = 3):
    costs, ok = [], 0
    last = None
    for _ in range(rounds):
        started = time.time()
        try:
            r = requests.get(url, headers={"User-Agent": UA}, timeout=TIMEOUT)
            costs.append(int((time.time() - started) * 1000))
            if r.status_code == 200 and '"list"' in r.text[:20000]:
                ok += 1
                last = r.text
        except Exception:
            costs.append(9000)
    return ok, (int(statistics.median(costs)) if costs else 0), last


def probe(item):
    base, name = item
    ok, ms, body = timed_get(base + "?ac=videolist&pg=1")
    if ok == 0 or not body:
        return None
    play = ""
    try:
        lst = json.loads(body).get("list") or []
        for vod in lst:
            urls = [seg.split("$", 1)[-1] for seg in str(vod.get("vod_play_url") or "").split("#")]
            m3u8 = next((u for u in urls if ".m3u8" in u.lower()), "")
            play = m3u8 or next((u for u in urls if u.startswith("http")), "")
            if play:
                break
    except Exception:
        pass
    # 速度分：越快越高；有播放地址再加一点，说明它能真播
    speed = max(0, 100 - ms // 12)
    score = int(speed * (0.4 + 0.6 * ok / 3) + (6 if play else 0))
    return {
        "id": re.sub(r"[^a-z0-9]+", "_", urlsplit(base).netloc.lower()).strip("_")[:40] or "src",
        "name": name,
        "baseUrls": [base],
        "score": min(100, score),
        "note": f"{ms}ms · {'可播' if play else '仅列表'}",
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("-o", "--out", default="ai_sources.json")
    ap.add_argument("--limit", type=int, default=30)
    ap.add_argument("--probe-limit", type=int, default=60, help="实测多少个候选（按被推荐次数优先）")
    args = ap.parse_args()

    found = collect()
    ranked = sorted(found.items(), key=lambda kv: -kv[1]["seen"])[: args.probe_limit]
    print(f"候选 {len(found)} 个，实测前 {len(ranked)} 个", file=sys.stderr)
    results = []
    with ThreadPoolExecutor(max_workers=8) as pool:
        for item in pool.map(probe, [(base, meta["name"]) for base, meta in ranked]):
            if item:
                results.append(item)

    # 同 id 去重，按分数降序（分数就是速度优先）
    dedup = {}
    for item in sorted(results, key=lambda x: -x["score"]):
        dedup.setdefault(item["id"], item)
    sources = list(dedup.values())[: args.limit]

    payload = {"revision": int(time.strftime("%Y%m%d%H")), "sources": sources}
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, indent=1)
    print(f"可用 {len(sources)} 个 → {args.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
