package grit.guidance.domain.user.service;

import grit.guidance.domain.course.entity.Course;
import grit.guidance.domain.roadmap.planner.PlannerAcademicStore;
import grit.guidance.domain.course.entity.Semester;
import grit.guidance.domain.course.entity.Track;
import grit.guidance.domain.course.repository.CourseRepository;
import grit.guidance.domain.course.repository.TrackRepository;
import grit.guidance.domain.graduation.entity.CrawlingGraduation;
import grit.guidance.domain.graduation.repository.CrawlingGraduationRepository;
import grit.guidance.domain.user.dto.*;
import grit.guidance.domain.user.entity.*;
import grit.guidance.domain.user.repository.CompletedCourseRepository;
import grit.guidance.domain.user.repository.EnrolledCourseRepository;
import grit.guidance.domain.user.repository.UsersRepository;
import grit.guidance.domain.user.repository.UserTrackRepository;
import grit.guidance.global.jwt.JwtService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import grit.guidance.domain.user.entity.GraduationRequirement; // import 추가
import grit.guidance.domain.user.repository.GraduationRequirementRepository; // import 추가
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginService {

    private final UsersRepository usersRepository;
    private final PlannerAcademicStore plannerAcademicStore;
    private final UserTrackRepository userTrackRepository;
    private final CompletedCourseRepository completedCourseRepository;
    private final EnrolledCourseRepository enrolledCourseRepository;
    private final CourseRepository courseRepository;
    private final TrackRepository trackRepository;
    private final CrawlingGraduationRepository crawlingGraduationRepository; // ⭐ 추가: CrawlingGraduation 리포지토리
    private final GraduationRequirementRepository graduationRequirementRepository;
    private final JwtService jwtService;
    private final UsersCrawlingService crawlingService;
    private final CrawlingConditionService crawlingConditionService;

    @Transactional
    public LoginResponse login(LoginRequest request) {
        // 1. 입력값 검증
        if (request.studentId() == null || request.studentId().trim().isEmpty() ||
            request.password() == null || request.password().trim().isEmpty()) {
            throw new IllegalArgumentException("사용자 이름/비밀번호를 작성해주세요.");
        }

        try {
            String studentId = request.studentId().trim();
            String password = request.password().trim();
            
            try (var session = crawlingService.signIn(studentId, password)) {
                Users existingUser = usersRepository.findByStudentId(studentId).orElse(null);
                if (existingUser != null) {
                    boolean full = crawlingConditionService.shouldCrawl(existingUser);
                    try {
                        if (full) {
                            saveOrUpdateAllUserData(studentId, session.academic(password));
                        } else {
                            // 학기 성적 갱신 주기(30일) 사이에도 졸업 인증과 인정점수는 달라진다.
                            var snapshot = session.graduation(password);
                            if (snapshot != null) {
                                var record = crawlingGraduationRepository.findByUsers(existingUser)
                                        .orElseGet(() -> CrawlingGraduation.builder().users(existingUser).build());
                                record.refreshPortal(snapshot);
                                crawlingGraduationRepository.save(record);
                            }
                        }
                    } catch (Exception e) {
                        log.warn("기존 사용자 학사 정보 연동 실패");
                    }
                }
                return new LoginResponse(200, existingUser == null, jwtService.generateToken(studentId));
            }

        } catch (IllegalArgumentException e) {
            throw e; // 그대로 전달
        } catch (Exception e) {
            log.error("학사 요청 처리 중 오류 발생");
            throw new RuntimeException("서버 오류가 발생했습니다.");
        }
    }
    
    /*@Transactional
    private void saveOrUpdateUser(String studentId, HansungDataResponse hansungData) {
        
        // 기존 사용자 조회
        Users existingUser = usersRepository.findByStudentId(studentId).orElse(null);
        
        if (existingUser != null) {
            // 기존 완료된 과목들 삭제 (새로 크롤링한 데이터로 업데이트)
            completedCourseRepository.deleteByUsers(existingUser);
            // 기존 트랙 정보 삭제
            userTrackRepository.deleteByUsers(existingUser);
        } else {
            existingUser = Users.builder()
                .studentId(studentId)
                .gpa(BigDecimal.ZERO)
                .build();
            existingUser = usersRepository.save(existingUser);
        }
        
        // 1. 사용자 트랙 정보 저장
        saveUserTracks(existingUser, hansungData.userInfo().tracks());
        
        // 2. GPA와 취득학점을 크롤링 데이터에서 직접 저장
        BigDecimal gpa = parseGpaFromCreditSummary(hansungData.grades().creditSummary());
        Integer earnedCredits = parseEarnedCreditsFromCreditSummary(hansungData.grades().creditSummary());
        
        existingUser.updateGpa(gpa);
        existingUser.updateEarnedCredits(earnedCredits);
        
        // 3. 시간표 JSON 저장
        existingUser.updateTimetable(hansungData.timetableJson());
        usersRepository.save(existingUser);
        
        // 4. 완료된 과목들 저장
        saveCompletedCourses(existingUser, hansungData.grades().semesters());

        // 5. 수강 중인 과목들 저장
        saveEnrolledCourses(existingUser, hansungData.enrolledCourseNames());
        
        // 6. 사용자 lastCrawlTime과 updatedAt을 현재 시간으로 업데이트
        existingUser.updateLastCrawlTime(); // 크롤링 시간 업데이트
        existingUser = usersRepository.save(existingUser); // @LastModifiedDate 트리거
        
    } */

    @Transactional
    public void saveOrUpdateAllUserData(String studentId, HansungDataResponse hansungData) {

        Users existingUser = usersRepository.findByStudentId(studentId).orElse(null);

        if (existingUser != null) {
            completedCourseRepository.deleteByUsers(existingUser);
            userTrackRepository.deleteByUsers(existingUser);
            // ⭐ 추가: 기존 수강 중인 과목들 삭제 로직 (만약 LoginService에 이 기능이 없었다면 추가)
            // enrolledCourseRepository.deleteByUser(existingUser);
        } else {
            existingUser = Users.builder()
                    .studentId(studentId)
                    .name(hansungData.userInfo().name()) // 크롤링된 이름 저장
                    .gpa(BigDecimal.ZERO)
                    .build();
            existingUser = usersRepository.save(existingUser);
        }

        // 1. 사용자 트랙 정보 저장
        saveUserTracks(existingUser, hansungData.userInfo().tracks());

        // 2. GPA와 취득학점을 크롤링 데이터에서 직접 저장
        BigDecimal gpa = parseGpaFromCreditSummary(hansungData.grades().creditSummary());
        Integer earnedCredits = parseEarnedCreditsFromCreditSummary(hansungData.grades().creditSummary());

        existingUser.updateGpa(gpa);
        existingUser.updateEarnedCredits(earnedCredits);

        // 3. 시간표 JSON 저장
        existingUser.updateTimetable(hansungData.timetableJson());
        
        // 4. 이름, 학년과 학기 정보 업데이트
        if (hansungData.userInfo().name() != null && !hansungData.userInfo().name().trim().isEmpty()) {
            existingUser.updateName(hansungData.userInfo().name());
        }
        if (hansungData.grade() != null) {
            existingUser.updateGrade(hansungData.grade());
        }
        if (hansungData.semester() != null) {
            existingUser.updateSemester(hansungData.semester());
        }
        
        usersRepository.save(existingUser);

        // 4. 완료된 과목들 저장
        saveCompletedCourses(existingUser, hansungData.grades().semesters());

        // 5. 수강 중인 과목들 저장
        saveEnrolledCourses(existingUser, hansungData.enrolledCourseNames());

        // ⭐ 6. 크롤링된 졸업 학점 정보 저장/업데이트 로직 추가
        saveOrUpdateCrawlingGraduationData(existingUser, hansungData);
        // ⭐ 졸업 요건 정보 저장 또는 업데이트
        saveOrUpdateGraduationRequirement(existingUser);
        plannerAcademicStore.refresh(existingUser, hansungData);

        // 7. 사용자 lastCrawlTime과 updatedAt을 현재 시간으로 업데이트
        existingUser.updateLastCrawlTime();
        existingUser = usersRepository.save(existingUser);

    }

    @Transactional
    public void saveOrUpdateCrawlingGraduationData(Users user, HansungDataResponse crawledData) {
        var record = crawlingGraduationRepository.findByUsers(user)
                .orElseGet(() -> CrawlingGraduation.builder().users(user).build());
        record.sync(crawledData);
        crawlingGraduationRepository.save(record);
    }

    @Transactional
    public void saveOrUpdateGraduationRequirement(Users user) {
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
    /**
     * 사용자 트랙 정보 저장
     */
    private void saveUserTracks(Users user, List<String> trackNames) {
        
        for (int i = 0; i < trackNames.size(); i++) {
            String trackName = trackNames.get(i);
            Optional<Track> trackOpt = trackRepository.findByTrackName(trackName);
            if (trackOpt.isPresent()) {
                Track track = trackOpt.get();
                
                // 첫번째 트랙은 PRIMARY, 두번째는 SECONDARY
                TrackType trackType = (i == 0) ? TrackType.PRIMARY : TrackType.SECONDARY;
                
                // 기존 데이터는 이미 삭제되었으므로 중복 체크 불필요
                
                UserTrack userTrack = UserTrack.builder()
                    .users(user)
                    .track(track)
                    .trackType(trackType)
                    .build();
                userTrackRepository.save(userTrack);
            }
        }
    }
    
    /**
     * 크롤링 데이터의 creditSummary에서 GPA 파싱
     */
    private BigDecimal parseGpaFromCreditSummary(Map<String, String> creditSummary) {
        String gpaString = creditSummary.getOrDefault("평균평점", "0.0");
        try {
            return new BigDecimal(gpaString);
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    /**
     * 크롤링 데이터의 creditSummary에서 취득학점 파싱
     */
    private Integer parseEarnedCreditsFromCreditSummary(Map<String, String> creditSummary) {
        String earnedCreditsString = creditSummary.getOrDefault("취득학점", "0");
        try {
            return Integer.parseInt(earnedCreditsString);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
    
    /**
     * 완료된 과목들 저장
     */
    private void saveCompletedCourses(Users user, List<SemesterGradeResponse> semesters) {
        
        // 사용자의 트랙 정보 조회 (Primary, Secondary)
        List<UserTrack> userTracks = userTrackRepository.findByUsers(user);
        Track primaryTrack = null;
        Track secondaryTrack = null;
        
        for (UserTrack userTrack : userTracks) {
            if (userTrack.getTrackType() == TrackType.PRIMARY) {
                primaryTrack = userTrack.getTrack();
            } else if (userTrack.getTrackType() == TrackType.SECONDARY) {
                secondaryTrack = userTrack.getTrack();
            }
        }

        int savedCount = 0;
        int notFoundCount = 0;
        
        // 학년도 기준으로 학년 계산을 위한 연도 리스트 생성
        List<Integer> years = semesters.stream()
                .map(s -> extractYearFromSemesterName(s.semester()))
                .distinct()
                .sorted()
                .collect(Collectors.toList());
        
        for (SemesterGradeResponse semester : semesters) {
            // 학기명에서 연도와 학기 추출 (예: "2024년 1학기" -> 2024, 1)
            int year = extractYearFromSemesterName(semester.semester());
            Semester semesterEnum = extractSemesterFromSemesterName(semester.semester());
            
            // 학년도 기준으로 학년 계산 (가장 오래된 연도 = 1학년)
            int gradeLevel = calculateGradeLevelByYear(year, years);
            
            for (CourseGradeResponse course : semester.courses()) {
                // 과목 코드로 Course 엔티티 찾기
                Optional<Course> courseOpt = courseRepository.findByCourseCode(course.code());
                if (courseOpt.isPresent()) {
                    Course courseEntity = courseOpt.get();
                    
                    // 기존 데이터는 이미 삭제되었으므로 중복 체크 불필요
                    
                    // 성적을 CompletedGrade enum으로 변환
                    CompletedGrade completedGrade = convertToCompletedGrade(course.grade());
                    
                    // 과목의 trackStatus에 따라 사용자의 Primary/Secondary 트랙 매핑
                    Track track = mapTrackStatusToUserTrack(course.trackStatus(), primaryTrack, secondaryTrack);
                    
                    // CompletedCourse 엔티티 생성 및 저장
                    CompletedCourse completedCourse = CompletedCourse.builder()
                        .users(user)
                        .course(courseEntity)
                        .track(track) // 사용자의 Primary/Secondary 트랙 정보
                        .completedYear(year)
                        .gradeLevel(gradeLevel) // 학년도 기준으로 계산된 학년 사용
                        .completedSemester(semesterEnum)
                        .completedGrade(completedGrade) // CompletedGrade enum 저장
                        .gradePoint(completedGrade.getGradePoint()) // 성적 평점 저장
                        .build();
                    
                    completedCourseRepository.save(completedCourse);
                    savedCount++;
                } else {
                    notFoundCount++;
                }
            }
        }
        log.info("기존 과목 테이블 이수 매칭 {}건, 미매칭 {}건", savedCount, notFoundCount);
    }
    
    /**
     * 학기명에서 연도 추출 (예: "2025 학년도 1 학기" -> 2025)
     */
    private int extractYearFromSemesterName(String semesterName) {
        try {
            // "2025 학년도 1 학기" 형태에서 연도 추출
            String yearStr = semesterName.split(" 학년도")[0];
            return Integer.parseInt(yearStr.trim());
        } catch (Exception e) {
            return 2024; // 기본값
        }
    }
    
    /**
     * 학기명에서 Semester enum 추출 (예: "2025 학년도 1 학기" -> FIRST)
     */
    private Semester extractSemesterFromSemesterName(String semesterName) {
        if (semesterName.contains("1 학기")) {
            return Semester.FIRST;
        } else if (semesterName.contains("2 학기")) {
            return Semester.SECOND;
        } else {
            return Semester.FIRST; // 기본값
        }
    }
    
    /**
     * 성적 문자열을 CompletedGrade enum으로 변환
     */
    private CompletedGrade convertToCompletedGrade(String gradeStr) {
        if (gradeStr == null || gradeStr.trim().isEmpty()) {
            return CompletedGrade.F;
        }
        
        String trimmedGrade = gradeStr.trim();
        return switch (trimmedGrade) {
            case "A+" -> CompletedGrade.A_PLUS;
            case "A", "A0" -> CompletedGrade.A;
            case "B+" -> CompletedGrade.B_PLUS;
            case "B", "B0" -> CompletedGrade.B;
            case "C+" -> CompletedGrade.C_PLUS;
            case "C", "C0" -> CompletedGrade.C;
            case "D+" -> CompletedGrade.D_PLUS;
            case "D", "D0" -> CompletedGrade.D;
            case "F", "F0" -> CompletedGrade.F;
            case "P" -> CompletedGrade.PASS;
            default -> {
                yield CompletedGrade.F;
            }
        };
    }
    
    /**
     * 과목의 trackStatus를 사용자의 Primary/Secondary 트랙으로 매핑
     * "제1트랙" -> 사용자의 Primary 트랙
     * "제2트랙" -> 사용자의 Secondary 트랙
     * "" 또는 null -> null
     */
    private Track mapTrackStatusToUserTrack(String trackStatus, Track primaryTrack, Track secondaryTrack) {
        if (trackStatus == null || trackStatus.trim().isEmpty()) {
            return null;
        }

        // 이미 크롤링 서비스에서 정리된 트랙명을 받음
        // "제1트랙", "제2트랙", "" 등의 형태
        if ("제1트랙".equals(trackStatus)) {
            return primaryTrack; // 사용자의 Primary 트랙 반환
        } else if ("제2트랙".equals(trackStatus)) {
            return secondaryTrack; // 사용자의 Secondary 트랙 반환
        } else {
            // 빈 문자열이거나 알 수 없는 경우 null 반환
            return null;
        }
    }
    
    /**
     * 수강 중인 과목들 저장
     */
    private void saveEnrolledCourses(Users user, List<String> enrolledCourseNames) {
        if (enrolledCourseNames == null || enrolledCourseNames.isEmpty()) {
            return;
        }

        // 기존 수강 과목 데이터 삭제
        enrolledCourseRepository.deleteByUser(user);
        
        int savedCount = 0;
        int notFoundCount = 0;
        
        for (String courseName : enrolledCourseNames) {
            var courseOpt = courseRepository.findByCourseName(courseName);
            if (courseOpt.isPresent()) {
                Course course = courseOpt.get();
                EnrolledCourse enrolledCourse = EnrolledCourse.builder()
                        .user(user)
                        .course(course)
                        .build();
                enrolledCourseRepository.save(enrolledCourse);
                savedCount++;
            } else {
                notFoundCount++;
            }
        }
        
        log.info("수강 과목 저장 완료 - 저장됨: {}, 찾을 수 없음: {}, 전체: {}", 
                savedCount, notFoundCount, enrolledCourseNames.size());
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
