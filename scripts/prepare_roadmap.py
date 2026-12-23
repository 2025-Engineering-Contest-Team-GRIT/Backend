"""Build minimized, read-only planner resources from a local HanGil evidence folder."""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import re

DEST = Path(__file__).resolve().parents[1] / "src/main/resources/planner"


def rows(path):
    with path.open(encoding="utf-8") as fp:
        for line in fp:
            if line.strip():
                yield json.loads(line)


def study_hint(r, modules):
    # These sources describe helpful preparation or levels, never compulsory prerequisites.
    if (r["major"], r["code"]) == ("P01B", "P012014") and r["term"] in ("20251", "20261"):
        more = ", 언어와 데이터" if r["term"] == "20251" else ""
        return "지정 선수 없음 · 참고 과목은 영어 시스템의 이해, 실용영문법, English Sentence Analysis" + more
    if r["term"].startswith("2026") and r["major"] == "Y070":
        module = modules.get(re.sub(r"\s+", "", r["name"]))
        if module:
            return f"창업트랙 {module} · 권장 흐름 M1 → M2 → M3·M4 → M5 → M6"
    if r["term"].startswith("2026") and r["major"] == "O030":
        # https://www.hansung.ac.kr/viewer/global/112/294/fileDown.do p.1
        basic = {"O030001", "O030002", "O030005"}
        core = {"O030003", "O030004", "O030006", "O030007", "O030008", "O030009", "O030010", "O030011"}
        if r["code"] in basic | core:
            return "학과 로드맵 · " + ("기초" if r["code"] in basic else "핵심") + " 단계"
    return ""


def prepare(source, dest):
    courses = source / "01_교육과정"
    extra = source / "03_비교과"
    modules = {re.sub(r"\s+", "", m["course"]): m["module"]
               for m in rows(source / "02_단과대학/모듈별_과목.jsonl") if m["major_code"] == "Y070"}
    edges = defaultdict(list)
    for e in rows(courses / "선수_후수_전공별.jsonl"):
        if e["result"] == "전체 일치" and e["prior"] and not e["cycle"]:
            edges[e["term"], e["major"], e["course"]].append(e)

    labels = defaultdict(list)
    years = defaultdict(list)
    seen = set()
    for r in rows(courses / "학기별_전공별_과목.jsonl"):
        term, major, code = r["term"], r["major"], r["code"]
        if not re.fullmatch(r"20\d\d[12]", term):
            raise ValueError("정규 학기 형식 오류")
        key = term, major, code, r["category"]
        if key in seen:
            raise ValueError(f"중복 인정 내역 {key}")
        seen.add(key)
        evidence = edges.get((term, major, code), [])
        years[term[:4]].append(dict(
            semester=int(term[-1]), major=major, label=r["major_name"].split("]")[-1].strip(),
            code=code, name=r["name"], category=r["category"], credits=int(r["credits"]),
            grade=int(r["grade"] or 0), active=r["operation"] == "운영",
            prior=sorted({e["prior"] for e in evidence}), choice=evidence[0]["choice"] if evidence else "",
            hint=study_hint(r, modules)
        ))
    for r in rows(extra / "비교과_전공명_대조.jsonl"):
        if r["source"] in ("HS포털", "가이드북") and re.fullmatch("[A-Z0-9]{4}", r["code"]):
            labels[r["id"]].append(r["code"])

    programs = []
    for r in rows(extra / "2026_가이드북_분야별프로그램.jsonl"):
        time = r["time"]
        terms = [s for s, pattern in [(1, r"1학기|1,|하계"), (2, r"2학기|동계")] if re.search(pattern, time)]
        programs.append(dict(key=r["id"], name=r["name"], org=r["org"], group=r["group"],
                             terms=terms or [1, 2], majors=labels[r["id"]], period=time,
                             points=r["numeric"] if r["unit"] == "포인트" else "",
                             start="", end="", url=r["source"]))
    # Keep individual sessions separate. Do not copy recruitment text or student records.
    details = {r["id"]: r for r in rows(extra / "HS포털_상세.jsonl")}
    for r in rows(extra / "HS포털_회차별.jsonl"):
        if len(r["period"]) != 2 or len(r["apply"]) != 2:
            continue
        start, end = r["apply"]
        date = r["period"][0][:10]
        if date[:4] < max(years) or not re.fullmatch(r"https://hsportal\.hansung\.ac\.kr/ko/program/all/view/\d+", r["url"]):
            continue
        meta = details[r["id"]]
        name = r["name"] if r["name"] == r["topic"] else r["name"] + " · " + r["topic"]
        if "취소" in name or "운영중단" in name:
            continue
        programs.append(dict(key=r["session"], name=name, org=meta["org"], group=meta["category"],
                             majors=labels[r["id"]], terms=[1 if 3 <= int(date[5:7]) <= 8 else 2],
                             period=date, points=r["points"], start=start, end=end, url=r["url"]))
    dest.mkdir(parents=True, exist_ok=True)
    for name, data in [*years.items(), ("activities", programs), ("years", sorted(years, reverse=True))]:
        path = dest / f"{name}.json"
        temp = path.with_suffix(".tmp")
        temp.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
        temp.replace(path)
    print(f"{len(years)}개 연도 · 인정 {len(seen)}행 · 비교과 {len(programs)}행")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("--dest", type=Path, default=DEST)
    args = parser.parse_args()
    prepare(args.source, args.dest)
