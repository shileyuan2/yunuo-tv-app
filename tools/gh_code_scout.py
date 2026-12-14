#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
用 GitHub「代码搜索」直挖 TVBox 配置 json。

比搜仓库准：直接按文件内容里是否出现 "sites"/"urls" 这类字段来找，
html_url 里带 commit sha，可以拼成 raw 地址直接下载校验。

用法: python3 gh_code_scout.py [--per-page 100] [--max-total 300] [--merge]
产出: 合并写入 tools/candidate_pools.json
"""
import argparse
import json
import os
import re
import sys
import time
from urllib.parse import quote

import requests

UA = "okhttp/4.12.0"
API = "https://api.github.com"

# 不同措辞覆盖不同作者习惯，避免只捞到同一批热门仓
SEARCHES = [
    '"sites" extension:json',
    '"urls" extension:json',
    '"spider" extension:json',
    '"sites" extension:json tvbox',
    '"sites" extension:json 影视',
    '"api" "sites" extension:json',
    '"lives" extension:json',
    '"wallpaper" extension:json "sites"',
    '"spider" "sites" extension:json',
    '"多仓" extension:json',
]

HTML_RE = re.compile(r"https://github\.com/([^/]+/[^/]+)/blob/([0-9a-f]{7,40})/(.*)")


def token() -> str:
    try:
        v = open("/home/user/.gh_token").read().strip()
        if v:
            return v
    except Exception:
        pass
    return os.environ.get("GITHUB_TOKEN", "")


def raw_url_from_html(html: str) -> str:
    m = HTML_RE.match(html or "")
    if not m:
        return ""
    repo, sha, path = m.group(1), m.group(2), m.group(3)
    return f"https://raw.githubusercontent.com/{repo}/{sha}/{path}"


def looks_like_tvbox(text: str) -> bool:
    head = text[:5000]
    if '"sites"' not in head and '"urls"' not in head:
        return False
    try:
        data = json.loads(text)
    except Exception:
        return False
    return bool(isinstance(data, dict) and (data.get("sites") or data.get("urls")))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--per-page", type=int, default=100)
    ap.add_argument("--max-total", type=int, default=300)
    ap.add_argument("--merge", action="store_true")
    ap.add_argument("-o", "--out", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "candidate_pools.json"))
    args = ap.parse_args()

    tk = token()
    if not tk:
        print("缺少 token，代码搜索不可用", file=sys.stderr)
        return
    head = {"Authorization": f"token {tk}", "Accept": "application/vnd.github+json"}

    existing = []
    if args.merge:
        try:
            existing = json.load(open(args.out, encoding="utf-8")).get("pools") or []
        except Exception:
            existing = []
    seen = {p["url"] for p in existing}

    urls = []
    for q in SEARCHES:
        r = requests.get(f"{API}/search/code", headers=head, params={"q": q, "per_page": args.per_page}, timeout=25)
        if not r.ok:
            print(f"  ! {q} → {r.status_code}", file=sys.stderr)
            time.sleep(8)
            continue
        got = 0
        for item in r.json().get("items", []):
            u = raw_url_from_html(item.get("html_url", ""))
            if not u or u in seen:
                continue
            seen.add(u)
            urls.append({"url": u, "repo": item["repository"]["full_name"], "path": item["path"]})
            got += 1
        print(f"  · {q} → 新增 {got}", file=sys.stderr)
        time.sleep(8)

    print(f"待校验 {len(urls)} 个", file=sys.stderr)
    pools = []
    for i, cand in enumerate(urls, 1):
        try:
            rr = requests.get(cand["url"], headers={"User-Agent": UA}, timeout=15)
            if rr.ok and looks_like_tvbox(rr.text):
                pools.append({"url": cand["url"], "repo": cand["repo"], "bytes": len(rr.content)})
        except Exception:
            pass
        if i % 40 == 0:
            print(f"  · 校验 {i}/{len(urls)}，通过 {len(pools)}", file=sys.stderr)
        if len(pools) >= args.max_total:
            break

    merged = existing + pools
    payload = {
        "generated": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "stats": {"pools": len(merged), "from_code_search": len(pools)},
        "pools": merged,
    }
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=1)
    print(f"新增 {len(pools)} 个，合计 {len(merged)} 个 → {args.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
