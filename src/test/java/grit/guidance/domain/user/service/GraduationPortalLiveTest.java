package grit.guidance.domain.user.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.graduation.entity.PortalGraduation;
import io.github.cdimascio.dotenv.Dotenv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

/** 졸업 가사정 조회 대상 계정에서만 명시적으로 실행. DB, 원문, 개인정보 출력 없이 조회 경로를 확인한다. */
@EnabledIfEnvironmentVariable(named = "RUN_GRADUATION_PORTAL_TEST", matches = "true")
class GraduationPortalLiveTest {
    @Test void readsMyAssessmentAndRequirements() {
        var env = Dotenv.load();
        var crawler = new UsersCrawlingService(new ObjectMapper(), new HansungPortalClient(),
                org.mockito.Mockito.mock(HsPortalPoints.class));
        PortalGraduation result;
        try (var session = crawler.signIn(env.get("HANSUNG_ID"),env.get("HANSUNG_PW"))) {
            result = session.graduation();
        } catch (RuntimeException ex) {
            fail("학교 조회 실패 (" + ex.getClass().getSimpleName() + ")");
            return;
        }
        assertNotNull(result, "본인 정보 확인");
        assertNotNull(result.points(), "가사정의 개인별 포인트 확인");
        assertNotNull(result.first(), "졸업요건의 전공별 결과 열 확인");
        if (result.secondName() != null) assertNotNull(result.second(), "2전공 결과 열 확인");
        assertNotNull(result.date(), "졸업 가사정 기준일 확인");
        System.out.println("개인별 포인트 및 전공 결과 열 확인, 사정일자 형식 인식 true");
    }
}
