# -*- coding: utf-8 -*-
"""源级内容体检：拉每个源的首页样本，按分类/标题/简介聚合成人内容占比，输出裁定。
只统计命中数量与比例，不打印任何成人标题原文。"""
import json, re, sys, concurrent.futures, urllib.request, urllib.parse

SRC = "/home/user/.doubao/agent_mode/workspace/yunuo-repo/ai_sources.json"

STRONG_TITLE = ["无码","有码","av女优","女优","麻豆","果冻传媒","星空传媒","天美传媒","蜜桃传媒",
   "swag","jvid","onlyfans","一本道","东京热","加勒比","中出","口交","肛交","颜射","深喉",
   "三级","情色","色情","里番","肉番","乱伦","偷拍自拍","调教","约炮","裸照","艳照","群交","换妻"]
ADULT_CAT = ["伦理","情色","色情","成人","三级","无码","有码","里番","肉番","福利","写真","两性",
   "私房","女优","午夜","深夜","激情","偷拍","自拍","裸","艳"]
ADULT_DESC = ["做爱","性交","口交","肛交","自慰","群交","乱伦","强奸","迷奸","调教","中出","颜射","无码"]

def hits(text, words):
    t = (text or "").lower()
    return any(w.lower() in t for w in words)

def fetch(base, timeout=12):
    u = base.rstrip("/") + "/?ac=videolist&pg=1"
    req = urllib.request.Request(u, headers={"User-Agent":"Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        raw = r.read(4_000_000)
    txt = raw.decode("utf-8", "ignore").lstrip("\ufeff")
    try:
        return json.loads(txt)
    except Exception:
        m = re.search(r"\{.*\}", txt, re.S)
        return json.loads(m.group(0)) if m else None

def audit(src):
    base = src["baseUrls"][0]
    try:
        data = fetch(base)
        items = (data or {}).get("list") or []
    except Exception as e:
        return {"id":src["id"],"name":src["name"],"base":base,"error":type(e).__name__,"verdict":"unknown"}
    n = len(items)
    if n == 0:
        return {"id":src["id"],"name":src["name"],"base":base,"samples":0,"verdict":"unknown"}
    cat_hit = sum(1 for it in items if hits(it.get("type_name"), ADULT_CAT))
    title_hit = sum(1 for it in items if hits(it.get("vod_name"), STRONG_TITLE))
    desc_hit = sum(1 for it in items if hits(it.get("vod_content") or it.get("vod_blurb"), ADULT_DESC))
    ratio = cat_hit / n
    verdict = "drop" if (title_hit > 0 or ratio >= 0.30) else ("watch" if (ratio >= 0.10 or desc_hit > 0) else "keep")
    return {"id":src["id"],"name":src["name"],"base":base,"samples":n,
            "adultCatHits":cat_hit,"adultCatRatio":round(ratio,3),
            "titleHits":title_hit,"descHits":desc_hit,"verdict":verdict}

def main():
    d = json.load(open(SRC, encoding="utf-8"))
    srcs = d["sources"]
    with concurrent.futures.ThreadPoolExecutor(max_workers=12) as ex:
        res = list(ex.map(audit, srcs))
    res.sort(key=lambda r: (-r.get("adultCatRatio",0), r.get("titleHits",0)))
    json.dump(res, open("/tmp/source_audit.json","w",encoding="utf-8"), ensure_ascii=False, indent=1)
    cnt = {}
    for r in res: cnt[r["verdict"]] = cnt.get(r["verdict"],0)+1
    print("总计", len(res), cnt)
    for r in res:
        if r["verdict"] != "keep":
            print(f'{r["verdict"]:7s} {r["name"][:18]:20s} 样本{str(r.get("samples","-")):>4s} 分类占比{r.get("adultCatRatio","-"):>6} 标题命中{r.get("titleHits","-"):>3} 简介命中{r.get("descHits","-"):>3}  {r["base"]}')

main()
