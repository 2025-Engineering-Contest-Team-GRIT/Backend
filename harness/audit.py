"""Read only the term, major and course responses saved by the curriculum import."""
import json
import re
from pathlib import Path


def records(folder, name):
    path = folder / name
    if not path.is_file() or path.is_symlink():
        raise ValueError(f"누락된 원본 {name}")
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, list) or not data:
        raise ValueError(f"비어 있거나 잘못된 원본 {name}")
    return data


def audit(folder: Path):
    terms = [row["code"] for row in records(folder, "terms.json")
             if re.fullmatch(r"[0-9]{4}[1-4]", row["code"]) and row["code"] >= "20181"]
    if len(set(terms)) != len(terms) or "20181" not in terms:
        raise ValueError("학기 목록 중복 또는 시작 학기 누락")
    courses, profiles, tracks = {}, {}, set()
    for term in sorted(terms):
        majors = set()
        for major in records(folder, f"{term}-majors.json"):
            m = major["code"]
            if not re.fullmatch(r"[A-Za-z0-9_-]{1,40}", m) or m in majors:
                raise ValueError(f"{term} 전공 코드 중복 또는 형식 오류")
            majors.add(m)
            for row in records(folder, f"{term}-{m}-rows.json"):
                code, name, grade_type = row["code"], row["name"], row["category"]
                key = term, code
                link = term, code, m, grade_type
                if not code.strip() or not name.strip() or courses.setdefault(key, name) != name:
                    raise ValueError(f"{term}/{m} 과목 코드 또는 이름 불일치")
                if link in tracks:
                    raise ValueError(f"{term}/{m}/{code} 동일 이수구분 중복")
                tracks.add(link)
                source = row["profileKey"]
                if source and (source[6:] != code or profiles.setdefault(key, source) != source):
                    raise ValueError(f"{term}/{m}/{code} 프로파일 키 불일치")
    return dict(terms=len(terms), courses=len(courses), tracks=len(tracks),
                profile_targets=len(profiles), source_pages=len(set(profiles.values())))


if __name__ == "__main__":
    import sys
    print(json.dumps(audit(Path(sys.argv[1]))))
