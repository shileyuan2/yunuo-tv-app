# -*- coding: utf-8 -*-
"""
筛选并实测 yono 可导入的 MacCMS 点播源。

只测 yono SubscriptionParser 能识别的 HTTP provide/vod 接口：
- 拉取 videolist，确认返回 list；
- 取第一条播放地址；
- 若是 m3u8，读取码率/分辨率，并只下载第一个媒体片段的小上限样本；
- 不整段下载视频，不探测 csp_/py 爬虫源。

用法:
  py -3.12 tools/speed_rank_sources.py
  py -3.12 tools/speed_rank_sources.py --probe-limit 120 --top 8
"""
import argparse
import concurrent.futures
import gzip
import json
import re
import sys
import time
import zlib
from pathlib import Path
from urllib.parse import urljoin, urlsplit, urlunsplit
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools"
OUT = TOOLS / "speed_out"
OUT.mkdir(exist_ok=True)
CANDIDATE_CACHE = OUT / "candidates.json"
POOLS_FILE = TOOLS / "candidate_pools.json"
VIP_FILE = TOOLS / "vip_nas_out" / "vip-cms.json"
AI_FILE = TOOLS / "ai_sources.json"

UA = "okhttp/4.12.0"
LIST_TIMEOUT = 6
PLAYLIST_TIMEOUT = 8
SEGMENT_TIMEOUT = 10
SEGMENT_CAP = 1_572_864  # 1.5 MiB，只取首段样本
LIST_CAP = 2_097_152

BAD_NAME = re.compile(r"(色|黄|撸|骚|里番|麻豆|成人|淫|逼|约啪|探花|果冻|皇家|伦理)")
STRONG_TITLE = re.compile(
    r"(无码|有码|女优|麻豆|果冻传媒|星空传媒|天美传媒|蜜桃传媒|swag|jvid|onlyfans|"
    r"一本道|东京热|加勒比|中出|口交|肛交|颜射|深喉|三级|情色|色情|里番|肉番|乱伦|偷拍|调教|约炮|裸照|艳照)"
)


def log(msg: str):
    print(msg, file=sys.stderr, flush=True)


def fetch_bytes(url: str, timeout: int, cap: int):
    req = Request(
        url,
        headers={"User-Agent": UA, "Accept-Encoding": "identity"},
    )
    started = time.perf_counter()
    with urlopen(req, timeout=timeout) as resp:
        raw = resp.read(cap + 1)
        status = getattr(resp, "status", 0)
    elapsed = time.perf_counter() - started
    if raw[:2] == b"\x1f\x8b":
        raw = gzip.decompress(raw)
    elif resp.headers.get("Content-Encoding", "").lower() == "deflate":
        raw = zlib.decompress(raw, -zlib.MAX_WBITS)
    return {"status": status, "bytes": raw, "elapsedSec": elapsed, "truncated": len(raw) > cap}


def relax_json_control(text: str) -> str:
    out: list[str] = []
    in_string = False
    escaped = False
    for ch in text:
        if in_string:
            if escaped:
                out.append(ch)
                escaped = False
            elif ch == "\\":
                out.append(ch)
                escaped = True
            elif ch == '"':
                out.append(ch)
                in_string = False
            elif ch == "\n":
                out.append("\\n")
            elif ch == "\r":
                out.append("\\r")
            elif ch == "\t":
                out.append("\\t")
            else:
                out.append(ch)
        elif ch == '"':
            in_string = True
            out.append(ch)
        else:
            out.append(ch)
    return "".join(out)


def load_config(raw: bytes):
    text = raw.decode("utf-8", "replace").lstrip("﻿")
    clean = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("//"))
    return json.loads(relax_json_control(clean))


def looks_cms(api: str) -> bool:
    low = api.lower()
    return "api.php" in low or "/provide/vod" in low


def normalize_api(raw: str):
    parts = urlsplit((raw or "").strip())
    if parts.scheme.lower() not in ("http", "https") or not parts.netloc:
        return None
    path = parts.path or "/"
    if not path.endswith("/") and (
        "/provide/vod" in path or not re.search(r"\.(html|json|php)(?:/|$)", path)
    ):
        path += "/"
    return urlunsplit((parts.scheme.lower(), parts.netloc, path, "", ""))


def jsdelivr_mirror(url: str) -> str:
    m = re.match(
        r"https?://raw\.githubusercontent\.com/([^/]+)/([^/]+)/([^/]+)/(.*)",
        url,
    )
    if not m:
        return url
    owner, repo, branch, path = m.groups()
    return f"https://cdn.jsdelivr.net/gh/{owner}/{repo}@{branch}/{path}"


