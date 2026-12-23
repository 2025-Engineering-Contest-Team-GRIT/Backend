"""기존 작업이 쓰는 진행 파일만 감시한다. 수집기를 실행하거나 재시작하지 않는다."""
import argparse
import json
import sys
import time
from pathlib import Path

FIELDS = ("state", "current", "savedMajors", "courses", "savedProfiles", "cachedProfiles",
          "storedProfiles", "processedPages", "failures")


def monitor(path, stale, interval):
    previous = None
    while True:
        record = json.loads(path.read_text(encoding="utf-8"))
        state = record["state"]
        marker = tuple(record.get(k) for k in FIELDS)
        if state == "COMPLETED" and not record.get("failures"):
            print("완료")
            return 0
        if state not in ("STARTING", "LISTS", "PROFILES"):
            print("중단 또는 미완료", state, "실패 건수", record.get("failures", 0))
            return 1
        if marker != previous:
            if previous is None or previous[0] != state:
                print("진행", state, flush=True)
            previous = marker
            changed = time.monotonic()
        if time.monotonic() - changed >= stale or time.time() - path.stat().st_mtime >= stale:
            print("진행 정체", state, flush=True)
            return 2
        time.sleep(interval)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("path", type=Path)
    p.add_argument("--stale", type=int, default=300)
    p.add_argument("--interval", type=int, default=15)
    args = p.parse_args()
    if not 0 < args.interval <= args.stale:
        p.error("0 < interval <= stale")
    try:
        sys.exit(monitor(args.path, args.stale, args.interval))
    except (OSError, KeyError, ValueError, TypeError):
        sys.exit("진행 파일을 읽을 수 없습니다.")
