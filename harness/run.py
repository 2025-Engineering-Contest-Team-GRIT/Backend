"""HanGil 작업 선택, 로컬 검증, 검수 기록. 구현과 수정은 현재 Codex 세션이 맡는다."""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import subprocess as sp
import sys
import time
from datetime import datetime

HERE = Path(__file__).resolve().parent
BACK = HERE.parent
ROOT = BACK.parent
FRONT = ROOT / "Frontend"
ARCHIVE = ROOT / ".hangil-import"
OUT = BACK / ".harness"


def tasks():
    table = {}
    for line in (HERE / "TASKS.md").read_text(encoding="utf-8").splitlines():
        if not line.startswith("|") or line.startswith(("| ID ", "|---")):
            continue
        key, title, condition = (s.strip() for s in line.strip("|").split("|"))
        if not re.fullmatch(r"[A-Z]+\d+", key) or key in table or not title or not condition:
            raise ValueError("TASKS.md 작업 정의를 확인하세요.")
        table[key] = (title, condition)
    if not table:
        raise ValueError("등록된 작업이 없습니다.")
    return table


def fingerprint():
    """수정 중인 파일과 아직 커밋하지 않은 신규 파일까지 검사 결과에 묶는다."""
    h = hashlib.sha256()
    if (ROOT / "AGENTS.md").is_file():
        h.update((ROOT / "AGENTS.md").read_bytes())
    for repo in (BACK, FRONT):
        paths = sp.check_output(["git", "ls-files", "-z", "--cached", "--others",
                                 "--exclude-standard"], cwd=repo)
        h.update(repo.name.encode())
        for name in sorted(set(paths.split(b"\0")) - {b""}):
            p = repo / os.fsdecode(name)
            if p.name.startswith(".env") and p.name != ".env.example":
                continue
            h.update(name + b"\0")
            if p.is_symlink():
                h.update(os.fsencode(os.readlink(p)))
            elif p.is_file():
                h.update(hashlib.sha256(p.read_bytes()).digest())
            else:
                h.update(b"missing")
    for pattern in ("terms.json", "*-majors.json", "*-rows.json"):
        for path in sorted(ARCHIVE.glob(pattern)):
            h.update(path.name.encode())
            if path.is_symlink():
                raise ValueError("교육과정 원본 경로에 심볼릭 링크가 있습니다.")
            h.update(hashlib.sha256(path.read_bytes()).digest())
    return h.hexdigest()


def checks():
    yield "harness", HERE, [sys.executable, "-B", "-m", "unittest", "discover", "-p", "test_*.py"]
    for repo in (BACK, FRONT):
        yield repo.name + "-diff", repo, ["git", "diff", "--check"]
        yield repo.name + "-staged", repo, ["git", "diff", "--cached", "--check"]
    if ARCHIVE.exists():
        yield "curriculum", HERE, [sys.executable, "-B", "audit.py", str(ARCHIVE)]
    yield "backend", BACK, ["./gradlew", "--console=plain", "--init-script", str(HERE / "local.gradle"),
                            "test", "bootJar"]
    yield "lint", FRONT, ["npm", "run", "lint", "--", "src"]
    yield "types", FRONT, ["./node_modules/.bin/tsc", "--noEmit", "--incremental", "false"]
    yield "jest", FRONT, ["npm", "test", "--", "--runInBand", "--watchman=false"]
    yield "next", FRONT, ["npm", "run", "build"]


def execute(cwd, command, logfile, timeout=600):
    env = {**os.environ, "CI": "true", "NEXT_TELEMETRY_DISABLED": "1",
           "BASE_URL": "http://localhost:8080", "RUN_CURRICULUM_LIVE_TEST": "false",
           "RUN_PERSONAL_PORTAL_TEST": "false"}
    with logfile.open("w", encoding="utf-8") as log:
        try:
            process = sp.Popen(command, cwd=cwd, stdin=sp.DEVNULL, stdout=log, stderr=sp.STDOUT,
                               env=env, start_new_session=True)
        except OSError as error:
            print(error, file=log)
            return 127
        try:
            return process.wait(timeout=timeout)
        except (sp.TimeoutExpired, KeyboardInterrupt) as error:
            for sig in (signal.SIGTERM, signal.SIGKILL):
                try:
                    os.killpg(process.pid, sig)
                    process.wait(timeout=5)
                    break
                except ProcessLookupError:
                    break
                except sp.TimeoutExpired:
                    continue
            if isinstance(error, KeyboardInterrupt):
                raise
            print("검사 시간 초과", file=log)
            return 124


def stamp():
    return datetime.now().astimezone().isoformat(timespec="seconds")


def write(path, text):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(text, encoding="utf-8")
    tmp.replace(path)


