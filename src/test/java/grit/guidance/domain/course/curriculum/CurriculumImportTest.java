package grit.guidance.domain.course.curriculum;

import grit.guidance.domain.course.curriculum.CurriculumImportService.Mode;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static grit.guidance.domain.course.curriculum.CurriculumPortal.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@DataJpaTest(showSql = false, properties = {"spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@Import(CurriculumStore.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CurriculumImportTest {
    @Autowired CurriculumStore store;
    @Autowired EntityManagerFactory emf;
    private static final String URL = "/api/admin/courses/curriculum";
    private static final String KEY = "X-Curriculum-Key";

    private static Row row(String code, String kind, boolean profile) {
        return new Row(code, "이름 " + code, profile ? "ref" + code : null, "", kind, "3", "이론", "3", "", "", "", "운영");
    }

    private void finish(CurriculumImportService service, String state) {
        await().atMost(Duration.ofSeconds(8)).untilAsserted(() ->
                assertThat(service.status().state()).isEqualTo(state));
    }

    @Test void authRangeEveryMajorNoDuplicatesAndRefresh() throws Exception {
        var settings = mock(CurriculumSettings.class);
        when(settings.authorize("admin")).thenReturn(true);
        var portal = mock(CurriculumPortal.class);
        when(portal.terms()).thenReturn(List.of(new Option("20262","최근"), new Option("20172","이전"),
                new Option("20181","시작")));
        when(portal.majors("20181")).thenReturn(List.of(new Option("A040","영어영문학부")));
        when(portal.majors("20262")).thenReturn(List.of(new Option("T02B","미디어"),new Option("T02C","시각")));
        when(portal.courses("20181","A040")).thenReturn(List.of(row("ENG0084","전기",false),
                row("P010008","전선",true)));
        when(portal.courses("20262","T02B")).thenReturn(List.of(row("T02B020","전필",true)));
        when(portal.courses("20262","T02C")).thenReturn(List.of(row("T02B020","전선",true)));
        when(portal.profile("refP010008")).thenReturn("{\"name\":\"2018\"}");
        when(portal.profile("refT02B020")).thenReturn("{\"name\":\"2026\"}");
        var service = new CurriculumImportService(() -> portal, store);
        var mvc = MockMvcBuilders.standaloneSetup(new CurriculumController(settings,service,store)).build();
        mvc.perform(post(URL + "/import")).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/import").header(KEY,"admin").param("term","20172"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(URL + "/import").header(KEY,"admin")).andExpect(status().isAccepted());
        finish(service, "COMPLETED");
        assertThat(service.status().terms()).isEqualTo(2);
        assertThat(service.status().courses()).isEqualTo(3);
        assertThat(service.status().trackAssignments()).isEqualTo(4);
        assertThat(service.status().savedMajors()).isEqualTo(3);
        assertThat(service.status().savedProfiles()).isEqualTo(2);
        verify(portal, never()).majors("20172");
        verify(portal, never()).profile("refENG0084");
        verify(portal).profile("refT02B020");
        var semester = store.courses("20262", null, null);
        assertThat(semester).hasSize(1);
        assertThat(semester.getFirst().getTracks()).extracting(CurriculumTrack::getMajorCode, CurriculumTrack::getCategory)
                .containsExactly(tuple("T02B", "전필"), tuple("T02C", "전선"));
        mvc.perform(get(URL).header(KEY,"admin").param("term","20262").param("major","T02C"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].tracks.length()").value(2))
                .andExpect(jsonPath("$[0].tracks[0].category").value("전필"))
                .andExpect(jsonPath("$[0].tracks[1].category").value("전선"))
                .andExpect(jsonPath("$[0].tracks[0].course").doesNotExist());
        mvc.perform(get(URL).header(KEY,"admin").param("term","20262").param("code","T02B020"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].tracks.length()").value(2));
        assertThat(store.courses("20262","OTHER",null)).isEmpty();
        assertThat(store.courses("20262",null,"OTHER")).isEmpty();
        mvc.perform(get(URL + "/profile").header(KEY,"admin").param("term","20262")
                .param("code","T02B020")).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("2026"));

        service.start(Mode.ALL, null, null, false);
        finish(service, "COMPLETED");
        assertThat(service.status().cachedProfiles()).isEqualTo(2);
        assertThat(store.courses("20181", "A040", null)).hasSize(2);
        assertThat(store.courses("20262",null,null).getFirst().getTracks()).hasSize(2);
        verify(portal).profile("refT02B020");
        service.start(Mode.FILTERED, "20262", "T02B", true);
        finish(service, "COMPLETED");
        verify(portal, times(2)).profile("refT02B020");
    }

    @Test void latestReadsOnlyNewestTermAndReusesMatchingProfilesAcrossRuns() throws Exception {
        var settings = mock(CurriculumSettings.class);
        when(settings.authorize("admin")).thenReturn(true);
        var portal = mock(CurriculumPortal.class);
        var old = new Option("20271", "지난 학기");
        var latest = new Option("20272", "새 학기");
        var major = new Option("A", "전공");
        var shared = row("SHARED27", "전기", true);
        var incoming = row("NEW27", "전선", true);
        when(portal.terms()).thenReturn(List.of(old))
                .thenReturn(List.of(old, latest, new Option("전체", "전체"), old));
        when(portal.majors(old.code())).thenReturn(List.of(major));
        when(portal.majors(latest.code())).thenReturn(List.of(major, new Option("B","두 번째 전공")));
        when(portal.courses(old.code(), "A")).thenReturn(List.of(shared));
        when(portal.courses(latest.code(), "A")).thenReturn(List.of(shared, incoming));
        when(portal.courses(latest.code(), "B")).thenReturn(List.of(row("SHARED27", "전선", true)));
        when(portal.profile("refSHARED27")).thenReturn("{\"v\":1}");
        when(portal.profile("refNEW27")).thenReturn("{\"v\":2}");
        var service = new CurriculumImportService(() -> portal, store);
        var mvc = MockMvcBuilders.standaloneSetup(new CurriculumController(settings,service,store)).build();
        mvc.perform(post(URL + "/import/latest")).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/import/all")).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/import/latest").header(KEY,"admin").param("term", old.code()))
                .andExpect(status().isBadRequest());
        mvc.perform(post(URL + "/import/all").header(KEY,"admin")).andExpect(status().isAccepted());
        finish(service, "COMPLETED");
        clearInvocations(portal);
        mvc.perform(post(URL + "/import/latest").header(KEY,"admin"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.mode").value("LATEST"));
        finish(service, "COMPLETED");
        verify(portal, never()).majors(old.code());
        verify(portal, never()).courses(eq(old.code()), anyString());
        verify(portal, never()).profile("refSHARED27");
        verify(portal).profile("refNEW27");
        assertThat(service.status().terms()).isOne();
        assertThat(service.status().newCourses()).isEqualTo(2);
        assertThat(service.status().changedCourses()).isZero();
        assertThat(service.status().trackAssignments()).isEqualTo(3);
        assertThat(store.profile(latest.code(), shared.code())).contains("{\"v\":1}");
        assertThat(store.courses(latest.code(),null,shared.code()).getFirst().getTracks()).hasSize(2);
        assertThat(store.courses(old.code(),null,shared.code()).getFirst().getTracks()).hasSize(1);
    }

    @Test void latestUpdatesChangesPreservesMissingAndDoesNotWriteOnReplay() {
        var portal = mock(CurriculumPortal.class);
        when(portal.terms()).thenReturn(List.of(new Option("20281","새 학기"),
                new Option("20272","이전 학기"), new Option("20281","중복 표기")));
        when(portal.majors("20281")).thenReturn(List.of(new Option("S","전공")));
        var revised = new Row("REV","이름 REV","updatedREV","2","전필","2","실습","","2","","","운영");
        when(portal.courses("20281", "S"))
                .thenReturn(List.of(row("REV","전기",true), row("MISSING","전선",false)))
                .thenReturn(List.of(revised, row("INCOMING","전선",true)));
        when(portal.profile(anyString())).thenReturn("{}");
        var job = new CurriculumImportService(() -> portal, store);
        job.start(Mode.LATEST, null, null, false);
        finish(job,"COMPLETED");
        job.start(Mode.LATEST, null, null, false);
        finish(job,"COMPLETED");
        assertThat(job.status().newCourses()).isOne();
        assertThat(job.status().changedCourses()).isOne();
        assertThat(job.status().unconfirmedCourses()).isOne();
        assertThat(store.profileKeys("20281")).containsEntry("REV","updatedREV");
        assertThat(store.courses("20281",null,"MISSING")).hasSize(1);
        assertThat(store.courses("20281",null,"REV").getFirst().getTracks())
                .extracting(CurriculumTrack::getCategory, CurriculumTrack::getCredits)
                .containsExactly(tuple("전필","2"));

        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = stats.isStatisticsEnabled();
        try {
            stats.setStatisticsEnabled(true);
            stats.clear();
            job.start(Mode.LATEST, null, null, false);
            finish(job,"COMPLETED");
            assertThat(job.status().newCourses()).isZero();
            assertThat(job.status().changedCourses()).isZero();
            assertThat(job.status().cachedProfiles()).isEqualTo(2);
            assertThat(stats.getEntityInsertCount()).isZero();
            assertThat(stats.getEntityUpdateCount()).isZero();
            assertThat(stats.getEntityDeleteCount()).isZero();
        } finally {
            stats.setStatisticsEnabled(wasEnabled);
        }
        verify(portal, times(3)).majors("20281");
        verify(portal, never()).majors("20272");
        verify(portal).profile("refREV");
        verify(portal).profile("updatedREV");
        verify(portal).profile("refINCOMING");
    }

    @Test void emptyNewestTermDoesNotFallBackToPastTerms() {
        var portal = mock(CurriculumPortal.class);
        when(portal.terms()).thenReturn(List.of(new Option("20282","예정"), new Option("20281","기존")));
        when(portal.majors("20282")).thenReturn(List.of());
        var job = new CurriculumImportService(() -> portal, store);
        job.start(Mode.LATEST, null, null, false);
        finish(job,"FAILED");
        assertThat(job.status().errors()).containsExactly("20282 MAJOR_LIST_EMPTY");
        verify(portal, never()).majors("20281");
        verify(portal, never()).courses(anyString(), anyString());
    }

    @Test void conflictingTrackDoesNotOverwriteFirstCourseOrSavePartialRows() {
        var portal = mock(CurriculumPortal.class);
        when(portal.terms()).thenReturn(List.of(new Option("20291", "학기")));
        when(portal.majors("20291")).thenReturn(List.of(new Option("A","전공A"), new Option("B","전공B")));
        when(portal.courses("20291","A")).thenReturn(List.of(row("SAME","전기",false)));
        when(portal.courses("20291","B")).thenReturn(List.of(row("EXTRA","전필",false),
                new Row("SAME","충돌",null,"","전선","3","이론","3","","","","운영")));
        var job = new CurriculumImportService(() -> portal, store);
        job.start(Mode.LATEST, null, null, false);
        finish(job,"PARTIAL");
        assertThat(job.status().errors()).containsExactly("20291/B COURSE_NAME_CONFLICT");
        assertThat(store.courses("20291",null,null)).extracting(CurriculumCourse::getCourseName)
                .containsExactly("이름 SAME");
    }

    @Test void sessionExpirationAndFailedProfileCanBeResumed() {
        var expired = mock(CurriculumPortal.class);
        var portal = mock(CurriculumPortal.class);
        when(expired.terms()).thenThrow(new Expired());
        when(portal.terms()).thenReturn(List.of(new Option("20242","2024년 2학기")));
        when(portal.majors("20242")).thenReturn(List.of(new Option("X001","테스트")));
        when(portal.courses("20242","X001")).thenReturn(List.of(row("ABC","전선",true),row("DEF","전선",true)));
        when(portal.profile("refABC")).thenThrow(new Failure("PROFILE_MISMATCH")).thenReturn("{}");
        when(portal.profile("refDEF")).thenReturn("{}");
        Factory factory = mock(Factory.class);
        when(factory.open()).thenReturn(expired,portal);
        var job = new CurriculumImportService(factory, store);
        job.start(Mode.ALL, null, null, false);
        finish(job,"PARTIAL");
        verify(expired).close();
        assertThat(job.status().failures()).isOne();
        assertThat(store.profileKeys("20242").keySet()).containsExactly("DEF");
        job.start(Mode.ALL, null, null, false);
        finish(job,"COMPLETED");
        assertThat(store.profileKeys("20242").keySet()).containsExactlyInAnyOrder("ABC","DEF");
        verify(portal).profile("refDEF");
    }

    @Test void duplicateCodesWithinMajorAndNewProfileKeys() {
        var portal = mock(CurriculumPortal.class);
        when(portal.terms()).thenReturn(List.of(new Option("20251", "2025년 1학기")));
        when(portal.majors("20251")).thenReturn(List.of(new Option("X002", "테스트")));
        Row first = row("AAA", "전기", true);
        var duplicate = row("AAA", "전선", true);
        var revised = new Row("AAA", "이름 AAA", "newAAA", "", "전기", "3", "이론", "3", "", "", "", "운영");
        when(portal.courses("20251","X002")).thenReturn(List.of(first, duplicate))
                .thenReturn(List.of(revised, row("AAA", "전선", false)));
        when(portal.profile("refAAA")).thenReturn("{\"version\":1}");
        when(portal.profile("newAAA")).thenReturn("{\"version\":2}");
        var job = new CurriculumImportService(() -> portal, store);
        job.start(Mode.ALL, null, null, false);
        finish(job, "COMPLETED");
        job.start(Mode.ALL, null, null, false);
        finish(job, "COMPLETED");
        assertThat(store.courses("20251","X002",null)).singleElement().satisfies(subject -> {
            assertThat(subject.getTracks()).extracting(CurriculumTrack::getCategory)
                    .containsExactlyInAnyOrder("전기", "전선");
            assertThat(subject.isProfileAvailable()).isTrue();
        });
        assertThat(store.profile("20251","AAA")).contains("{\"version\":2}");
        verify(portal).profile("refAAA");
        verify(portal).profile("newAAA");
    }

    @Test void termAndCourseCodeAreTheKeyAndCreditsCanVaryByTrack() {
        var term = new Option("20252", "2025년 2학기");
        var next = new Option("20261", "2026년 1학기");
        var design = new Option("T021", "디자인");
        var media = new Option("T022", "미디어");
        var first = new Row("V070075", "디자인과 제조", null, "2", "전선", "2", "실습", "", "2", "", "", "운영");
        var second = new Row("V070075", "디자인과 제조", null, "3", "전필", "3", "실습", "", "3", "", "", "운영");
        assertThat(store.saveCourses(term, design, List.of(first, first)).assignments()).isOne();
        store.saveCourses(term, media, List.of(second));
        store.saveCourses(next, design, List.of(first));
        var subject = store.courses(term.code(), null, first.code()).getFirst();
        assertThat(subject.getTracks()).extracting(CurriculumTrack::getMajorCode, CurriculumTrack::getCredits,
                CurriculumTrack::getGrade, CurriculumTrack::getCategory)
                .containsExactly(tuple("T021", "2", "2", "전선"), tuple("T022", "3", "3", "전필"));
        assertThat(store.courses(next.code(), null, first.code()).getFirst().getId()).isNotEqualTo(subject.getId());
        store.saveCourses(term, design, List.of(second));
        assertThat(store.courses(term.code(), null, first.code()).getFirst().getTracks())
                .extracting(CurriculumTrack::getCategory).containsExactly("전필", "전필");
        assertThat(store.courses(next.code(), null, first.code()).getFirst().getTracks())
                .extracting(CurriculumTrack::getCategory).containsExactly("전선");
    }

    @Test void identicalProfileKeyIsReadOnceButCourseAndTrackBelongToEachTerm() {
        var portal = mock(CurriculumPortal.class);
        when(portal.terms()).thenReturn(List.of(new Option("20191", "1학기"), new Option("20192", "2학기")));
        when(portal.majors(anyString())).thenReturn(List.of(new Option("A050", "역사문화학부")));
        when(portal.courses("20191", "A050")).thenReturn(List.of(row("SHARED", "전지", true)));
        when(portal.courses("20192", "A050")).thenReturn(List.of(row("SHARED", "전선", true)));
        when(portal.profile("refSHARED")).thenReturn("{\"name\":\"shared\"}");
        var service = new CurriculumImportService(() -> portal, store);
        service.start(Mode.ALL, null, null, false);
        finish(service, "COMPLETED");
        assertThat(service.status().courses()).isEqualTo(2);
        assertThat(service.status().trackAssignments()).isEqualTo(2);
        verify(portal).profile("refSHARED");
        assertThat(store.profile("20191", "SHARED")).isPresent().isEqualTo(store.profile("20192", "SHARED"));
    }

    @Test void conflictAndCancellation() throws Exception {
        var latch = new CountDownLatch(1);
        var service = new CurriculumImportService(() -> {
            try { latch.await(4, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            throw new Failure("LOGIN_FAILED");
        }, store);
        assertThat(service.start(Mode.ALL, null, null, false)).isPresent();
        assertThat(service.start(Mode.LATEST, null, null, false)).isEmpty();
        service.cancel();
        latch.countDown();
        finish(service,"CANCELLED");
    }
}
