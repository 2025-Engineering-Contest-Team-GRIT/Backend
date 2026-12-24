package grit.guidance.domain.user.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.cdimascio.dotenv.Dotenv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 본인 HS포털 연동만 검증한다. 종정시 가사정 대상 여부와 앱 DB에 의존하지 않는다. */
@EnabledIfEnvironmentVariable(named = "RUN_HS_POINTS_LIVE_TEST", matches = "true")
class HsPortalPointsLiveTest {
    @Test void readsGraduationPointsWithoutAssessment() {
        var env = Dotenv.load();
        var service = new HsPortalPoints(new ObjectMapper(), new HansungPortalClient());
        var result = service.fetch(env.get("HANSUNG_ID"), env.get("HANSUNG_PW"));
        assertTrue("OK".equals(result.state()) && result.value() != null && result.value() >= 0,
                "HS포털 졸업 인정 비교과 포인트 확인 실패 (" + result.state() + ")");
    }
}
