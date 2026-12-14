# -*- coding: utf-8 -*-
"""
把公开 TVBox / DRPY 配置里真正符合 yono SubscriptionParser 规则的 MacCMS 点播接口抽出来，
生成电视端可识别的 CMS 订阅 JSON；可选经 paramiko SFTP 发布到 NAS apphub 的 yunuo 目录。

用法:
  py -3.12 tools/vip_nas_sources.py            # 只生成并本地校验
  py -3.12 tools/vip_nas_sources.py --upload   # 生成后上传 NAS 并回拉校验
"""
import argparse
import datetime
import gzip
import hashlib
import json
import os
import posixpath
import re
import sys
import urllib.parse
import urllib.request
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "tools" / "vip_nas_out"
OUT.mkdir(parents=True, exist_ok=True)

HEADERS = {"User-Agent": "okhttp/4.9.3"}

# 截图线路 -> 公开配置（GitHub/jsdelivr 镜像优先，绕过 raw.githubusercontent 抽风）
CONFIGS = [
    {
        "label": "DRPY线路",
        "kind": "drpy-py",
        "sourceUrl": "https://cdn.jsdelivr.net/gh/UndCover/PyramidStore@main/py.json",
        "note": "type=3 的 py 爬虫规则，yono 无 Python/DRPY 运行时，识别器不导入",
    },
    {
        "label": "小米",
        "kind": "tvbox-csp",
        "sourceUrl": "https://cdn.jsdelivr.net/gh/ggrrttyyiii/CatVodSpider@main/json/demo.json",
        "note": "type=3 csp_* 爬虫，规则在 spider jar/JS 内，不是 MacCMS 接口",
    },
    {
        "label": "肥猫",
        "kind": "tvbox-csp",
        "sourceUrl": "https://cdn.jsdelivr.net/gh/Lightconer/tvbox-ysc-config@main/output/feimao.json",
        "note": "type=3 csp_* 爬虫，yono 识别器不导入",
    },
    {
        "label": "盒子迷",
        "kind": "mixed",
        "sourceUrl": "http://etaishun.com/m3u8/hzm.json",
        "note": "混合配置：其中 MacCMS provide/vod 接口已抽取进 vip-cms.json，其余 type=3 爬虫未导入",
    },
    {
        "label": "肥猫2",
        "kind": "gif-hidden",
        "sourceUrl": "https://6296.kstore.vip/fm.gif",
        "note": "TVBox 把配置藏在 GIF 图片里，不是 JSON；yono 订阅识别器无法解析",
    },
    {
        "label": "王二小",
        "kind": "tvbox-portal",
        "sourceUrl": "http://tvbox.xn--4kq62z5rby2qupq9ub.top/",
        "note": "TVBox 门户/爬虫类配置；普通请求常返回页面，未从中导入 MacCMS 接口",
    },
]


def fetch_bytes(url: str) -> bytes:
    headers = dict(HEADERS)
    headers["Accept-Encoding"] = "identity"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=12) as resp:
        data = resp.read()
        encoding = (resp.headers.get("Content-Encoding") or "").lower()
    if encoding == "gzip" or data[:2] == b"\x1f\x8b":
        data = gzip.decompress(data)
    elif encoding == "deflate":
        data = zlib.decompress(data, -zlib.MAX_WBITS)
    return data


def looks_cms(api: str) -> bool:
    low = api.lower()
    return "api.php" in low or "/provide/vod" in low


def relax_json_control(text: str) -> str:
    """把字符串值里未转义的换行/制表符转义，结构外的空白保留。"""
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


def accepted(api: str, typ: str) -> bool:
    api = api.strip()
    if not (api.lower().startswith("http://") or api.lower().startswith("https://")):
        return False
    if typ is None or typ == "":
        return looks_cms(api)
    return typ == "1" or looks_cms(api)


def normalize_api(api: str):
    parts = urllib.parse.urlsplit(api.strip())
    if parts.scheme.lower() not in ("http", "https"):
        return None
    path = parts.path or "/"
    clean = urllib.parse.urlunsplit((parts.scheme.lower(), parts.netloc, path, "", ""))
    if not path.endswith("/") and not re.search(r"\.(html|json|php)(?:/|$)", path):
        clean += "/"
    return clean


