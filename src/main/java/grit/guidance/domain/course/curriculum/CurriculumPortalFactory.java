package grit.guidance.domain.course.curriculum;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.user.service.HansungPortalClient;
import grit.guidance.global.http.HansungRequestPacer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class CurriculumPortalFactory implements CurriculumPortal.Factory {
    private final CurriculumSettings settings;
    private final ObjectMapper mapper;
    private final HansungPortalClient client;
    private final HansungRequestPacer pacer = new HansungRequestPacer();

    @Override
    public CurriculumPortal open() {
        return CurriculumHttpPortal.connect(client, mapper, pacer, "https://info.hansung.ac.kr",
                settings.account(), settings.password());
    }
}
