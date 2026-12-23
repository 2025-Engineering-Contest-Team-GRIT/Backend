package grit.guidance.domain.user.service;

import grit.guidance.domain.course.entity.Course;
import grit.guidance.domain.roadmap.planner.PlannerAcademicStore;
import grit.guidance.domain.course.entity.Semester;
import grit.guidance.domain.course.entity.Track;
import grit.guidance.domain.course.repository.CourseRepository;
import grit.guidance.domain.course.repository.TrackRepository;
import grit.guidance.domain.graduation.entity.CrawlingGraduation;
import grit.guidance.domain.graduation.repository.CrawlingGraduationRepository;
import grit.guidance.domain.user.dto.HansungDataResponse;
import grit.guidance.domain.user.dto.MajorRequiredCreditsResponse;
import grit.guidance.domain.user.dto.SemesterGradeResponse;
import grit.guidance.domain.user.dto.CourseGradeResponse;
import grit.guidance.domain.user.entity.*;
import grit.guidance.domain.user.repository.CompletedCourseRepository;
import grit.guidance.domain.user.repository.GraduationRequirementRepository;
import grit.guidance.domain.user.repository.UserTrackRepository;
import grit.guidance.domain.user.repository.UsersRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import grit.guidance.domain.user.entity.TrackType;
import grit.guidance.domain.graduation.repository.CrawlingGraduationRepository;
import grit.guidance.domain.user.entity.GraduationRequirement; // import 추가
import grit.guidance.domain.user.repository.GraduationRequirementRepository; // import 추가
@Slf4j
@Service
@RequiredArgsConstructor
public class UserAcademicInfoSyncService {

    private final UsersCrawlingService crawlingService;
    private final UsersRepository usersRepository;
    private final PlannerAcademicStore plannerAcademicStore;
    private final CourseRepository courseRepository;
    private final TrackRepository trackRepository;
    private final UserTrackRepository userTrackRepository;
    private final CompletedCourseRepository completedCourseRepository;
    private final CrawlingGraduationRepository crawlingGraduationRepository;
    private final GraduationRequirementRepository graduationRequirementRepository;

    @Transactional
    public void syncHansungInfo(String studentId, String password) {
        try {
            // 1. 크롤링 서비스 호출하여 데이터 가져오기
            HansungDataResponse crawledData = crawlingService.fetchHansungData(studentId, password);

            // 2. 사용자 정보 찾기 또는 신규 생성
            Users users = usersRepository.findByStudentId(studentId)
                    .orElseGet(() -> usersRepository.save(Users.builder().studentId(studentId).build()));

            // 3. 사용자 정보(GPA, 취득학점, 시간표, 학년, 학기) 업데이트
            users.updateGpa(parseGpa(crawledData.grades().creditSummary()));
            users.updateEarnedCredits(parseEarnedCredits(crawledData.grades().creditSummary()));
            users.updateTimetable(crawledData.timetableJson());

            if (crawledData.grade() != null) {
                users.updateGrade(crawledData.grade());
            } else {
                log.warn("크롤링된 학년이 null입니다!");
            }
            if (crawledData.semester() != null) {
                users.updateSemester(crawledData.semester());
            } else {
                log.warn("크롤링된 학기가 null입니다!");
            }
            users.updateLastCrawlTime();

            // 4. 기존 이수 내역 및 트랙 정보 삭제 (최신 정보로 덮어쓰기 위해)
            completedCourseRepository.deleteByUsers(users);
            userTrackRepository.deleteByUsers(users);

            // 5. 새로 크롤링한 트랙 정보 저장
            saveUserTracks(users, crawledData.userInfo().tracks());

            // 6. 새로 크롤링한 이수 과목 정보 저장
            saveCompletedCourses(users, crawledData.grades().semesters());
            saveGraduationRequirement(users);

            // ⭐ CrawlingGraduation 저장 로직 추가
            saveOrUpdateCrawlingGraduationData(users, crawledData);

            // ⭐ GraduationRequirement 저장 로직 추가
            saveOrUpdateGraduationRequirement(users);
            plannerAcademicStore.refresh(users, crawledData);

            log.info("학사 정보 동기화 완료");

        } catch (Exception e) {
            log.error("학사 정보 동기화 실패");
            throw new RuntimeException("사용자 정보 동기화에 실패했습니다.", e);
        }
    }