def extract():
    cms = []
    seen = set()
    report = []

    for cfg in CONFIGS:
        entry = dict(cfg)
        entry["fetchedOk"] = False
        entry["siteCount"] = 0
        entry["cmsExtracted"] = 0
        try:
            raw = fetch_bytes(cfg["sourceUrl"])
            entry["fetchedOk"] = True
            entry["fetchBytes"] = len(raw)
            try:
                text = raw.decode("utf-8", "replace").lstrip("﻿")
                # 部分 TVBox 配置首行是 // 注释，解析前去掉；输出的订阅 JSON 本身保持纯净。
                clean = "\n".join(
                    line for line in text.splitlines() if not line.lstrip().startswith("//")
                )
                data = json.loads(relax_json_control(clean))
                if isinstance(data, list):
                    sites = data
                elif isinstance(data, dict) and isinstance(data.get("sites"), list):
                    sites = data["sites"]
                else:
                    sites = []
                entry["siteCount"] = len(sites)

                for site in sites:
                    if not isinstance(site, dict):
                        continue
                    api = str(site.get("api") or "")
                    typ = str(site.get("type") or "")
                    if not accepted(api, typ):
                        continue
                    norm = normalize_api(api)
                    if not norm:
                        continue
                    key = norm.lower()
                    if key in seen:
                        continue
                    seen.add(key)
                    name = str(site.get("name") or "").strip() or urllib.parse.urlsplit(norm).netloc
                    cms.append(
                        {
                            "id": f"cms{len(cms) + 1:02d}",
                            "name": name[:60],
                            "type": "1",
                            "api": norm,
                        }
                    )
                    entry["cmsExtracted"] += 1
            except Exception as exc:  # 配置不是 JSON 或结构不符
                entry["parseError"] = f"{type(exc).__name__}: {str(exc)[:120]}"
        except Exception as exc:
            entry["fetchError"] = f"{type(exc).__name__}: {str(exc)[:120]}"
        report.append(entry)

    return cms, report


def mimic_parser_sites(text: str):
    """和 SubscriptionParser.kt 第 56-79 行同款的 CMS 抽取规则，用于本地校验。"""
    root = json.loads(text)
    if isinstance(root, list):
        sites = root
    elif isinstance(root, dict) and isinstance(root.get("sites"), list):
        sites = root["sites"]
    else:
        sites = []
    out = []
    for site in sites:
        if not isinstance(site, dict):
            continue
        api = str(site.get("api") or "")
        typ = str(site.get("type") or "")
        if accepted(api, typ):
            out.append((str(site.get("name") or ""), normalize_api(api) or api))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--upload", action="store_true", help="生成后 SFTP 上传到 NAS apphub")
    args = ap.parse_args()

    cms, report = extract()
    now = datetime.datetime.now().isoformat(timespec="seconds")

    catalog = {
        "app": "yunuo",
        "kind": "cms-subscription",
        "revision": 1,
        "updatedAt": now,
        "note": "从公开 TVBox/DRPY 配置抽取的 MacCMS 点播接口；csp/py 爬虫源不在本文件，当前 App 识别器不导入。",
        "sites": cms,
    }
    manifest = {
        "app": "yunuo",
        "kind": "source-archive-manifest",
        "updatedAt": now,
        "note": "仅存档备查；unsupported 条目不会被 yono 订阅识别器导入。",
        "sources": report,
    }

    catalog_path = OUT / "vip-cms.json"
    manifest_path = OUT / "vip-raw-manifest.json"
    catalog_text = json.dumps(catalog, ensure_ascii=False, indent=2)
    catalog_path.write_text(catalog_text, encoding="utf-8")
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    parsed = mimic_parser_sites(catalog_text)
    print(f"本地生成: {catalog_path}")
    print(f"CMS 接口条数: {len(cms)}，解析器复算识别: {len(parsed)}")
    if len(parsed) != len(cms):
        raise SystemExit("本地校验失败：生成条数与识别器规则复算不一致")
    for item in cms:
        print(f"  [{item['id']}] {item['name']} -> {item['api']}")

    print("\n原始配置存档状态:")
    for entry in report:
        print(
            f"  {entry['label']}: fetchOk={entry['fetchedOk']} sites={entry['siteCount']} "
            f"cms={entry['cmsExtracted']} {entry.get('parseError') or entry.get('fetchError') or ''}"
        )

    if not args.upload:
        print("\n未加 --upload，文件只留在本地。")
        return

    sys.path.insert(0, r"C:\Users\Administrator\Doubao\chats\2026-12-08\小说\pylibs2")
    import paramiko  # noqa: PLC0415

    host = os.environ.get("FN_HOST", "192.168.1.105")
    user = os.environ.get("FN_USER")
    password = os.environ.get("FN_PASS")
    if not user or not password:
        raise SystemExit("FN_USER / FN_PASS 环境变量未设置，无法上传 NAS")

    cli = paramiko.SSHClient()
    cli.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    cli.connect(host, 22, user, password, timeout=10, allow_agent=False, look_for_keys=False)
    remote_dir = "/vol1/apphub/yunuo"
    cli.exec_command(f"mkdir -p {remote_dir} && chmod 755 {remote_dir}")
    sftp = cli.open_sftp()

    for local in (catalog_path, manifest_path):
        remote = posixpath.join(remote_dir, local.name)
        sftp.put(str(local), remote)
        cli.exec_command(f"chmod 644 {remote}")
        local_hash = hashlib.sha256(local.read_bytes()).hexdigest()
        with urllib.request.urlopen(f"http://{host}:8090/yunuo/{local.name}", timeout=10) as resp:
            remote_bytes = resp.read()
        remote_hash = hashlib.sha256(remote_bytes).hexdigest()
        if local_hash != remote_hash:
            raise SystemExit(f"回拉校验不一致: {local.name}")
        print(f"已上传并校验: http://{host}:8090/yunuo/{local.name} ({len(remote_bytes)} bytes)")

    sftp.close()
    cli.close()
    print(f"\n电视端订阅地址: http://{host}:8090/yunuo/vip-cms.json")


if __name__ == "__main__":
    main()
