package grit.guidance.domain.user.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class HsPortalPointsTest {
    private static final String ROOT = "https://hsportal.hansung.ac.kr";
    private static final String PAGE = ROOT + "/ko/mypage/point";
    private static final String LOGIN = ROOT + "/ko/process/member/login";
    private static final String LOGOUT = ROOT + "/ko/process/member/logout";
    private static final String ENTRY = "<form id='iModuleErrorForm'><input name='email'><input name='password' type='password'></form>";
    private static final String ACCOUNT = """
            <main><h2>비교과 포인트 내역</h2><div class="mileage"><ul>
            <li><p class="point">999</p><span>총 적립 포인트</span></li>
            <li><p class="point"><b>1,035</b> P</p><span>졸업 인정&nbsp;비교과 포인트</span></li>
            <li><p class="point">15</p><span>이월 포인트</span></li>
            </ul></div></main>
            """;
    private final RestTemplate http = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();
    private final HsPortalPoints points = new HsPortalPoints(new ObjectMapper(), new HansungPortalClient());

    @Test void readsOnlyTheOfficialGraduationTotalAndDistinguishesZeroFromMissing() {
        assertThat(HsPortalPoints.parse(ACCOUNT)).isEqualTo(1035);
        assertThat(HsPortalPoints.parse(ACCOUNT.replace("<b>1,035</b> P","0"))).isZero();
        assertThat(HsPortalPoints.parse(ACCOUNT.replace("졸업 인정","학기 인정"))).isNull();
        assertThat(HsPortalPoints.parse(ACCOUNT + ACCOUNT)).isNull();
        assertThat(HsPortalPoints.parse(ENTRY + ACCOUNT)).isNull();
        for (String bad : new String[]{"", "1,00","-10","1.5","100/800","200 예정","999999999999"}) {
            assertThat(HsPortalPoints.parse(ACCOUNT.replace("<b>1,035</b> P",bad))).isNull();
        }
    }

    private void expectLogin(String response) {
        server.expect(requestTo(PAGE)).andExpect(method(HttpMethod.GET)).andRespond(withSuccess(ENTRY,MediaType.TEXT_HTML));
        server.expect(requestTo(LOGIN)).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("email=student&password=a%2Bb%26c"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }

    private void expectLogout() {
        server.expect(requestTo(LOGOUT)).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"success\":true}",MediaType.APPLICATION_JSON));
    }

    @Test void logsOutAfterReadingOnlyTheAccountPage() {
        expectLogin("{\"success\":true}");
        server.expect(requestTo(PAGE)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(ACCOUNT.getBytes(StandardCharsets.UTF_8),MediaType.TEXT_HTML));
        expectLogout();
        var result = points.query(http,"student","a+b&c");
        assertThat(result.value()).isEqualTo(1035);
        assertThat(result.state()).isEqualTo("OK");
        server.verify();
    }

    @Test void duplicateSessionNeverForcesLogoutOrRetries() {
        expectLogin("{\"success\":false,\"code\":\"DUPLICATED\"}");
        var result = points.query(http,"student","a+b&c");
        assertThat(result.value()).isNull();
        assertThat(result.state()).isEqualTo("DUPLICATED");
        server.verify();
    }

    @Test void serviceFailureStillLogsOutAndNeverConvertsToZero() {
        expectLogin("{\"success\":true}");
        server.expect(requestTo(PAGE)).andRespond(withServerError());
        expectLogout();
        var result = points.query(http,"student","a+b&c");
        assertThat(result.value()).isNull();
        assertThat(result.state()).isEqualTo("UNAVAILABLE");
        server.verify();
    }

    @Test void rejectedLoginDoesNotRequestPrivatePageOrRetry() {
        expectLogin("{\"success\":false}");
        assertThat(points.query(http,"student","a+b&c").state()).isEqualTo("UNAVAILABLE");
        server.verify();
    }

    @Test void expiredSessionCannotBeInterpretedAsPoints() {
        expectLogin("{\"success\":true}");
        server.expect(requestTo(PAGE)).andRespond(withSuccess(ENTRY, MediaType.TEXT_HTML));
        expectLogout();
        assertThat(points.query(http,"student","a+b&c").state()).isEqualTo("UNAVAILABLE");
        server.verify();
    }

    @Test void unexpectedEntryDoesNotReceiveCredentials() {
        server.expect(requestTo(PAGE)).andRespond(withSuccess("maintenance",MediaType.TEXT_HTML));
        assertThat(points.query(http,"student","a+b&c").value()).isNull();
        server.verify();
    }
}
