package grit.guidance.domain.course.curriculum;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.EmbeddedDatabaseConnection;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static grit.guidance.domain.course.curriculum.CurriculumPortal.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

/** 로컬 목록이 있으면 가장 최근 학기의 전공 전체를 H2에서 재생한다. 프로파일 본문은 모의 값이다. */
@EnabledIf("hasArchive")
@ActiveProfiles("test")
@DataJpaTest(showSql = false, properties = {"spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY, connection = EmbeddedDatabaseConnection.H2)
@Import(CurriculumStore.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CurriculumArchiveTest {
    private static final Path DIR = Path.of("..", ".hangil-import");
    @Autowired CurriculumStore store;

    static boolean hasArchive() {
        return Files.isRegularFile(DIR.resolve("terms.json"));
    }

    @Test void replayLatestTwice() throws Exception {
        var mapper = new ObjectMapper();
        var terms = List.of(mapper.readValue(DIR.resolve("terms.json").toFile(), Option[].class));
        var term = terms.stream().map(Option::code).filter(t -> t.matches("[0-9]{4}[1-4]"))
                .max(String::compareTo).orElseThrow();
        var majors = List.of(mapper.readValue(DIR.resolve(term + "-majors.json").toFile(), Option[].class));
        var portal = mock(CurriculumPortal.class);
        when(portal.terms()).thenReturn(terms);
        when(portal.majors(term)).thenReturn(majors);
        when(portal.profile(anyString())).thenReturn("{}");
        var codes = new HashSet<String>();
        var profiles = new HashMap<String, String>();
        int tracks = 0;
        for (var major : majors) {
            assertThat(major.code()).matches("[A-Za-z0-9_-]{1,40}");
            var path = DIR.resolve(term + "-" + major.code() + "-rows.json");
            var rows = List.of(mapper.readValue(path.toFile(), Row[].class));
            when(portal.courses(term,major.code())).thenReturn(rows);
            tracks += rows.size();
            for (var row : rows) {
                codes.add(row.code());
                if (row.profile()) profiles.put(row.code(),row.profileKey());
            }
        }
        var service = new CurriculumImportService(() -> portal, store);
        for (int pass = 1; pass <= 2; pass++) {
            assertThat(service.start(CurriculumImportService.Mode.LATEST, null, null, false)).isPresent();
            await().atMost(Duration.ofSeconds(90)).until(() ->
                    Set.of("COMPLETED","PARTIAL","FAILED").contains(service.status().state()));
            var result = service.status();
            assertThat(result.state()).isEqualTo("COMPLETED");
            assertThat(result.terms()).isOne();
            assertThat(result.savedMajors()).isEqualTo(majors.size());
            assertThat(result.newCourses()).isEqualTo(pass == 1 ? codes.size() : 0);
            assertThat(result.changedCourses()).isZero();
            assertThat(result.unconfirmedCourses()).isZero();
            assertThat(result.savedProfiles()).isEqualTo(pass == 1 ? profiles.size() : 0);
            assertThat(store.courseCodes(term)).isEqualTo(codes);
            assertThat(store.profileKeys(term)).isEqualTo(profiles);
            assertThat(store.courses(term,null,null).stream().mapToInt(c -> c.getTracks().size()).sum())
                    .isEqualTo(tracks);
            System.out.printf("term=%s pass=%d majors=%d courses=%d tracks=%d new=%d fetched=%d%n",
                    term, pass, result.savedMajors(), result.courses(), tracks, result.newCourses(), result.savedProfiles());
        }
        verify(portal, times(2)).majors(anyString());
        verify(portal, times(2 * majors.size())).courses(eq(term), anyString());
        verify(portal, times(profiles.size())).profile(anyString());
    }
}
