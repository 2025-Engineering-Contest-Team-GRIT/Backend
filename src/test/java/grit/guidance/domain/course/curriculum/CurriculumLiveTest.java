package grit.guidance.domain.course.curriculum;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.user.service.HansungPortalClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.EmbeddedDatabaseConnection;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** 실제 계정은 명시적으로 활성화할 때만 사용한다. 저장 검증은 임시 H2에서만 수행한다. */
@EnabledIfEnvironmentVariable(named = "RUN_CURRICULUM_LIVE_TEST", matches = "true")
@ActiveProfiles("test")
@DataJpaTest(showSql = false, properties = {"spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY, connection = EmbeddedDatabaseConnection.H2)
@Import(CurriculumStore.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CurriculumLiveTest {
    @Autowired CurriculumStore store;

    @Test void englishDepartment2018() throws Exception {
        var json = new ObjectMapper();
        var factory = new CurriculumPortalFactory(new CurriculumSettings(), json, new HansungPortalClient());
        try (var portal = factory.open()) {
            var terms = portal.terms();
            assertThat(terms).extracting(CurriculumPortal.Option::code).contains("20181");
            var groups = portal.majors("20181");
            assertThat(groups).extracting(CurriculumPortal.Option::code).contains("A040");
            var rows = portal.courses("20181","A040");
            assertThat(rows).anyMatch(r -> r.code().equals("ENG0084") && !r.profile());
            assertThat(rows).anyMatch(r -> r.code().equals("P010008") && r.profile());
            var key = rows.stream().filter(r -> r.code().equals("P010008")).findFirst().orElseThrow().profileKey();
            store.saveCourses(terms.stream().filter(t -> t.code().equals("20181")).findFirst().orElseThrow(),
                    groups.stream().filter(g -> g.code().equals("A040")).findFirst().orElseThrow(), rows);
            var saved = store.courses("20181", "A040", null);
            assertThat(saved.size()).isEqualTo(rows.size());
            assertThat(saved.stream().anyMatch(r -> r.getCourseCode().equals("P010008")
                    && r.getCourseName().equals("English Conversation & Composition"))).isTrue();
            store.saveProfile("20181", "P010008", key, portal.profile(key));
            var profile = json.readTree(store.profile("20181", "P010008").orElseThrow());
            assertThat(profile.path("sections").size()).isGreaterThanOrEqualTo(4);
            assertThat(profile.path("fields").has("학습목표")).isTrue();
            assertThat(profile.path("fields").has("국문 교과목 개요")).isTrue();
            System.out.printf("20181/A040: groups=%d rows=%d profile_sections=%d%n",
                    groups.size(), saved.size(), profile.path("sections").size());
            store.saveProfile("20262", "V020004", "202602V020004", portal.profile("202602V020004"));
            var modern = json.readTree(store.profile("20262", "V020004").orElseThrow());
            assertThat(modern.path("assessments").size()).isPositive();
            assertThat(modern.path("assessments").findValues("purpose")).isNotEmpty();
            System.out.printf("assessment_sections=%d terms=%d%n", modern.path("assessments").size(),
                    terms.stream().filter(t -> t.code().compareTo("20181") >= 0).count());
        }
    }
}
