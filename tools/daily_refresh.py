#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
每日源刷新（定时任务调用这个，不要直接调 ai_source_scout）

流程：
  1. 只用现有 candidate_pools.json 验源（不扩池）
  2. 过滤站名黑名单 + 只要"可播"
  3. 若可用源数 < 基线的一半 → 自动扩池（GitHub 代码搜索）→ 再验一遍
  4. 有变化就写 ai_sources.json 并推送
  5. 全程静默，不推飞书；结果写本地日志

用法: python3 daily_refresh.py [--no-push] [--allow-expand/--no-expand]
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = Path("/home/user/.doubao/agent_mode/workspace/yunuo-repo")
STATE = HERE / "source_state.json"
POOLS = HERE / "candidate_pools.json"
LOGDIR = HERE / "logs"
TMP = Path("/tmp/ai_sources_daily.json")

BAD = re.compile(r"(色|黄|撸|骚|里番|麻豆|成人|淫|逼|约啪|探花|果冻|皇家|伦理)")


def log(msg: str):
    print(msg, file=sys.stderr)
    LOGDIR.mkdir(exist_ok=True)
    with open(LOGDIR / f"refresh-{time.strftime('%Y%m%d')}.log", "a", encoding="utf-8") as fh:
        fh.write(f"[{time.strftime('%H:%M:%S')}] {msg}\n")


def load_state() -> dict:
    try:
        return json.loads(STATE.read_text(encoding="utf-8"))
    except Exception:
        return {"baseline": 0, "updated": ""}


def run(cmd: list, timeout: int = 1200) -> bool:
    log("$ " + " ".join(cmd))
    try:
        r = subprocess.run(cmd, cwd=str(HERE), capture_output=True, text=True, timeout=timeout)
        for line in (r.stderr or "").strip().splitlines()[-6:]:
            log("  " + line)
        if r.returncode != 0:
            log(f"  ! 退出码 {r.returncode}: {(r.stderr or '')[-300:]}")
        return r.returncode == 0
    except subprocess.TimeoutExpired:
        log("  ! 超时")
        return False


def scout(out: Path, probe_limit: int) -> list:
    if out.exists():
        out.unlink()
    ok = run([sys.executable, "ai_source_scout.py", "--limit", "40",
              "--probe-limit", str(probe_limit), "-o", str(out)])
    if not ok or not out.exists():
        return []
    raw = json.loads(out.read_text(encoding="utf-8")).get("sources") or []
    keep = [s for s in raw if "可播" in s.get("note", "") and not BAD.search(s.get("name", ""))]
    log(f"  原始 {len(raw)} 个 → 过滤后 {len(keep)} 个")
    return keep


def push(sources: list) -> bool:
    payload = {"revision": int(time.strftime("%Y%m%d%H")), "sources": sources}
    target = REPO / "ai_sources.json"
    target.write_text(json.dumps(payload, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    try:
        run(["git", "-C", str(REPO), "add", "ai_sources.json"], timeout=120)
        r = subprocess.run(["git", "-C", str(REPO), "diff", "--cached", "--quiet"], timeout=60)
        if r.returncode == 0:
            log("  内容无变化，跳过提交")
            return True
        stamp = time.strftime("%Y-%m-%d %H:%M")
        run(["git", "-C", str(REPO), "commit", "-q", "-m", f"源每日刷新 {stamp}（{len(sources)} 个）"], timeout=120)
        run(["git", "-C", str(REPO), "push", "-q", "origin", "main"], timeout=300)
        log(f"  已推送 {len(sources)} 个源")
        return True
    except Exception as e:
        log(f"  ! 推送失败 {e}")
        return False


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--no-push", action="store_true")
    ap.add_argument("--no-expand", action="store_true")
    ap.add_argument("--probe-limit", type=int, default=400)
    args = ap.parse_args()

    st = load_state()
    baseline = int(st.get("baseline") or 0)
    log(f"开始；基线 {baseline}，池子 {POOLS.exists() and '存在' or '缺失'}")

    if not POOLS.exists():
        log("! 池子缺失，先扩池")
        run([sys.executable, "gh_code_scout.py", "--merge", "--max-total", "200"], timeout=2400)

    sources = scout(TMP, args.probe_limit)
    expanded = False

    # 掉源判定：低于基线一半就大面积重扫 + 扩池
    if baseline and len(sources) < baseline * 0.5 and not args.no_expand:
        log(f"可用 {len(sources)} 个，低于基线一半（{int(baseline*0.5)}）→ 扩池")
        run([sys.executable, "tvbox_pool_scout.py", "--merge", "--max-pools", "300", "--max-repos", "300"], timeout=3600)
        run([sys.executable, "gh_code_scout.py", "--merge", "--max-total", "300"], timeout=3600)
        try:
            n = len(json.loads(POOLS.read_text(encoding="utf-8")).get("pools") or [])
        except Exception:
            n = 0
        log(f"  扩池后配置数 {n}")
        sources = scout(TMP, max(args.probe_limit, 600))
        expanded = True

    if not sources:
        log("结果为空，保留线上旧清单不动")
        return

    if not args.no_push:
        push(sources)

    new_baseline = max(baseline, len(sources)) if expanded else len(sources)
    STATE.write_text(json.dumps({
        "baseline": new_baseline,
        "updated": time.strftime("%Y-%m-%d %H:%M"),
        "last_count": len(sources),
    }, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    log(f"完成：{len(sources)} 个，基线更新为 {new_baseline}")


if __name__ == "__main__":
    main()
