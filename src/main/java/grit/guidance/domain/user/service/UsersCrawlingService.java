package grit.guidance.domain.user.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.course.entity.Semester;
import grit.guidance.domain.graduation.entity.PortalGraduation;
import grit.guidance.domain.user.dto.*; // 위에서 만든 DTO들을 임포트
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class UsersCrawlingService {

    private final ObjectMapper objectMapper;
    private final HansungPortalClient portalClient;
    private final HsPortalPoints hsPortalPoints;

    private static final String HANSUNG_INFO_URL = "https://info.hansung.ac.kr";

    /**
     * 한성대학교 데이터 크롤링 (기본 메서드)
     */
    public HansungDataResponse fetchHansungData(String studentId, String password) throws Exception {
        try (var session = signIn(studentId, password)) {
            return session.academic(password);
        }
    }

    // 기존 사용자 로그인과 학사 연동이 같은 요청 전용 세션을 사용한다.
    PortalSession signIn(String studentId, String password) {
        RestTemplate restTemplate = portalClient.createRestTemplate();

        // 1. 로그인 요청
        HttpHeaders loginHeaders = new HttpHeaders();
        loginHeaders.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        MultiValueMap<String, String> loginBody = new LinkedMultiValueMap<>();
        loginBody.add("id", studentId);
        loginBody.add("passwd", password);
        HttpEntity<MultiValueMap<String, String>> loginRequest = new HttpEntity<>(loginBody, loginHeaders);

        try {
            ResponseEntity<byte[]> loginResponse = restTemplate.postForEntity(
                    HANSUNG_INFO_URL + "/servlet/s_gong.gong_login_ssl",
                    loginRequest,
                    byte[].class
            );
            if (loginResponse.hasBody()) {
                readPortalHtml(loginResponse.getBody());
            }
            List<String> cookies = loginResponse.getHeaders().get(HttpHeaders.SET_COOKIE);
            if (cookies == null || cookies.stream().noneMatch(c -> c.matches("(?i)^ssotoken=[^;\\s\"]+.*"))) {
                throw new IllegalArgumentException("로그인에 실패했습니다. 학번 또는 비밀번호를 확인해주세요.");
            }
            return new PortalSession(restTemplate, studentId);
        } catch (HttpClientErrorException.Forbidden e) {
            throw new PortalAccessBlockedException();
        }
    }

    final class PortalSession implements AutoCloseable {
        private final RestTemplate client;
        private final String studentId;

        private PortalSession(RestTemplate client, String studentId) {
            this.client = client;
            this.studentId = studentId;
        }

        HansungDataResponse academic(String password) throws Exception {
            try {
                return fetchAcademicData(client, studentId, password);
            } catch (HttpClientErrorException.Forbidden e) {
                throw new PortalAccessBlockedException();
            }
        }

        PortalGraduation graduation(String password) {
            return linkPoints(graduation(), studentId, password);
        }

        PortalGraduation graduation() {
            var main = client.getForEntity(HANSUNG_INFO_URL + "/jsp_21/index.jsp", byte[].class);
            return fetchGraduation(client, parseUserInfoHtml(readPortalHtml(main.getBody())));
        }

        @Override public void close() {
            logoutFromHansung(client);
        }
    }

    // 개인의 종정시 인증 및 학사 연동이 확인된 후에만 별도 HS포털 세션을 만든다.
    private PortalGraduation linkPoints(PortalGraduation snapshot, String studentId, String password) {
        if (snapshot == null) return null;
        var points = hsPortalPoints.fetch(studentId, password);
        return snapshot.withHsPoints(points.value(), points.state());
    }

    private PortalGraduation fetchGraduation(RestTemplate client, UserInfoResponse profile) {
        if (profile.name() == null || profile.name().isBlank()) return null;
        return GraduationPortal.parse(profile.tracks(),
                graduationPage(client, profile, GraduationPortal.REQUIREMENTS),
                graduationPage(client, profile, GraduationPortal.ASSESSMENT));
    }

    private Document graduationPage(RestTemplate client, UserInfoResponse profile, String path) {
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.REFERER, HANSUNG_INFO_URL + "/jsp_21/index.jsp");
        try {
            var response = client.exchange(HANSUNG_INFO_URL + path, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
            if (!response.getStatusCode().is2xxSuccessful()) return null;
            String html = readPortalHtml(response.getBody());
            if (!profile.equals(parseUserInfoHtml(html))) return null;
            return Jsoup.parse(html);
        } catch (RuntimeException ex) {
            // 메뉴 이용 대상이 아니거나 일시적으로 응답을 받지 못해도 기존 학사 연동은 계속한다.
            log.warn("종정시 졸업 정보 일부 조회 불가");
            return null;
        }
    }

    private HansungDataResponse fetchAcademicData(RestTemplate restTemplate, String studentId, String password) throws Exception {
        // 2. 메인 페이지 GET (사용자 정보 파싱)
        ResponseEntity<byte[]> mainPageResponse = restTemplate.getForEntity(
                HANSUNG_INFO_URL + "/jsp_21/index.jsp",
                byte[].class
        );
        String mainPageHtml = readPortalHtml(mainPageResponse.getBody());
        UserInfoResponse userInfo = parseUserInfoHtml(mainPageHtml);

        // 3. 성적 페이지 GET 및 파싱
        HttpHeaders gradePageHeaders = new HttpHeaders();
        gradePageHeaders.add(HttpHeaders.REFERER, HANSUNG_INFO_URL + "/index.jsp");
        ResponseEntity<byte[]> gradePageResponse = restTemplate.exchange(
                HANSUNG_INFO_URL + "/jsp_21/student/grade/total_grade.jsp",
                HttpMethod.GET,
                new HttpEntity<>(gradePageHeaders),
                byte[].class
        );
        String gradePageHtml = readPortalHtml(gradePageResponse.getBody());
        TotalGradeResponse grades = parseGradeHtml(gradePageHtml);
        MajorRequiredCreditsResponse majorCredits = parseMajorRequiredCredits(Jsoup.parse(gradePageHtml));
        
        // 학년과 학기 정보 파싱
        log.info("학년과 학기 정보 파싱 시작");
        Integer grade = parseGradeFromHtml(gradePageHtml);
        Semester semester = calculateCurrentSemester();


        // 4. 시간표 데이터 크롤링
        List<TimetableEventDto> rawEvents = fetchTimetableEvents(restTemplate, studentId);
        List<String> enrolledCourseNames = rawEvents.stream()
                .map(TimetableEventDto::title)
                .filter(title -> title != null && !title.trim().isEmpty())
                .map(this::extractCourseName)
                .distinct()
                .toList();
        List<TimetableDetailDto> timetableEvents = rawEvents.stream()
                .map(this::parseTimetableEventFromJson)
                .toList();
        String timetableJson = objectMapper.writeValueAsString(timetableEvents);

        // 5. 모든 결과를 통합하여 반환
        return new HansungDataResponse(
                userInfo,
                grades,
                majorCredits,
                enrolledCourseNames,
                timetableJson,
                grade,
                semester,
                linkPoints(fetchGraduation(restTemplate, userInfo), studentId, password)
        );
    }

    private String readPortalHtml(byte[] body) {
        if (body == null || body.length == 0) {
            throw new IllegalStateException("종합정보시스템이 빈 페이지를 반환했습니다.");
        }
        checkForPortalBlock(new String(body, StandardCharsets.UTF_8));
        String html = new String(body, Charset.forName("euc-kr"));
        checkForPortalBlock(html);
        return html;
    }

    private void checkForPortalBlock(String body) {
        if (body != null && body.contains("보안 정책에 따라 차단되었습니다")) {
            throw new PortalAccessBlockedException();
        }
    }

    /**
     * 한성대 사이트에서 로그아웃 처리
     */
    private void logoutFromHansung(RestTemplate restTemplate) {
        try {
            HttpHeaders logoutHeaders = new HttpHeaders();
            logoutHeaders.add(HttpHeaders.REFERER, HANSUNG_INFO_URL + "/index.jsp");
            
            restTemplate.exchange(
                HANSUNG_INFO_URL + "/servlet/s_gong.gong_logout",
                HttpMethod.GET,
                new HttpEntity<>(logoutHeaders),
                String.class
            );
            
            log.info("한성대 사이트 로그아웃 요청 완료");
        } catch (Exception e) {
            log.warn("한성대 사이트 로그아웃 중 오류");
        }
    }

    // --- 파싱 로직 ---

    private MajorRequiredCreditsResponse parseMajorRequiredCredits(Document doc) {
        // ... (기존 로직과 동일) ...
        String majorBasic1 = getCreditValueById(doc, "my_jungi1");
        String majorRequired1 = getCreditValueById(doc, "my_junji1");
        String majorSubtotal1 = getCreditValueById(doc, "my_junhap1");

        String majorBasic2 = getCreditValueById(doc, "my_jungi2");
        String majorRequired2 = getCreditValueById(doc, "my_junji2");
        String majorSubtotal2 = getCreditValueById(doc, "my_junhap2");

        String totalCompleted = getCreditValueById(doc, "my_juntotal");
        String totalRequired = getCreditRequiredValueById(doc, "standard_juntotal");

        return MajorRequiredCreditsResponse.builder()
                .track1(MajorCreditDetail.builder()
                        .majorBasic(majorBasic1)
                        .majorRequired(majorRequired1)
                        .majorSubtotal(majorSubtotal1)
                        .build())
                .track2(MajorCreditDetail.builder()
                        .majorBasic(majorBasic2)
                        .majorRequired(majorRequired2)
                        .majorSubtotal(majorSubtotal2)
                        .build())
                .total(MajorCreditTotal.builder()
                        .completed(totalCompleted)
                        .required(totalRequired)
                        .build())
                .build();
    }

    private String getCreditValueById(Document doc, String id) {
        Element element = doc.selectFirst("#" + id);
        return (element != null) ? element.text().trim() : null;
    }

    private String getCreditRequiredValueById(Document doc, String id) {
        Element element = doc.selectFirst("#" + id);
        return (element != null) ? element.text().trim() : null;
    }

    private UserInfoResponse parseUserInfoHtml(String html) {
        Document doc = Jsoup.parse(html);
        Element userPanel = doc.selectFirst("div.user-panel");
        if (userPanel != null) {
            Element linkTag = userPanel.selectFirst("a.d-block");
            if (linkTag != null) {
                linkTag.select("br").after("\\n");
                List<String> allTexts = List.of(linkTag.text().split("\\\\n"))
                        .stream().map(String::trim).filter(s -> !s.isEmpty()).toList();

                if (!allTexts.isEmpty()) {
                    String name = allTexts.get(allTexts.size() - 1);
                    List<String> tracks = allTexts.subList(0, allTexts.size() - 1);
                    return new UserInfoResponse(name, tracks);
                }
            }
        }
        return new UserInfoResponse(null, new ArrayList<>());
    }

    /**
     * 성적 페이지에서 학년 정보를 파싱
     */
    private Integer parseGradeFromHtml(String html) {
        Document doc = Jsoup.parse(html);
        // 성적표 제목에서 학년만 추출
        Element strongElement = doc.selectFirst("strong.objHeading_h3");
        if (strongElement != null) {
            String text = strongElement.text();
            // 정규식으로 "숫자 학년" 패턴 찾기
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("(\\d+)\\s*학년");
            java.util.regex.Matcher matcher = pattern.matcher(text);
            if (matcher.find()) {
                return Integer.parseInt(matcher.group(1));
            } else {
                log.warn("학년 패턴을 찾을 수 없음");
            }
        } else {
            log.warn("strong.objHeading_h3 요소를 찾을 수 없음");
        }
        return null;
    }

    /**
     * 현재 날짜를 기준으로 학기 계산
     * 3월 2일부터 9월 1일 전까지는 1학기, 9월 1일부터 3월 2일 전까지는 2학기
     */
    private Semester calculateCurrentSemester() {
        LocalDate now = LocalDate.now();
        int month = now.getMonthValue();
        int day = now.getDayOfMonth();
        
        log.info("현재 날짜: {}월 {}일", month, day);
        
        // 3월 2일부터 9월 1일 전까지는 1학기
        if ((month == 3 && day >= 2) || (month > 3 && month < 9) || (month == 9 && day < 1)) {
            log.info("계산된 학기: 1학기");
            return Semester.FIRST;
        } else {
            log.info("계산된 학기: 2학기");
            return Semester.SECOND;
        }
    }

    private TotalGradeResponse parseGradeHtml(String html) throws Exception {
        Document doc = Jsoup.parse(html);

        Map<String, String> creditSummary = doc.select("#div_total .div_total_subdiv").stream()
                .map(div -> div.selectFirst("dl"))
                .filter(dl -> dl != null && dl.selectFirst("dt") != null && dl.selectFirst("dd") != null)
                .collect(Collectors.toMap(
                        dl -> dl.selectFirst("dt").text().strip(),
                        dl -> dl.selectFirst("dd").text().strip()
                ));

        List<SemesterGradeResponse> semesters = new ArrayList<>();
        Elements semesterCards = doc.select("div.card.divSbox");
        for (Element card : semesterCards) {
            Element headingElement = card.selectFirst(".objHeading_h3");
            if (headingElement == null) {
                continue;
            }
            String semesterName = headingElement.text().strip();

            Map<String, String> semesterSummary = card.select(".div_total.isu .div_sub_subdiv").stream()
                    .filter(item -> item.selectFirst(".card-header") != null && item.selectFirst(".card-body") != null)
                    .collect(Collectors.toMap(
                            item -> item.selectFirst(".card-header").text().strip(),
                            item -> item.selectFirst(".card-body").text().strip()
                    ));

            List<CourseGradeResponse> courses = new ArrayList<>();
            Elements rows = card.select("table.table_1 tbody tr");
            for (Element tr : rows) {
                Elements tds = tr.select("td");
                if (tds.size() >= 6) {
                    String classification = tds.get(0).text().strip();
                    String name = tds.get(1).text().strip();
                    String code = tds.get(2).text().strip();
                    String credits = tds.get(3).text().strip();
                    String grade = tds.get(4).text().strip();
                    String rawTrackStatus = tds.get(5).text().strip();
                    String trackStatus = parseTrackStatus(rawTrackStatus);

                    courses.add(new CourseGradeResponse(classification, name, code, credits, grade, trackStatus));
                } else if (tds.size() >= 5) {
                    String classification = tds.get(0).text().strip();
                    String name = tds.get(1).text().strip();
                    String code = "";
                    String credits = tds.get(2).text().strip();
                    String grade = tds.get(3).text().strip();
                    String rawTrackStatus = tds.get(4).text().strip();
                    String trackStatus = parseTrackStatus(rawTrackStatus);

                    courses.add(new CourseGradeResponse(classification, name, code, credits, grade, trackStatus));
                }
            }
            semesters.add(new SemesterGradeResponse(semesterName, semesterSummary, courses));
        }

        return new TotalGradeResponse(creditSummary, semesters);
    }

    /**
     * 트랙 상태 문자열을 파싱하여 간단한 트랙명만 반환
     */
    private String parseTrackStatus(String trackStatus) {
        if (trackStatus == null || trackStatus.trim().isEmpty()) {
            return "";
        }

        if (trackStatus.startsWith("현재 : 제1트랙")) {
            return "제1트랙";
        } else if (trackStatus.startsWith("현재 : 제2트랙")) {
            return "제2트랙";
        } else if (trackStatus.contains("선필교") || trackStatus.contains("교필") || trackStatus.contains("일선")) {
            return "";
        } else {
            return "";
        }
    }

    /**
     * 현재 수강 중인 과목들을 시간표에서 크롤링하여 과목명 리스트를 반환
     */
    private List<TimetableEventDto> fetchTimetableEvents(RestTemplate restTemplate, String studentId) throws Exception {
        String timetableDataUrl = HANSUNG_INFO_URL + "/jsp_21/student/kyomu/dae_sigan_main_data.jsp";

        HttpHeaders timetableHeaders = new HttpHeaders();
        timetableHeaders.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        timetableHeaders.add(HttpHeaders.REFERER, HANSUNG_INFO_URL + "/jsp_21/student/kyomu/dae_h_siganpyo.jsp");

        MultiValueMap<String, String> timetableBody = new LinkedMultiValueMap<>();
        timetableBody.add("as_hakbun", studentId);

        HttpEntity<MultiValueMap<String, String>> timetableRequest = new HttpEntity<>(timetableBody, timetableHeaders);

        ResponseEntity<byte[]> response = restTemplate.postForEntity(timetableDataUrl, timetableRequest, byte[].class);
        byte[] body = response.getBody();
        if (readPortalHtml(body).stripLeading().startsWith("<")) {
            throw new IllegalStateException("종합정보시스템이 시간표 대신 HTML을 반환했습니다.");
        }

        MediaType contentType = response.getHeaders().getContentType();
        Charset responseCharset = contentType != null ? contentType.getCharset() : null;
        Charset charset = responseCharset != null ? responseCharset : StandardCharsets.UTF_8;
        return objectMapper.readValue(new String(body, charset), new TypeReference<>() {});
    }


    /**
     * JSON 응답에서 시간표 이벤트를 파싱하여 TimetableDetailDto로 변환
     */
    private TimetableDetailDto parseTimetableEventFromJson(TimetableEventDto event) {
        if (event.title() == null || event.title().trim().isEmpty()) {
            return new TimetableDetailDto(
                    "",
                    "",
                    "",
                    "",
                    "",
                    ""
            );
        }

        String[] parts = event.title().split("\n");

        String courseName = "";
        String professorName = "";
        String classroom = "";

        if (parts.length >= 1) {
            courseName = parts[0].trim().replaceAll("\\([^)]*\\)", "").trim();
        }

        if (parts.length >= 2) {
            professorName = parts[1].trim();
        }

        if (parts.length >= 3) {
            classroom = parts[2].trim();
        }

        // 날짜에서 요일 계산 및 시간 형식 변경
        String day = extractDayFromDateTime(event.start());
        String startTime = extractTimeFromDateTime(event.start());
        String endTime = extractTimeFromDateTime(event.end());

        return new TimetableDetailDto(
                courseName,
                professorName,
                classroom,
                day,
                startTime,
                endTime
        );
    }

    private String extractCourseName(String title) {
        if (title == null || title.trim().isEmpty()) {
            return "";
        }

        String[] parts = title.split("\n");
        if (parts.length > 0) {
            String courseName = parts[0].trim();
            return courseName.replaceAll("\\([^)]*\\)", "").trim();
        }

        return title.trim();
    }
    
    /**
     * 날짜시간 문자열에서 요일을 추출합니다.
     * 예: "2025-09-18T10:30:00" -> "목"
     */
    private String extractDayFromDateTime(String dateTime) {
        if (dateTime == null || dateTime.trim().isEmpty()) {
            return "";
        }
        
        try {
            // "2025-09-18T10:30:00" 형태에서 날짜 부분만 추출
            String datePart = dateTime.split("T")[0];
            LocalDate date = LocalDate.parse(datePart);
            
            // 요일을 한글로 변환
            return switch (date.getDayOfWeek()) {
                case MONDAY -> "월";
                case TUESDAY -> "화";
                case WEDNESDAY -> "수";
                case THURSDAY -> "목";
                case FRIDAY -> "금";
                case SATURDAY -> "토";
                case SUNDAY -> "일";
            };
        } catch (Exception e) {
            log.warn("날짜 파싱 실패");
            return "";
        }
    }
    
    /**
     * 날짜시간 문자열에서 시간만 추출합니다.
     * 예: "2025-09-18T10:30:00" -> "10:30:00"
     */
    private String extractTimeFromDateTime(String dateTime) {
        if (dateTime == null || dateTime.trim().isEmpty()) {
            return "";
        }
        
        try {
            // "2025-09-18T10:30:00" 형태에서 시간 부분만 추출
            if (dateTime.contains("T")) {
                return dateTime.split("T")[1];
            }
            return dateTime;
        } catch (Exception e) {
            log.warn("시간 파싱 실패");
            return "";
        }
    }
}