def site_candidate(site, source: str):
    if isinstance(site, str):
        api, name, typ = site, "", ""
    elif isinstance(site, dict):
        api = str(site.get("api") or site.get("url") or site.get("ext") or "")
        name = str(site.get("name") or "").strip()
        typ = str(site.get("type") or "")
    else:
        return None
    if not api.startswith("http://") and not api.startswith("https://"):
        return None
    if typ in ("3", "0"):
        return None
    if typ == "1" or looks_cms(api):
        base = normalize_api(api)
        if base:
            return {"base": base, "name": name or urlsplit(base).netloc, "source": source}
    return None


def extract_from_config(data, source: str, depth: int = 0):
    found: list[dict] = []
    sites = data.get("sites") if isinstance(data, dict) else data
    if isinstance(sites, dict):
        sites = list(sites.values())
    if isinstance(sites, list):
        for site in sites:
            cand = site_candidate(site, source)
            if cand:
                found.append(cand)
    return found


def collect_candidates(refresh: bool = False) -> dict:
    if CANDIDATE_CACHE.exists() and not refresh:
        try:
            return json.loads(CANDIDATE_CACHE.read_text(encoding="utf-8"))
        except Exception:
            pass
    found: dict[str, dict] = {}

    def add(cand: dict, prefer: bool = False):
        base = cand["base"]
        cur = found.setdefault(
            base,
            {"name": cand["name"], "seen": 0, "sources": [], "adultRisk": False, "prefer": prefer},
        )
        cur["seen"] += 1
        cur["sources"].append(cand["source"])
        cur["prefer"] = cur.get("prefer", False) or prefer
        if BAD_NAME.search(cand["name"]):
            cur["adultRisk"] = True

    if POOLS_FILE.exists():
        pools = json.loads(POOLS_FILE.read_text(encoding="utf-8")).get("pools") or []
        log(f"本地 GitHub 配置池：{len(pools)} 个")

        def fetch_pool_config(pool: dict) -> list[dict]:
            url = pool.get("url") or ""
            if not url:
                return []
            mirror = jsdelivr_mirror(url)
            try:
                raw = fetch_bytes(mirror, LIST_TIMEOUT, LIST_CAP)["bytes"]
                data = load_config(raw)
                return extract_from_config(data, mirror)
            except Exception:
                return []

        with concurrent.futures.ThreadPoolExecutor(max_workers=12) as executor:
            futures = {executor.submit(fetch_pool_config, pool): pool for pool in pools[:180]}
            done = 0
            for future in concurrent.futures.as_completed(futures):
                try:
                    for cand in future.result(timeout=2):
                        add(cand)
                except Exception:
                    continue
                done += 1
                if done % 30 == 0:
                    log(f"  配置池已读取 {done}/{min(len(pools), 180)}，候选 {len(found)}")

    if VIP_FILE.exists():
        try:
            data = json.loads(VIP_FILE.read_text(encoding="utf-8"))
            for cand in extract_from_config(data, str(VIP_FILE)):
                add(cand, prefer=True)
        except Exception as exc:
            log(f"VIP 候选读取失败：{exc}")

    if AI_FILE.exists():
        try:
            data = json.loads(AI_FILE.read_text(encoding="utf-8"))
            for src in data.get("sources") or []:
                for base in src.get("baseUrls") or []:
                    cand = site_candidate({"api": base, "name": src.get("name", "")}, str(AI_FILE))
                    if cand:
                        add(cand, prefer=True)
        except Exception as exc:
            log(f"现有 AI 候选读取失败：{exc}")

    CANDIDATE_CACHE.write_text(json.dumps(found, ensure_ascii=False, indent=2), encoding="utf-8")
    log(f"去重后 MacCMS 候选：{len(found)} 个")
    return found


def extract_play_url(vods: list[dict]) -> str:
    for vod in vods:
        raw = str(vod.get("vod_play_url") or "")
        urls: list[str] = []
        for segment in raw.split("#"):
            for part in segment.split("$"):
                url = part.strip()
                if url.startswith("http://") or url.startswith("https://"):
                    urls.append(url)
        m3u8 = next((u for u in urls if ".m3u8" in u.lower()), "")
        if m3u8:
            return m3u8
        if urls:
            return urls[0]
    return ""


