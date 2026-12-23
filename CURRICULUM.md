# 한성대 교육과정 수집

[교육과정조회](https://info.hansung.ac.kr/jsp_21/student/kyomu/kyoyukgwajung_aui.jsp)에 올라온 학기 코드를 기준으로 수집합니다. 처음 구축할 때는 전체 기간을, 새 학기 갱신에는 최신 학기를 사용합니다.

| 관리자 API | 수집 범위 |
|---|---|
| `POST /api/admin/courses/curriculum/import/all` | 2018년 1학기부터 학교에 등록된 마지막 학기까지 전 전공 |
| `POST /api/admin/courses/curriculum/import/latest` | 학기 목록에서 가장 큰 유효 코드 한 개의 전 전공 |

최신 실행에서는 과거 학기의 전공·과목 목록을 요청하지 않습니다. 학기별 전공과 과목 목록을 읽고 DB와 비교해야 신규와 변경을 찾을 수 있습니다. 새 학기에는 같은 과목 코드도 새 학기 행을 만들고, 같은 학기 재실행에서는 변경이 없는 과목과 트랙을 다시 쓰지 않습니다. 목록에서 사라진 과목은 보존합니다. 최신 학기의 전공 또는 전체 과목이 비어 있으면 실패로 표시하고 이전 학기로 넘어가지 않습니다.

## 실행

`Backend/.env`의 `HANSUNG_ID`, `HANSUNG_PW`에 종정시 전용 계정을 설정하고 `CURRICULUM_ADMIN_KEY`에 별도 관리자 키를 지정합니다. 서버 환경변수로도 설정할 수 있습니다. 변경 후 백엔드를 재시작하세요. 기존 앱과 동일한 DB 설정을 사용하며 JPA의 `ddl-auto=update`가 테이블을 생성합니다.

백엔드가 실행 중일 때 `Backend` 디렉터리에서 아래 명령을 실행합니다. 예시는 관리자 키가 따옴표 없는 한 줄 값인 경우입니다.

```sh
base=http://localhost:8080/api/admin/courses/curriculum
curriculum_request() {
  sed -n 's/^CURRICULUM_ADMIN_KEY=/X-Curriculum-Key: /p' .env | curl -sS -H @- "$@"
}

# 2018년 1학기 영어영문학부만 수집
curriculum_request -X POST "$base/import?term=20181&major=A040"

# 진행 상태와 결과 확인
curriculum_request "$base/import"
curriculum_request "$base?term=20181"
curriculum_request "$base?term=20181&major=A040"
curriculum_request "$base?term=20182&code=R010057"
curriculum_request "$base/profile?term=20181&code=P010008"
```

아래에서 필요한 명령 하나만 실행합니다. 두 API는 실행 잠금을 공유합니다. 실행 중이면 HTTP 409, 접수되면 202, 관리자 키가 없거나 틀리면 403을 반환합니다.

```sh
# 최초 구축
curriculum_request -X POST "$base/import/all"

# 최신 학기만 갱신
curriculum_request -X POST "$base/import/latest"
```

- `GET /api/admin/courses/curriculum/import`에서 `LISTS` → `PROFILES` → `COMPLETED` 진행을 확인합니다. `PARTIAL`과 `FAILED`의 경우 `failures`와 `errors`에 실패 건수와 최초 20건의 위치 및 사유가 표시됩니다.
- `curriculum_request -X DELETE "$base/import"`로 중단을 요청합니다. 진행 중인 전공이나 프로파일 처리가 끝나면 멈춥니다.
- 전체 실행은 오래 걸릴 수 있습니다. 요청 간 1.5초를 두며 세션 만료 시 한 번 재로그인합니다. 진행 상태와 중복 실행 방지는 서버 프로세스 한 개에서만 유지됩니다.
- 기존 `POST /import`도 유지합니다. 조건을 생략하면 전체 실행이며 `term`과 `major` 조건은 이 경로에서만 받습니다.
- 과목코드와 학교의 프로파일 조회 키가 모두 같으면 이전 학기에 저장한 상세 정보도 재사용합니다. 누락되었거나 처음 보는 키만 요청합니다. 키가 그대로인 본문 변경까지 확인하려면 `?refreshProfiles=true`를 추가하세요. 새 학기 갱신은 호출할 때 실행되며 예약 작업은 없습니다.
- 진행 상태의 `mode`는 `ALL`, `LATEST`, `FILTERED` 중 하나입니다. 학기별 목록 처리가 끝나면 `new_courses`에 신규 학기·과목 코드 쌍, `changed_courses`에 기존 과목의 이름·트랙 정보·프로파일 키 변경 건수를 누적합니다. `unconfirmed_courses`는 전공 전체 조회가 성공한 학기에서 이번 목록에 나오지 않은 기존 과목 수입니다.

## 학기별 과목과 인정 전공 조회

- `GET /api/admin/courses/curriculum?term=20182`는 학기별로 같은 과목 코드를 한 번만 반환합니다. `code`와 `major`는 선택 조건입니다. 전공으로 검색해도 해당 과목을 인정하는 다른 전공까지 `tracks` 배열에 포함합니다.
- `tracks[].major_code`, `tracks[].major_name`, `tracks[].category`로 전공별 이수구분을 확인합니다. 학년과 학점 등도 전공별로 확인하세요.
- 예를 들어 2018년 2학기 마케팅원론(`R010057`)을 조회하면 한 과목에 9개 전공이 연결됩니다. 경영학부에서는 전지, 부동산학과에서는 전선입니다.
- 실행 결과의 `courses`는 학기와 과목 코드로 중복을 제거한 건수입니다. `track_assignments`는 변경 없이 유지된 행을 포함해 확인한 전공별 인정 건수입니다.

## 저장

- `curriculum_course`에서 `(term_code, course_code)`는 유일합니다. 학기가 다르면 같은 코드도 각각 보존합니다.
- `curriculum_track`은 `course_id`로 과목을 참조합니다. 전공 코드와 이수구분별로 학년, 학점, 교과구분, 이론과 실습 시수, 교직, 캡스톤, 운영, 프로파일 제공 여부를 저장합니다. 학점이나 시수가 전공마다 달라도 덮어쓰지 않습니다.
- `curriculum_profile`에 학기·과목코드별로 프로파일을 한 번씩 저장합니다. `profile_json`에는 기본 정보, 학습목표와 개요 등 주요 항목, 병합 셀과 선택값을 포함한 원본 표 구조, 분반별 평가방법이 들어갑니다.
- 전공 한 곳 또는 프로파일 한 건마다 커밋합니다. 재조회한 과목에서 해당 전공의 이수구분이 바뀌면 이전 구분을 교체합니다. 다른 전공의 인정 정보와 다른 학기 자료는 유지합니다.
- 구형 `curriculum_course`에 `major_code` 열이 있다면 서버를 중지하고 DB를 백업한 뒤 [PostgreSQL 변환 스크립트](scripts/merge-curriculum.sql)를 한 번 실행합니다. 새 DB에서는 JPA가 테이블을 자동 생성합니다.

SQL로 과목별 이수구분을 한 행에서 확인할 수 있습니다.

```sql
SELECT c.term_code, c.course_code, c.course_name,
       jsonb_agg(jsonb_build_object('major_code', t.major_code,
                                    'major_name', t.major_name,
                                    'category', t.category,
                                    'credits', t.credits)
                 ORDER BY t.major_code, t.category) AS tracks
FROM curriculum_course c JOIN curriculum_track t ON t.course_id = c.id
WHERE c.term_code = '20182' AND c.course_code = 'R010057'
GROUP BY c.id;
```

## 검증

```sh
# 모의 종정시와 H2 DB로 실행. 로컬에 .hangil-import가 있으면 최신 학기 원본 목록도 두 번 재생
./gradlew test --tests '*curriculum.*' --tests '*PortalAccessBlockTest'

# 실제 종정시에서 전공 한 곳과 구·신형 프로파일을 읽고 임시 H2에 저장해 검증합니다.
RUN_CURRICULUM_LIVE_TEST=true ./gradlew test --rerun-tasks --tests '*CurriculumLiveTest'
```
