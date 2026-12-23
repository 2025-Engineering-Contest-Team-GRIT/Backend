package grit.guidance.domain.course.curriculum;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import grit.guidance.domain.user.service.HansungPortalClient;
import grit.guidance.global.http.HansungRequestPacer;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static grit.guidance.domain.course.curriculum.CurriculumPortal.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CurriculumHttpPortalTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final HansungRequestPacer pacer = mock(HansungRequestPacer.class);
    private final AtomicInteger logouts = new AtomicInteger();
    private HttpServer server;
    private volatile String courseXml = """
            <rows><row><kwamokcode>ENG0084</kwamokcode><kwamokname>전공과 진로설계</kwamokname>
            <profile>x</profile><haknean>1</haknean></row>
            <row><kwamokcode>P010008</kwamokcode><kwamokname><![CDATA[English & Composition]]></kwamokname>
            <hakjum>3</hakjum><isugubun>전선</isugubun><sisu2>3</sisu2>
            <profile>201801P010008</profile></row></rows>""";

    @BeforeEach void start() throws IOException {
        doAnswer(i -> ((HansungRequestPacer.HttpCall<?>) i.getArgument(0)).execute()).when(pacer).execute(any());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::respond);
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    private CurriculumPortal open() {
        return CurriculumHttpPortal.connect(new HansungPortalClient(), mapper, pacer,
                "http://127.0.0.1:" + server.getAddress().getPort(), "fake-id", "fake-pw");
    }

    @Test void usesSessionAndCollectsEveryAssessmentSection() throws Exception {
        try (var portal = open()) {
            assertThat(portal.terms()).containsExactly(new Option("20181", "2018년 1학기"));
            assertThat(portal.majors("20181")).containsExactly(new Option("A040", "[A040] 영어영문학부"));
            var rows = portal.courses("20181","A040");
            assertThat(rows).hasSize(2);
            assertThat(rows.getFirst().profile()).isFalse();
            assertThat(rows.getLast().name()).isEqualTo("English & Composition");
            assertThat(rows.getLast().category()).isEqualTo("전선");
            assertThat(rows.getLast().practice()).isEqualTo("3");
            var profile = mapper.readTree(portal.profile(rows.getLast().profileKey()));
            assertThat(profile.at("/fields/국문명").asText()).contains("P010008");
            assertThat(profile.at("/fields/영문명").asText()).isEqualTo("English Composition");
            assertThat(profile.at("/fields/학습목표").asText()).isEqualTo("말하기\n쓰기");
            assertThat(profile.at("/assessments/A/0/method").asText()).isEqualTo("발표");
            assertThat(profile.at("/assessments/B/0/method").asText()).isEqualTo("과제");
        }
        assertThat(logouts).hasValue(1);
    }

    @Test void rejectsBlockPagesExpiredSessionsAndBrokenResponses() {
        try (var portal = open()) {
            courseXml = "<html>로그인 후 이용하세요</html>";
            assertThatThrownBy(() -> portal.courses("20181", "A040")).isInstanceOf(Expired.class);
            courseXml = "<html>보안 정책에 따라 차단되었습니다</html>";
            assertThatThrownBy(() -> portal.courses("20181", "A040")).hasMessage("PORTAL_BLOCKED");
            courseXml = "<rows><row>";
            assertThatThrownBy(() -> portal.courses("20181", "A040")).hasMessage("PORTAL_XML_INVALID");
            courseXml = "<rows><row/>";
            assertThatThrownBy(() -> portal.courses("20181", "A040")).hasMessage("PORTAL_XML_INVALID");
            courseXml = "<rows><row><kwamokcode>AAA</kwamokcode><kwamokname>subject</kwamokname>"
                    + "<profile>201801BBB</profile></row></rows>";
            assertThatThrownBy(() -> portal.courses("20181", "A040")).hasMessage("COURSE_PROFILE_KEY_INVALID");
            courseXml = "<rows/>";
            assertThat(portal.courses("20181", "A040")).isEmpty();
            assertThatThrownBy(() -> portal.profile("201801P010008&other=1")).hasMessage("PROFILE_KEY_INVALID");
        }
        assertThat(logouts).hasValue(1);
    }

    private void respond(HttpExchange req) throws IOException {
        try (req) {
            String url = req.getRequestURI().toString();
            String form = new String(req.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (url.endsWith("gong_login_ssl") && form.contains("id=fake-id") && form.contains("passwd=fake-pw")) {
                req.getResponseHeaders().add("Set-Cookie", "ssotoken=mock; Path=/; HttpOnly");
                req.sendResponseHeaders(302, -1);
                return;
            }
            if (!"ssotoken=mock".equals(req.getRequestHeaders().getFirst("Cookie"))) {
                req.sendResponseHeaders(401, -1);
                return;
            }
            String response;
            if (url.endsWith("gong_logout")) {
                logouts.incrementAndGet();
                response = "ok";
            } else if (url.endsWith("kyoyukgwajung_aui.jsp")) {
                response = "<select id='yearhakgi'></select><select id='jungong'></select>";
            } else if (url.endsWith("gubun=yearhakgilist") && req.getRequestMethod().equals("POST")) {
                response = "<root><items><item><tcd>20181</tcd><tnm>2018년 1학기</tnm></item></items></root>";
            } else if (url.endsWith("gubun=jungonglist") && form.contains("syearhakgi=20181")) {
                response = "<root><items><item><tcd>A040</tcd><tnm>[A040] 영어영문학부</tnm></item></items></root>";
            } else if (url.endsWith("kyoyukgwajung_data_aui.jsp") && form.contains("gubun=history")
                    && form.contains("syearhakgi=20181") && form.contains("sjungong=A040")) {
                response = courseXml;
            } else if (url.endsWith("type=classProfileViewYPopup&cmifClassCode=P010008&hakneandoHakgi=201801")) {
                response = """
                        <h2>교과목 Profile 조회</h2><ul><li>학과(전공) 영어영문학부</li></ul>
                        <table><tr><th>국문명</th><td>[P010008] 영어</td></tr>
                        <tr><th>영문명</th><td>English\0Composition</td></tr></table>
                        <table><tr><th>1. 교과목 학습 목표</th></tr><tr><td>말하기<br>쓰기</td></tr></table>
                        <select id="st_bunban"></select><script>var args={"seq":'234',"type":'get_bunban'};</script>""";
            } else if (url.endsWith("classProfileViewPopup_2020_data.jsp") && form.contains("seq=234")
                    && form.contains("type=get_bunban")) {
                response = "<list><root><listset><bunban>A</bunban></listset><listset><bunban>B</bunban></listset></root></list>";
            } else if (form.contains("type=select") && form.contains("seq=234") && form.contains("myname=aui")) {
                response = "<rows><row><method>" + (form.contains("bunban=A") ? "발표" : "과제") + "</method></row></rows>";
            } else {
                req.sendResponseHeaders(400, -1);
                return;
            }
            byte[] bytes = response.getBytes(url.endsWith("jungonglist") ? Charset.forName("MS949") : StandardCharsets.UTF_8);
            req.sendResponseHeaders(200, bytes.length);
            req.getResponseBody().write(bytes);
        }
    }
}