def save(state):
    state["updated"] = stamp()
    write(OUT / "state.json", json.dumps(state, ensure_ascii=False, indent=2) + "\n")
    lines = ["# 한성길라잡이 개발 현황", "", state["updated"], ""]
    for key, (title, _) in tasks().items():
        entry = state["work"].get(key, {})
        lines += [f"## {key} {title}", "", entry.get("phase", "대기"), ""]
        for label, field in [("계획", "plan"), ("재개 지점", "note"), ("검수", "review"),
                             ("확인 결과", "evidence"), ("남은 제약", "risk")]:
            if entry.get(field):
                lines += [f"- **{label}** {entry[field]}"]
        for step, result in entry.get("checks", {}).items():
            lines += [f"- {step}  {result}"]
        lines.append("")
    write(OUT / "report.md", "\n".join(lines))


def validate(state, entry):
    run = OUT / "runs" / str(time.time_ns())
    run.mkdir(parents=True)
    before = fingerprint()
    entry.update(phase="검사 중", run=str(run.relative_to(OUT)), checks={})
    entry.pop("verified", None)
    save(state)
    for name, cwd, command in checks():
        entry["checks"][name] = "실행 중"
        save(state)
        print(name, flush=True, end="  ")
        rc = execute(cwd, command, run / (name + ".log"))
        result = "통과" if rc == 0 else f"실패 ({rc})"
        entry["checks"][name] = result
        print(result, flush=True)
        save(state)
    if not ARCHIVE.exists():
        entry["checks"]["curriculum"] = "자료 없음, 미검증"
    if any(v.startswith("실패") for v in entry["checks"].values()):
        entry["phase"] = "수정 필요"
    elif before != fingerprint():
        entry["phase"] = "검사 중 파일 변경, 재검증 필요"
    else:
        entry.update(phase="검수 대기", verified=before)
    save(state)
    print(entry["phase"], run)
    return 0 if entry.get("verified") else 1


def transition(state, args):
    queue = tasks()
    key = state.get("active")
    work = state["work"]
    next_key = next((k for k in queue if work.get(k, {}).get("phase") != "완료"), None)
    if args.command == "status":
        print("완료", ", ".join(k for k in queue if work.get(k, {}).get("phase") == "완료") or "없음")
        if not key and not next_key:
            print("등록된 작업 완료")
            return 0
        selected = key or next_key
        print("현재" if key else "다음", selected, *queue[selected], sep="  ")
        if key:
            entry = work[key]
            print(entry["phase"], entry["plan"], entry.get("note", ""))
            if entry.get("verified") and entry["verified"] != fingerprint():
                print("파일 변경으로 재검증 필요")
            for name, result in entry.get("checks", {}).items():
                if result != "통과":
                    print(name, result, OUT / entry["run"] / (name + ".log"))
        return 0
    if args.command == "start":
        if key:
            raise ValueError(f"{key} 진행 중. status에서 재개 지점을 확인하세요.")
        selected = args.task or next_key
        if selected not in queue:
            raise ValueError("TASKS.md에서 작업 ID를 확인하세요.")
        state["active"] = selected
        work[selected] = dict(plan=args.plan, phase="진행 중", started=stamp())
        save(state)
        print(selected, *queue[selected])
        return 0
    if args.command == "check" and not key:
        return validate(state, state.setdefault("baseline", {}))
    if not key:
        raise ValueError("먼저 start로 작업을 선택하세요.")
    entry = work[key]
    if args.command == "check":
        return validate(state, entry)
    if args.command == "note":
        entry.update(note=args.text, phase="보류" if args.blocked else "진행 중")
        entry.pop("verified", None)
    if args.command == "finish":
        if entry.get("phase") != "검수 대기" or entry.get("verified") != fingerprint():
            raise ValueError("현재 코드의 검사 통과 기록이 필요합니다. check를 다시 실행하세요.")
        entry.update(phase="완료", review=args.review, evidence=args.evidence, risk=args.risk, finished=stamp())
        state["active"] = None
    save(state)
    print(key, entry["phase"])
    return 0


def nonempty(value):
    if not value.strip():
        raise argparse.ArgumentTypeError("빈 기록은 허용하지 않습니다.")
    return value.strip()


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="command", required=True)
    actions.add_parser("status", help="진행 중인 작업과 다음 작업 확인")
    start = actions.add_parser("start", help="계획을 기록하고 시작")
    start.add_argument("task", nargs="?")
    start.add_argument("--plan", required=True, type=nonempty)
    note = actions.add_parser("note", help="중간 결과와 재개할 위치 기록")
    note.add_argument("text", type=nonempty)
    note.add_argument("--blocked", action="store_true")
    actions.add_parser("check", help="백엔드, 프론트, 원본 검사")
    finish = actions.add_parser("finish", help="검수와 검증 근거를 기록하고 완료")
    finish.add_argument("--review", type=nonempty, required=True)
    finish.add_argument("--evidence", type=nonempty, required=True)
    finish.add_argument("--risk", type=nonempty, required=True)
    args = parser.parse_args()
    OUT.mkdir(mode=0o700, exist_ok=True)
    with (OUT / "lock").open("a") as lock:
        if args.command != "status":
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        path = OUT / "state.json"
        state = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {"work": {}}
        return transition(state, args)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except BlockingIOError:
        sys.exit("검증이 이미 실행 중입니다. status로 진행 상태를 확인하세요.")
    except (ValueError, OSError, sp.CalledProcessError) as error:
        sys.exit(str(error))