    @Transactional
    public void saveOrUpdateCrawlingGraduationData(Users user, HansungDataResponse crawledData) {
        var record = crawlingGraduationRepository.findByUsers(user)
                .orElseGet(() -> CrawlingGraduation.builder().users(user).build());
        record.sync(crawledData);
        crawlingGraduationRepository.save(record);
    }

    // ⭐ GraduationRequirement 객체를 생성하고 저장하는 메소드
    @Transactional
    public void saveGraduationRequirement(Users user) {
        // 이미 해당 사용자의 졸업 요건이 있다면 새로 만들지 않음
        if (graduationRequirementRepository.findByUsers(user).isEmpty()) {
            GraduationRequirement newRequirement = GraduationRequirement.builder()
                    .users(user)
                    .capstoneCompleted(false)
                    .thesisSubmitted(false)
                    .awardOrCertificateReceived(false)
                    .build();
            graduationRequirementRepository.save(newRequirement);
        }
    }

    // ⭐ GraduationRequirement 저장/업데이트 메서드
    @Transactional
    public void saveOrUpdateGraduationRequirement(Users user) {
        // 이미 데이터가 존재하면 아무 작업도 하지 않음
        if (graduationRequirementRepository.findByUsers(user).isEmpty()) {
            GraduationRequirement newRequirement = GraduationRequirement.builder()
                    .users(user)
                    .capstoneCompleted(false)
                    .thesisSubmitted(false)
                    .awardOrCertificateReceived(false)
                    .build();
            graduationRequirementRepository.save(newRequirement);
        }
    }

    private void saveUserTracks(Users users, List<String> names) {
        // Keep the original position even if only the second track exists in the legacy table.
        for (int i = 0; i < Math.min(2, names.size()); i++) {
            TrackType type = i == 0 ? TrackType.PRIMARY : TrackType.SECONDARY;
            trackRepository.findByTrackName(names.get(i)).ifPresent(track ->
                    userTrackRepository.save(UserTrack.builder().users(users).track(track).trackType(type).build()));
        }
    }

    // ⭐ saveCompletedCourses 메서드 수정
    private void saveCompletedCourses(Users user, List<SemesterGradeResponse> semesters) {
        // 학년도 기준으로 학년 계산을 위한 연도 리스트 생성
        List<Integer> years = semesters.stream()
                .map(s -> parseYearFromSemesterString(s.semester()))
                .distinct()
                .sorted()
                .collect(Collectors.toList());
        
        List<CompletedCourse> newCompletedCourses = semesters.stream()
                .flatMap(semester -> semester.courses().stream()
                        .map(courseGrade -> {
                            Optional<Course> courseOpt = courseRepository.findByCourseCode(courseGrade.code());
                            if (courseOpt.isPresent()) {
                                Course course = courseOpt.get();

                                // ⭐⭐⭐ 트랙 상태 문자열을 기반으로 DB에 저장된 실제 트랙 엔티티를 찾아서 연결 ⭐⭐⭐
                                Track track = null;
                                if (!courseGrade.trackStatus().isEmpty()) {
                                    // 크롤링 서비스에서 "제1트랙" 또는 "제2트랙"으로 정리된 트랙명을 사용
                                    String trackStatus = courseGrade.trackStatus();

                                    // 사용자의 실제 트랙 이름과 매핑
                                    // 예: "제1트랙" -> "모바일소프트웨어트랙"
                                    String actualTrackName = getActualTrackNameFromStatus(user.getStudentId(), trackStatus);
                                    if (actualTrackName != null) {
                                        track = trackRepository.findByTrackName(actualTrackName).orElse(null);
                                    }

                                }

                                CompletedGrade gradeEnum = parseGradeFromString(courseGrade.grade());
                                
                                // 학년도 기준으로 학년 계산
                                int year = parseYearFromSemesterString(semester.semester());
                                int gradeLevel = calculateGradeLevelByYear(year, years);

                                // CompletedCourse 엔티티 생성
                                return CompletedCourse.builder()
                                        .users(user)
                                        .course(course)
                                        .track(track) // 파싱된 Track 엔티티를 저장
                                        .completedYear(year)
                                        .gradeLevel(gradeLevel) // 학년도 기준으로 계산된 학년 사용
                                        .completedSemester(parseSemesterFromSemesterString(semester.semester()))
                                        .completedGrade(gradeEnum)
                                        .gradePoint(gradeEnum.getGradePoint())
                                        .build();
                            } else {
                                return null;
                            }
                        }))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        completedCourseRepository.saveAll(newCompletedCourses);
    }

