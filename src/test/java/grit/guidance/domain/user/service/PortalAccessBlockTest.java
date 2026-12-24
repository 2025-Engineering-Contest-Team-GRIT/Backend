package grit.guidance.domain.user.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.user.controller.CrawlingController;
import grit.guidance.domain.user.dto.ErrorResponse;
import grit.guidance.domain.user.dto.LoginRequest;
import grit.guidance.domain.user.repository.UserTrackRepository;
import grit.guidance.domain.user.repository.UsersRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class PortalAccessBlockTest {

    private static final String PORTAL = "https://info.hansung.ac.kr";
    private static final String TIMETABLE = PORTAL + "/jsp_21/student/kyomu/dae_sigan_main_data.jsp";
    private static final String PROFILE = PORTAL + "/jsp_21/index.jsp";
    private static final byte[] BLOCK_PAGE = "<h2>보안 정책에 따라 차단되었습니다</h2>"
            .getBytes(StandardCharsets.UTF_8);

    private final HansungPortalClient portalClient = mock(HansungPortalClient.class);
    private final UsersCrawlingService crawler = new UsersCrawlingService(new ObjectMapper(), portalClient, mock(HsPortalPoints.class));
    private MockRestServiceServer portal;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        portal = MockRestServiceServer.bindTo(restTemplate).build();
        when(portalClient.createRestTemplate()).thenReturn(restTemplate);
    }

    @Test
    void returnsServiceUnavailableForBlockPageWithoutSavingData() {
        expectLogin();
        portal.expect(requestTo(PROFILE)).andRespond(withSuccess("<html></html>", MediaType.TEXT_HTML));
        portal.expect(requestTo(PORTAL + "/jsp_21/student/grade/total_grade.jsp"))
                .andRespond(withSuccess("<html></html>", MediaType.TEXT_HTML));
        portal.expect(requestTo(TIMETABLE)).andRespond(withSuccess(BLOCK_PAGE, MediaType.TEXT_HTML));
        expectLogout();

        LoginService loginService = mock(LoginService.class);
        CrawlingController controller = new CrawlingController(crawler, loginService,
                mock(UserTrackRepository.class), mock(UsersRepository.class));

        var response = controller.crawlUserData(new LoginRequest("test-student", "test-password"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        var error = assertInstanceOf(ErrorResponse.class, response.getBody());
        assertTrue(error.message().contains("보안 정책"));
        verifyNoInteractions(loginService);
        portal.verify();
    }

    @Test
    void stopsBeforeRequestingGradesWhenProfileReturnsForbidden() {
        expectLogin();
        portal.expect(requestTo(PROFILE)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        expectLogout();

        assertThrows(PortalAccessBlockedException.class,
                () -> crawler.fetchHansungData("test-student", "test-password"));
        portal.verify();
    }

    private void expectLogin() {
        portal.expect(requestTo(PORTAL + "/servlet/s_gong.gong_login_ssl"))
                .andRespond(withSuccess().header(HttpHeaders.SET_COOKIE, "ssotoken=test-session"));
    }

    private void expectLogout() {
        portal.expect(requestTo(PORTAL + "/servlet/s_gong.gong_logout")).andRespond(withSuccess());
    }
}