def parse_master_variants(text: str, playlist_url: str):
    lines = text.splitlines()
    variants = []
    for i, line in enumerate(lines):
        if not line.startswith("#EXT-X-STREAM-INF"):
            continue
        bw = re.search(r"BANDWIDTH=(\d+)", line, re.I)
        res = re.search(r"RESOLUTION=\d+x(\d+)", line, re.I)
        uri = next(
            (x.strip() for x in lines[i + 1 :] if x.strip() and not x.startswith("#")),
            "",
        )
        if uri:
            variants.append(
                {
                    "bandwidth": int(bw.group(1)) if bw else 0,
                    "height": int(res.group(1)) if res else 0,
                    "url": urljoin(playlist_url, uri),
                }
            )
    return variants


def first_media_segment(text: str) -> str:
    for line in text.splitlines():
        line = line.strip()
        if line and not line.startswith("#"):
            return line
    return ""


def inspect_m3u8(url: str, result: dict, depth: int = 0):
    try:
        playlist = fetch_bytes(url, PLAYLIST_TIMEOUT, 256 * 1024)
        text = playlist["bytes"].decode("utf-8", "replace")
        if "#EXTM3U" not in text:
            return
        variants = parse_master_variants(text, url)
        if variants:
            chosen = max(variants, key=lambda v: v["bandwidth"])
            result["bandwidthKbps"] = round(chosen["bandwidth"] / 1000)
            result["height"] = chosen["height"]
            if depth == 0:
                inspect_m3u8(chosen["url"], result, depth + 1)
            return
        segment = first_media_segment(text)
        if not segment:
            return
        segment_url = urljoin(url, segment)
        seg = fetch_bytes(segment_url, SEGMENT_TIMEOUT, SEGMENT_CAP)
        segment_bytes = len(seg["bytes"])
        result["segmentBytes"] = segment_bytes
        result["segmentMs"] = round(seg["elapsedSec"] * 1000)
        if seg["elapsedSec"] > 0 and segment_bytes > 0:
            result["segmentMbps"] = round(segment_bytes / seg["elapsedSec"] / 1_048_576, 2)
        result["segmentTruncated"] = seg["truncated"]
    except Exception as exc:
        result["segmentError"] = f"{type(exc).__name__}: {str(exc)[:100]}"


def probe_candidate(item: tuple[str, dict]) -> dict:
    base, meta = item
    result = {
        "base": base,
        "name": meta["name"],
        "seen": meta["seen"],
        "sources": meta["sources"][:3],
        "adultRisk": meta["adultRisk"],
        "status": 0,
        "latencyMs": 0,
        "listBytes": 0,
        "listMbps": 0.0,
        "movieCount": 0,
        "playUrl": "",
        "playHost": "",
        "bandwidthKbps": 0,
        "height": 0,
        "segmentBytes": 0,
        "segmentMs": 0,
        "segmentMbps": 0.0,
        "compatible": False,
        "playable": False,
        "error": "",
        "score": 0.0,
    }

    list_url = base + ("&" if "?" in base else "?") + "ac=videolist&pg=1"
    try:
        listed = fetch_bytes(list_url, LIST_TIMEOUT, LIST_CAP)
        body_len = len(listed["bytes"])
        result["status"] = listed["status"]
        result["latencyMs"] = round(listed["elapsedSec"] * 1000)
        result["listBytes"] = body_len
        if listed["elapsedSec"] > 0:
            result["listMbps"] = round(body_len / listed["elapsedSec"] / 1_048_576, 2)
        data = load_config(listed["bytes"])
        vods = data.get("list") if isinstance(data, dict) else None
        if not isinstance(vods, list):
            raise ValueError("返回里没有 list 数组")
        result["movieCount"] = len(vods)
        result["compatible"] = len(vods) > 0

        play = extract_play_url(vods)
        if not play and vods:
            vod_id = vods[0].get("vod_id") or vods[0].get("vod_id")
            if vod_id:
                detail_url = base + ("&" if "?" in base else "?") + f"ac=detail&ids={vod_id}"
                detail = fetch_bytes(detail_url, LIST_TIMEOUT, LIST_CAP)
                detail_data = load_config(detail["bytes"])
                detail_vods = detail_data.get("list") if isinstance(detail_data, dict) else None
                if isinstance(detail_vods, list):
                    play = extract_play_url(detail_vods)
        result["playUrl"] = play
        if play:
            result["playHost"] = urlsplit(play).netloc
            result["playable"] = True
            if ".m3u8" in play.lower():
                inspect_m3u8(play, result)

        titles = " ".join(str(v.get("vod_name") or "") for v in vods[:8])
        if STRONG_TITLE.search(titles):
            result["adultRisk"] = True
    except Exception as exc:
        result["error"] = f"{type(exc).__name__}: {str(exc)[:120]}"

    result["score"] = score_result(result)
    return result


