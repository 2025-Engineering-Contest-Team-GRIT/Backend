# 한성길라잡이 백엔드

공통 지침은 상위 폴더의 `AGENTS.md`와 [harness/PLAN.md](harness/PLAN.md)에 있다. 이 저장소에서는 `python3 harness/run.py status`로 현재 작업을 확인한다. 프론트엔드는 같은 상위 폴더의 `Frontend`다.

- Java 21, Gradle Wrapper, Spring Boot, JPA를 사용한다. 실제 종정시 및 외부 API가 필요 없는 테스트를 우선한다. 기본 검증은 `python3 harness/run.py check`로 실행한다.
- 과목의 기준은 학기와 과목 코드다. 인정 트랙마다 다른 이수구분, 학점, 학년을 보존한다. 교육과정과 실제 개설 강좌를 구분한다.
- 기존 로드맵이 사용하는 `course`와 새 수집 테이블 `curriculum_course`의 용도가 다르다. 조회 경로와 API 소비자를 확인하고 변경한다. `/reload`는 데이터에 영향을 주므로 검사용 호출로 쓰지 않는다.
- 수정 후 [완료 기준](harness/VALIDATION.md)을 확인한다. 운영 데이터, 로그인 값, 원본 응답을 커밋하지 않는다.