    private BigDecimal parseGpa(Map<String, String> creditSummary) {
        // ... 기존 로직과 동일
        String gpaString = creditSummary.getOrDefault("평균평점", "0.0");
        try {
            return new BigDecimal(gpaString);
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private Integer parseEarnedCredits(Map<String, String> creditSummary) {
        String earnedCreditsString = creditSummary.getOrDefault("취득학점", "0");
        try {
            return Integer.parseInt(earnedCreditsString);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private Integer parseYearFromSemesterString(String semesterString) {
        // ... 기존 로직과 동일
        if (semesterString == null || semesterString.length() < 4) {
            return 0;
        }
        return Integer.parseInt(semesterString.substring(0, 4));
    }

    private Semester parseSemesterFromSemesterString(String semesterString) {
        // ... 기존 로직과 동일
        if (semesterString == null) {
            return Semester.FIRST;
        }
        String processedString = semesterString.replaceAll("\\s+", "");

        if (processedString.contains("여름학기")) {
            return Semester.SUMMER;
        }
        if (processedString.contains("겨울학기")) {
            return Semester.WINTER;
        }
        if (processedString.contains("2학기")) {
            return Semester.SECOND;
        }

        return Semester.FIRST;
    }

    private CompletedGrade parseGradeFromString(String gradeString) {
        // ... 기존 로직과 동일
        return switch (gradeString) {
            case "A+" -> CompletedGrade.A_PLUS;
            case "A0", "A" -> CompletedGrade.A;
            case "B+" -> CompletedGrade.B_PLUS;
            case "B0", "B" -> CompletedGrade.B;
            case "C+" -> CompletedGrade.C_PLUS;
            case "C0", "C" -> CompletedGrade.C;
            case "D+" -> CompletedGrade.D_PLUS;
            case "D0", "D" -> CompletedGrade.D;
            case "P", "Pass", "인정" -> CompletedGrade.PASS; // "인정" 추가
            case "F", "Fail" -> CompletedGrade.F;
            default -> {
                yield CompletedGrade.F;
            }
        };
    }

    // ⭐⭐ 새로 추가된 로직: "제1트랙"을 실제 트랙 이름으로 변환 ⭐⭐
    private String getActualTrackNameFromStatus(String studentId, String trackStatus) {
        Users user = usersRepository.findByStudentId(studentId).orElse(null);
        if (user == null) {
            return null;
        }

        List<UserTrack> userTracks = userTrackRepository.findByUsers(user);

        if ("제1트랙".equals(trackStatus)) {
            // PRIMARY 트랙 이름 반환
            return userTracks.stream()
                    .filter(ut -> ut.getTrackType() == TrackType.PRIMARY) // ⭐ 이 부분 수정: UserTrack.TrackType -> TrackType
                    .findFirst()
                    .map(ut -> ut.getTrack().getTrackName())
                    .orElse(null);
        } else if ("제2트랙".equals(trackStatus)) {
            // SECONDARY 트랙 이름 반환
            return userTracks.stream()
                    .filter(ut -> ut.getTrackType() == TrackType.SECONDARY) // ⭐ 이 부분 수정: UserTrack.TrackType -> TrackType
                    .findFirst()
                    .map(ut -> ut.getTrack().getTrackName())
                    .orElse(null);
        }
        return null;
    }
    
    /**
     * 학년도 기준으로 학년을 계산합니다.
     * 가장 오래된 학년도 = 1학년, 그 다음 = 2학년, ...
     * 
     * @param year 계산할 연도
     * @param years 정렬된 연도 리스트 (오래된 순)
     * @return 계산된 학년 (1-4)
     */
    private int calculateGradeLevelByYear(int year, List<Integer> years) {
        int index = years.indexOf(year);
        if (index == -1) {
            return 1;
        }
        
        int gradeLevel = index + 1;
        
        // 4학년을 초과하는 경우 4학년으로 제한
        if (gradeLevel > 4) {
            return 4;
        }
        
        return gradeLevel;
    }
}