def score_result(r: dict) -> float:
    if not r["compatible"]:
        return 0.0
    score = 30.0
    if r["playable"]:
        score += 25.0
    if r["segmentMbps"] > 0:
        score += 25.0 + min(10.0, r["segmentMbps"] * 2)
    elif r["listMbps"] > 0:
        score += 10.0 + min(10.0, r["listMbps"] * 20)
    score += max(0.0, 15.0 - r["latencyMs"] / 100.0)
    score += min(5.0, r["bandwidthKbps"] / 1000.0)
    return min(100.0, round(score, 1))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--probe-limit", type=int, default=120)
    ap.add_argument("--top", type=int, default=8)
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--refresh", action="store_true", help="重新拉取 GitHub 配置池并刷新候选缓存")
    args = ap.parse_args()

    candidates = collect_candidates(refresh=args.refresh)
    ranked_candidates = sorted(
        candidates.items(),
        key=lambda kv: (-kv[1].get("prefer", False), -kv[1]["seen"], kv[0]),
    )[: args.probe_limit]
    log(f"实测候选：{len(ranked_candidates)} 个，并发 {args.workers}")

    results: list[dict] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
        for idx, result in enumerate(pool.map(probe_candidate, ranked_candidates), 1):
            results.append(result)
            if idx % 20 == 0:
                log(f"  已测 {idx}/{len(ranked_candidates)}")

    results.sort(
        key=lambda r: (
            not r["adultRisk"],
            r["playable"],
            r["compatible"],
            r["segmentMbps"],
            r["listMbps"],
            -r["latencyMs"],
            r["bandwidthKbps"],
        ),
        reverse=True,
    )

    raw_recommended = [
        r for r in results
        if r["compatible"] and r["playable"] and not r["adultRisk"] and r["score"] >= 50
    ]
    seen_api: set[str] = set()
    recommended = []
    for item in raw_recommended:
        key = item["base"].lower()
        if key in seen_api:
            continue
        seen_api.add(key)
        recommended.append(item)
        if len(recommended) >= args.top:
            break

    report = {
        "generatedAt": time.strftime("%Y-%m-%d %H:%M:%S"),
        "params": {
            "probeLimit": args.probe_limit,
            "segmentCapBytes": SEGMENT_CAP,
            "segmentTimeoutSec": SEGMENT_TIMEOUT,
        },
        "stats": {
            "candidates": len(candidates),
            "probed": len(results),
            "compatible": sum(1 for r in results if r["compatible"]),
            "playable": sum(1 for r in results if r["playable"]),
            "segmentMeasured": sum(1 for r in results if r["segmentMbps"] > 0),
            "adultRisk": sum(1 for r in results if r["adultRisk"]),
        },
        "recommended": recommended,
        "results": results,
    }

    report_path = OUT / "source_speed_report.json"
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    cms_payload = {
        "app": "yunuo",
        "kind": "cms-subscription",
        "revision": int(time.strftime("%Y%m%d%H")),
        "note": "速度实测推荐清单；仅包含 yono 可识别的 MacCMS HTTP 接口。",
        "sites": [
            {
                "id": re.sub(r"[^a-z0-9]+", "_", urlsplit(r["base"]).netloc.lower()).strip("_")[:40] or "src",
                "name": r["name"][:60],
                "type": "1",
                "api": r["base"],
            }
            for r in recommended
        ],
    }
    cms_path = OUT / "recommended-cms.json"
    cms_path.write_text(json.dumps(cms_payload, ensure_ascii=False, indent=2), encoding="utf-8")

    lines = [
        f"生成时间：{report['generatedAt']}",
        f"候选 {report['stats']['candidates']}，实测 {report['stats']['probed']}，"
        f"兼容 {report['stats']['compatible']}，可出播放地址 {report['stats']['playable']}，"
        f"首段测速 {report['stats']['segmentMeasured']}",
        "",
        "排名  站名  延迟  列表吞吐  首段吞吐  码率  分辨率  接口",
    ]
    for i, r in enumerate(recommended, 1):
        lines.append(
            f"{i:02d}. {r['name'][:18]} | {r['latencyMs']}ms | "
            f"{r['listMbps']} MiB/s | {r['segmentMbps']} MiB/s | "
            f"{r['bandwidthKbps']}kbps | {r['height']}p | {r['base']}"
        )
    if not recommended:
        lines.append("没有同时满足兼容、可出播放地址、非风险名称且分数 ≥50 的源。")
    (OUT / "source_speed_report.txt").write_text("\n".join(lines), encoding="utf-8")

    log(f"报告：{report_path}")
    log(f"推荐订阅：{cms_path}")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
