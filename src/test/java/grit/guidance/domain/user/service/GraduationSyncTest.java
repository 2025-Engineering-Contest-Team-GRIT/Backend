package grit.guidance.domain.user.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.graduation.entity.CrawlingGraduation;
import grit.guidance.domain.graduation.repository.CrawlingGraduationRepository;
import grit.guidance.domain.user.dto.LoginRequest;
import grit.guidance.domain.user.entity.Users;
import grit.guidance.domain.user.repository.UsersRepository;
import grit.guidance.global.jwt.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.Charset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GraduationSyncTest {
    private static final String ROOT = "https://info.hansung.ac.kr";
    private static final String PANEL = "<div class='user-panel'><a class='d-block'>전공A<br>전공B<br>테스트</a></div>";
    private final RestTemplate client = new RestTemplate();
    private final MockRestServiceServer portal = MockRestServiceServer.bindTo(client).build();
    private final HansungPortalClient factory = mock(HansungPortalClient.class);
    private final HsPortalPoints hs = mock(HsPortalPoints.class);
    private final UsersCrawlingService crawler = new UsersCrawlingService(new ObjectMapper(), factory, hs);

    private ResponseCreator page(String html) {
        return withSuccess(html.getBytes(Charset.forName("EUC-KR")), MediaType.TEXT_HTML);
    }

    private void start() {
        when(factory.createRestTemplate()).thenReturn(client);
        portal.expect(requestTo(ROOT+"/servlet/s_gong.gong_login_ssl")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess().header(HttpHeaders.SET_COOKIE, "ssotoken=example"));
        portal.expect(requestTo(ROOT+"/jsp_21/index.jsp")).andRespond(page(PANEL));
    }

    private void graduation(ResponseCreator one,ResponseCreator two) {
        portal.expect(requestTo(ROOT+GraduationPortal.REQUIREMENTS)).andExpect(method(HttpMethod.GET)).andRespond(one);
        portal.expect(requestTo(ROOT+GraduationPortal.ASSESSMENT)).andExpect(method(HttpMethod.GET)).andRespond(two);
        portal.expect(requestTo(ROOT+"/servlet/s_gong.gong_logout")).andRespond(withSuccess());
    }

    @Test void normalLoginReusesSessionWithoutRecrawlingCourses() {
        start();
        when(hs.fetch("example","example")).thenReturn(new HsPortalPoints.Reading(0,"OK"));
        graduation(page(PANEL+GraduationPortalTest.REQUIRED),page(PANEL+GraduationPortalTest.REVIEW));
        var users = mock(UsersRepository.class);
        var credits = mock(CrawlingGraduationRepository.class);
        var conditions = mock(CrawlingConditionService.class);
        var student = Users.builder().studentId("example").build();
        var row = CrawlingGraduation.builder().users(student).totalCompletedCredits(120).build();
        when(users.findByStudentId("example")).thenReturn(Optional.of(student));
        when(credits.findByUsers(student)).thenReturn(Optional.of(row));
        when(conditions.shouldCrawl(student)).thenReturn(false);
        var service = new LoginService(users,null,null,null,null,null,null,credits,null,mock(JwtService.class),crawler,conditions);
        assertThat(service.login(new LoginRequest("example","example")).isNewUser()).isFalse();
        verify(credits).save(row);
        assertThat(row.getPortal().points()).isEqualTo(1010);
        assertThat(row.getPortal().hsPoints()).isZero();
        assertThat(row.getPortal().forTracks(java.util.List.of()).points()).isZero();
        verify(hs).fetch("example","example");
        assertThat(row.getPortal().first()).isEqualTo("PASS");
        assertThat(row.getTotalCompletedCredits()).isEqualTo(120);
        verify(factory,times(1)).createRestTemplate();
        portal.verify();
    }

    @Test void fullSyncHandlesUnavailableAssessmentIndependently() throws Exception {
        start();
        when(hs.fetch("example","example")).thenReturn(new HsPortalPoints.Reading(352,"OK"));
        portal.expect(requestTo(ROOT+"/jsp_21/student/grade/total_grade.jsp"))
                .andRespond(page(PANEL+"<div id='div_total'><div class='div_total_subdiv'><dl><dt>취득학점</dt><dd>89</dd></dl></div></div>"));
        portal.expect(requestTo(ROOT+"/jsp_21/student/kyomu/dae_sigan_main_data.jsp"))
                .andRespond(withSuccess("[]",MediaType.APPLICATION_JSON));
        graduation(page(PANEL+GraduationPortalTest.REQUIRED), withStatus(HttpStatus.FORBIDDEN));
        var result = crawler.fetchHansungData("example","example");
        assertThat(result.graduation().points()).isNull();
        assertThat(result.graduation().forTracks(java.util.List.of()).points()).isEqualTo(352);
        verify(hs).fetch("example","example");
        assertThat(result.graduation().first()).isEqualTo("PASS");
        assertThat(result.grades().creditSummary()).containsEntry("취득학점","89");
        portal.verify();
    }

    @Test void unavailableHsSessionKeepsTheUniversityAssessment() {
        start();
        graduation(page(PANEL+GraduationPortalTest.REQUIRED),page(PANEL+GraduationPortalTest.REVIEW));
        when(hs.fetch("example","example")).thenReturn(new HsPortalPoints.Reading(null,"DUPLICATED"));
        try (var session = crawler.signIn("example","example")) {
            var linked = session.graduation("example").forTracks(java.util.List.of("전공A","전공B"));
            assertThat(linked.points()).isEqualTo(1010);
            assertThat(linked.source()).isEqualTo("ASSESSMENT");
            assertThat(linked.hs()).isEqualTo("DUPLICATED");
            assertThat(linked.primary()).isEqualTo("PASS");
        }
        portal.verify();
    }

    @Test void rejectedAndUnrelatedPagesAreNotPersonalScores() {
        start();
        graduation(page("<form>로그인</form>"), page(PANEL.replace("테스트","다른계정")+GraduationPortalTest.REVIEW));
        try(var session = crawler.signIn("example","example")) {
            var result = session.graduation();
            assertThat(result.first()).isNull();
            assertThat(result.points()).isNull();
        }
        portal.verify();
    }

    @Test void invalidCredentialsNeverRequestPersonalPages() {
        when(factory.createRestTemplate()).thenReturn(client);
        portal.expect(requestTo(ROOT+"/servlet/s_gong.gong_login_ssl")).andRespond(withSuccess());
        assertThrows(IllegalArgumentException.class,()->crawler.signIn("example","example"));
        verifyNoInteractions(hs);
        portal.verify();
    }
}
