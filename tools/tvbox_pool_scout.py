#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
TVBox 聚合配置采集器（跑在云主机）

目标：不再只依赖几个固定仓库，而是在 GitHub 上广搜 TVBox 配置仓，
      批量下载其中的 json 配置，验证确实是 TVBox 结构，汇总成「候选池」。
产出：tools/candidate_pools.json
      {"generated": "...", "stats": {...}, "pools": [{"url","repo","bytes"}...]}

用法: python3 tvbox_pool_scout.py [--max-pools 200] [--max-repos 120]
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

QUERIES = [
    "tvbox in:name",
    "tvbox json in:name,description",
    "tvbox 接口 in:readme",
    "tvbox 配置 in:readme",
    "tvbox 直播源 in:name,description",
    "tvbox catvod in:name,description",
    "topic:tvbox",
    "tvbox spider in:name,description",
    "影视 tvbox in:name,description",
    "tvbox multi in:name,description",
    "tvbox api json in:readme",
    "tvbox 源 in:readme",
    "tvbox 线路 in:readme",
    "tvbox 自用 in:readme",
    "tvbox 稳定 in:readme",
    "tvbox 多仓 in:name,description",
    "tvbox 仓库 in:readme",
    "catvod config in:readme",
    "tvbox 影视仓 in:name,description",
    "tvbox box in:name",
    "tvbox 配置 json in:readme",
    "tvbox 接口 json in:readme",
    "tvbox 免费 接口 in:readme",
    "tvbox 2025 in:readme",
    "tvbox 2026 in:readme",
    "tvbox t3 in:name,description",
]

# 只收这些形态的 json，避免把漫画、字幕、图标配置混进来
NAME_HINT = re.compile(r"(tvbox|tv_box|api|site|config|cfg|push|接口|配置|源|spider|multi|json)", re.I)
BAD_PATH = re.compile(r"(node_modules|/\.github/|/docs?/|test|example|package\.json|tsconfig|composer\.json|manifest\.json|package-lock|renovate|dependabot)", re.I)


def token() -> str:
    for path in ("/home/user/.gh_token",):
        try:
            value = open(path).read().strip()
            if value:
                return value
        except Exception:
            pass
    return os.environ.get("GITHUB_TOKEN", "")


HEAD = {"User-Agent": "tvbox-pool-scout", "Accept": "application/vnd.github+json"}


def gh_get(path: str, params: dict | None = None):
    for attempt in range(3):
        r = requests.get(API + path, headers=HEAD, params=params or {}, timeout=20)
        if r.status_code == 403 and "rate limit" in r.text.lower():
            wait = 60 if attempt == 0 else 90
            print(f"  ! 限流，等 {wait}s", file=sys.stderr)
            time.sleep(wait)
            continue
        return r
    return None


def search_repos(tk: str) -> dict:
    """按多组关键词搜仓库，返回 {full_name: stars}"""
    out = {}
    for q in QUERIES:
        r = gh_get("/search/repositories", {"q": q, "sort": "stars", "order": "desc", "per_page": 50})
        if not r or not r.ok:
            print(f"  ! 搜索失败 {q}: {getattr(r, 'status_code', 'ERR')}", file=sys.stderr)
            continue
        for item in r.json().get("items", []):
            out[item["full_name"]] = out.get(item["full_name"], 0) + item.get("stargazers_count", 0)
        print(f"  · {q} → 累计 {len(out)} 仓", file=sys.stderr)
        time.sleep(2.2)
    return out


def repo_json_files(tk: str, full_name: str, branch: str) -> list[dict]:
    """列出仓库内候选 json 文件（一次 trees 请求拿全树）"""
    r = gh_get(f"/repos/{full_name}/git/trees/{quote(branch)}", {"recursive": 1})
    if not r or not r.ok:
        return []
    files, seen = [], 0
    for node in r.json().get("tree", []):
        if node.get("type") != "blob":
            continue
        path = node.get("path", "")
        if not path.lower().endswith(".json"):
            continue
        if BAD_PATH.search(path):
            continue
        size = node.get("size", 0)
        if size <= 200 or size > 900_000:
            continue
        name = path.rsplit("/", 1)[-1]
        # 根目录 json 或名字带提示词的一律纳入
        if "/" in path and not NAME_HINT.search(name):
            continue
        files.append({"path": path, "size": size, "url": f"https://raw.githubusercontent.com/{full_name}/{branch}/{path}"})
        seen += 1
        if seen >= 8:
            break
    return files


def looks_like_tvbox(text: str) -> bool:
    head = text[:4000]
    if '"sites"' not in head and '"urls"' not in head:
        return False
    try:
        data = json.loads(text)
    except Exception:
        return False
    return bool(isinstance(data, dict) and (data.get("sites") or data.get("urls")))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--max-pools", type=int, default=200)
    ap.add_argument("--max-repos", type=int, default=120)
    ap.add_argument("-o", "--out", default=os.path.join(os.path.dirname(__file__), "candidate_pools.json"))
    ap.add_argument("--merge", action="store_true", help="在已有结果上累加，而不是覆盖")
    args = ap.parse_args()

    existing = []
    if args.merge:
        try:
            with open(args.out, encoding="utf-8") as fh:
                existing = json.load(fh).get("pools") or []
        except Exception:
            existing = []

    tk = token()
    if not tk:
        print("缺少 GitHub token，搜索接口会被严格限流", file=sys.stderr)
    HEAD["Authorization"] = f"token {tk}" if tk else ""

    repos = search_repos(tk)
    ranked = sorted(repos.items(), key=lambda kv: -kv[1])[: args.max_repos]
    print(f"待扫仓库 {len(ranked)} 个", file=sys.stderr)

    pools, seen_url = [], {p["url"] for p in existing}
    for i, (full_name, stars) in enumerate(ranked, 1):
        # 取默认分支
        info = gh_get(f"/repos/{full_name}")
        branch = "main"
        if info and info.ok:
            branch = info.json().get("default_branch") or "main"
        time.sleep(1.1)
        for f in repo_json_files(tk, full_name, branch):
            if f["url"] in seen_url:
                continue
            try:
                r = requests.get(f["url"], headers={"User-Agent": UA}, timeout=15)
                if not r.ok:
                    continue
                if not looks_like_tvbox(r.text):
                    continue
            except Exception:
                continue
            seen_url.add(f["url"])
            pools.append({"url": f["url"], "repo": full_name, "bytes": f["size"]})
            if len(pools) >= args.max_pools:
                break
        time.sleep(0.6)
        if i % 10 == 0:
            print(f"  · 已扫 {i}/{len(ranked)} 仓，命中 {len(pools)} 个配置", file=sys.stderr)
        if len(pools) >= args.max_pools:
            break

    payload = {
        "generated": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "stats": {"repos_scanned": len(ranked), "pools": len(existing) + len(pools)},
        "pools": existing + pools,
    }
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=1)
    print(f"命中 {len(pools)} 个 TVBox 配置 → {args.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
