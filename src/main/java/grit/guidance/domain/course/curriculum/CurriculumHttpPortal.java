package grit.guidance.domain.course.curriculum;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.user.service.HansungPortalClient;
import grit.guidance.global.http.HansungRequestPacer;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.springframework.http.*;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.*;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** 로그인부터 로그아웃까지 한 작업 전용 쿠키 저장소만 사용한다. */
@Slf4j
final class CurriculumHttpPortal implements CurriculumPortal {
    private static final String BASE = "/jsp_21/student/kyomu/";
    private static final String PAGE = BASE + "kyoyukgwajung_aui.jsp";
    private static final String DATA = BASE + "kyoyukgwajung_data_aui.jsp";
    private static final String PROFILE = "/jsp/profile/ClassProfileController.jsp?type=classProfileViewYPopup";
    private static final String ASSESSMENT = "/jsp/profile/classProfileViewPopup_2020_data.jsp";

    private final String host;
    private final ObjectMapper mapper;
    private final HansungRequestPacer pacer;
    private final HttpComponentsClientHttpRequestFactory factory;
    private final RestTemplate http;
    private boolean loggedIn;

    private CurriculumHttpPortal(HansungPortalClient client, ObjectMapper mapper, HansungRequestPacer pacer,
                                 String host) {
        this.host = host;
        this.mapper = mapper;
        this.pacer = pacer;
        factory = client.createRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(30));
        http = new RestTemplate(factory);
    }

    static CurriculumHttpPortal connect(HansungPortalClient client, ObjectMapper mapper, HansungRequestPacer pacer,
                                        String host, String account, String password) {
        var session = new CurriculumHttpPortal(client, mapper, pacer, host);
        try {
            session.login(account, password);
            return session;
        } catch (RuntimeException e) {
            session.close();
            throw e;
        }
    }

    private void login(String account, String password) {
        var response = request("/servlet/s_gong.gong_login_ssl", null, Map.of("id", account, "passwd", password));
        loggedIn = response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE).stream()
                .anyMatch(v -> v.matches("(?i)^ssotoken=[^;\\s]+.*"));
        decode(response);
        if (!loggedIn) throw new Failure("LOGIN_FAILED");
        var page = Jsoup.parse(read(PAGE, null, null));
        if (page.selectFirst("#yearhakgi") == null || page.selectFirst("#jungong") == null) {
            throw new Failure("CURRICULUM_PAGE_MISSING");
        }
    }

    @Override public List<Option> terms() {
        return options(DATA + "?gubun=yearhakgilist", Map.of());
    }

    @Override public List<Option> majors(String term) {
        return options(DATA + "?gubun=jungonglist", Map.of("syearhakgi", term));
    }

    private List<Option> options(String path, Map<String, String> form) {
        var root = xml(read(path, PAGE, form), "root");
        var result = new ArrayList<Option>();
        for (Element item : root.select("item")) {
            String code = value(item, "tcd");
            if ("NOSELECT".equals(code)) continue;
            if (!code.matches("[a-zA-Z0-9_-]{1,40}")) throw new Failure("INVALID_OPTION");
            result.add(new Option(code, value(item, "tnm")));
        }
        return result;
    }

    @Override public List<Row> courses(String term, String major) {
        var request = Map.of("gubun", "history", "syearhakgi", term, "sjungong", major);
        var root = xml(read(DATA, PAGE, request), "rows");
        var rows = new ArrayList<Row>();
        for (var row : root.select("row")) {
            String code = value(row, "kwamokcode");
            String name = value(row, "kwamokname");
            if (code.isBlank() || code.length() > 40 || name.isBlank() || row.selectFirst("profile") == null) {
                throw new Failure("COURSE_ROW_INVALID");
            }
            String key = value(row, "profile");
            if ("x".equalsIgnoreCase(key) || key.isBlank()) key = null;
            if (key != null && (!key.matches("[0-9]{6}[A-Za-z0-9_-]{1,40}") || !key.substring(6).equals(code))) {
                throw new Failure("COURSE_PROFILE_KEY_INVALID");
            }
            rows.add(new Row(code, name, key, value(row, "haknean"), value(row, "isugubun"),
                    value(row, "hakjum"), value(row, "kyokwagubun"), value(row, "sisu1"),
                    value(row, "sisu2"), value(row, "kyojik"), value(row, "capston"), value(row, "operate")));
        }
        return rows;
    }

    @Override public String profile(String key) {
        // 조회 버튼의 실제 키는 적용학기 여섯 자리와 과목코드를 이어 붙인 값이다.
        if (!key.matches("[0-9]{6}[A-Za-z0-9_-]{1,40}")) throw new Failure("PROFILE_KEY_INVALID");
        String code = key.substring(6);
        String path = PROFILE + "&cmifClassCode=" + code + "&hakneandoHakgi=" + key.substring(0, 6);
        String html = read(path, PAGE, null);
        return ProfileParser.parse(mapper, html, code, seq -> assessments(path, seq));
    }

    private Map<String, List<Map<String, String>>> assessments(String referrer, String seq) {
        var result = new LinkedHashMap<String, List<Map<String, String>>>();
        var sections = xml(read(ASSESSMENT, referrer, Map.of("type", "get_bunban", "seq", seq)), "list");
        for (var item : sections.select("listset")) {
            String section = value(item, "bunban");
            if (section.isBlank()) throw new Failure("PROFILE_SECTION_INVALID");
            if (result.containsKey(section)) continue;
            var form = Map.of("type", "select", "seq", seq, "bunban", section, "myname", "aui");
            var rows = xml(read(ASSESSMENT, referrer, form), "rows");
            var data = new ArrayList<Map<String, String>>();
            for (var row : rows.select("row")) {
                var values = new LinkedHashMap<String, String>();
                for (var field : List.of("group","hakneando","hakgi","bunban","purpose","method","bigo")) {
                    values.put(field, value(row, field));
                }
                data.add(values);
            }
            result.put(section, data);
        }
        return result;
    }

    private static String value(Element element, String name) {
        return element.select(name).text().strip();
    }

    private static Element xml(String body, String tag) {
        var doc = Jsoup.parse(body, "", Parser.xmlParser());
        Element root = doc.firstElementChild();
        if (root == null || !root.tagName().equals(tag)
                || !(body.endsWith("</" + tag + ">") || body.matches("(?s).*<" + tag + "\\s*/>"))) {
            throw new Failure("PORTAL_XML_INVALID");
        }
        return root;
    }

    private String read(String path, String referrer, Map<String, String> form) {
        ResponseEntity<byte[]> response;
        try {
            response = request(path, referrer, form);
        } catch (Failure e) {
            // 조회 요청에만 일시적인 통신 오류 한 번을 재시도한다. 로그인이나 접근 차단은 제외한다.
            if (!Set.of("PORTAL_IO_ERROR", "PORTAL_HTTP_502", "PORTAL_HTTP_503", "PORTAL_HTTP_504")
                    .contains(e.getMessage()) || Thread.currentThread().isInterrupted()) throw e;
            response = request(path, referrer, form);
        }
        String body = decode(response);
        boolean loginPage = !body.contains("<rows") && !body.contains("<root")
                && !body.contains("교과목 Profile") && !body.contains("yearhakgi")
                && (body.contains("로그인 후")
                || body.contains("로그인해") || body.contains("로그인 하")
                || body.contains("세션이 만료") || body.contains("gong_login_ssl"));
        if (response.getStatusCode().is3xxRedirection() || loginPage) {
            throw new Expired();
        }
        if (body.isBlank()) throw new Failure("PORTAL_EMPTY");
        return body;
    }

    private ResponseEntity<byte[]> request(String path, String referrer, Map<String, String> form) {
        var headers = new HttpHeaders();
        if (referrer != null) headers.set(HttpHeaders.REFERER, host + referrer);
        var body = new LinkedMultiValueMap<String, String>();
        if (form != null) {
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            body.setAll(form);
        }
        var entity = new HttpEntity<>(form == null ? null : body, headers);
        try {
            return pacer.execute(() -> http.exchange(host + path, form == null ? HttpMethod.GET : HttpMethod.POST,
                    entity, byte[].class));
        } catch (HttpClientErrorException.Unauthorized e) {
            if (loggedIn) throw new Expired();
            throw new Failure("LOGIN_FAILED");
        } catch (HttpStatusCodeException e) {
            throw new Failure("PORTAL_HTTP_" + e.getStatusCode().value());
        } catch (IOException | RestClientException e) {
            throw new Failure("PORTAL_IO_ERROR");
        }
    }

    private static String decode(ResponseEntity<byte[]> response) {
        byte[] bytes = response.getBody();
        if (bytes == null) return "";
        String body = new String(bytes, StandardCharsets.UTF_8);
        if (body.contains("\uFFFD")) body = new String(bytes, Charset.forName("MS949"));
        if (body.contains("Request Rejected") || body.contains("보안 정책에 따라 차단")) {
            throw new Failure("PORTAL_BLOCKED");
        }
        // 일부 과거 프로파일의 NUL은 PostgreSQL JSON 연산에서 허용되지 않는다.
        return body.replace('\0', ' ').strip();
    }

    @Override public void close() {
        if (loggedIn) {
            loggedIn = false;
            try { request("/servlet/s_gong.gong_logout", "/index.jsp", null); }
            catch (RuntimeException e) { log.warn("교육과정 로그아웃 실패"); }
        }
        try { factory.destroy(); }
        catch (Exception e) { log.warn("교육과정 연결 종료 실패"); }
    }
}
