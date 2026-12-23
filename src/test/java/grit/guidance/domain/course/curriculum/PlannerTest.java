package grit.guidance.domain.course.curriculum;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.course.entity.Course;
import grit.guidance.domain.course.entity.Semester;
import grit.guidance.domain.roadmap.planner.PlannerApi;
import grit.guidance.domain.roadmap.planner.PlannerAcademicStore;
import grit.guidance.domain.user.dto.*;
import grit.guidance.domain.roadmap.planner.PlannerCatalog;
import grit.guidance.domain.user.entity.*;
import grit.guidance.domain.user.repository.*;
import grit.guidance.global.jwt.JwtService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static grit.guidance.domain.course.curriculum.CurriculumPortal.*;
import static grit.guidance.domain.roadmap.planner.PlannerApi.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@DataJpaTest(showSql = false, properties = {"spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@Import(CurriculumStore.class)
class PlannerTest {
    @Autowired UsersRepository users;
    @Autowired EntityManager em;
    @Autowired CurriculumStore store;
    final ObjectMapper mapper = new ObjectMapper();
    final CompletedCourseRepository completed = mock(CompletedCourseRepository.class);
    final String url = "/api/roadmap/planner";
    MockMvc api;

    @BeforeEach
    void setup() {
        JwtService jwt = mock(JwtService.class);
        for (String id : List.of("alpha", "beta")) {
            users.saveAndFlush(Users.builder().studentId(id).build());
            when(jwt.getStudentIdFromToken(id)).thenReturn(id);
        }
        api = MockMvcBuilders.standaloneSetup(new PlannerApi(users, mock(UserTrackRepository.class),
                completed, mock(EnrolledCourseRepository.class), jwt, em, mapper,
                new PlannerCatalog(store, mapper), new PlannerAcademicStore(em, mapper))).build();
    }

    private String body(Entry... items) throws Exception {
        return mapper.writeValueAsString(new Update(0, new Plan("2026","V021","V022",
                "분석", "계획", 18, List.of(items))));
    }

    @Test
    void privateVersionedPlan() throws Exception {
        api.perform(get(url)).andExpect(status().isUnauthorized());
        api.perform(get(url+"/catalog").header("Authorization","Bearer expired"))
                .andExpect(status().isUnauthorized());
        Entry item = new Entry("course","A1","과목",1,3,true);
        api.perform(put(url).contentType("application/json").content(body(item)))
                .andExpect(status().isUnauthorized());
        api.perform(put(url).header("Authorization","Bearer alpha").contentType("application/json")
                .content(body(item))).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        em.flush();
        em.clear();
        api.perform(get(url).header("Authorization","Bearer alpha"))
                .andExpect(jsonPath("$.plan.items[0].key").value("A1"))
                .andExpect(jsonPath("$.earned").value(0));
        api.perform(get(url).header("Authorization","Bearer beta"))
                .andExpect(jsonPath("$.version").value(0)).andExpect(jsonPath("$.plan").doesNotExist());
        api.perform(put(url).header("Authorization","Bearer alpha").contentType("application/json")
                .content(body(item))).andExpect(status().isConflict());
    }

    @Test
    void rejectsDuplicateOrInvalidSemester() throws Exception {
        Entry item = new Entry("course","A1","과목",1,3,true);
        for (String invalid : List.of(body(item,item), body(new Entry("policy","P","제도",9,0,false)))) {
            api.perform(put(url).header("Authorization","Bearer alpha")
                    .contentType("application/json").content(invalid)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void excludesFailuresAndLabelsSeason() throws Exception {
        var records = List.of(CompletedGrade.FAIL, CompletedGrade.F, CompletedGrade.PASS).stream()
                .map(g -> CompletedCourse.builder().completedGrade(g).gradeLevel(2).completedSemester(Semester.SUMMER)
                        .course(Course.builder().courseCode(g.name()).courseName("과목").credits(3).build()).build()).toList();
        when(completed.findByUsersStudentId("alpha")).thenReturn(records);
        api.perform(get(url).header("Authorization","Bearer alpha")).andExpect(status().isOk())
                .andExpect(jsonPath("$.history.length()").value(1))
                .andExpect(jsonPath("$.history[0].code").value("PASS"))
                .andExpect(jsonPath("$.history[0].semester").value("SUMMER"));
    }

    @Test
    void preservesUnknownTrackAndCourseWithoutCopyingGrades() throws Exception {
        var student = users.findByStudentId("alpha").orElseThrow();
        var past = new SemesterGradeResponse("2024 학년도 1 학기", java.util.Map.of(), List.of(
                new CourseGradeResponse("전선","기초","NONCS","3.0","A+",""),
                new CourseGradeResponse("전선","재수강","FAIL","3","F","")));
        var next = new SemesterGradeResponse("2026년 하계", java.util.Map.of(), List.of(
                new CourseGradeResponse("전선","실습","OTHER","2","P","")));
        var data = new HansungDataResponse(new UserInfoResponse("이름",List.of("역사문화큐레이션트랙")),
                new TotalGradeResponse(java.util.Map.of(),List.of(next,past)),null,List.of("수강과목"),
                null,1,Semester.FIRST,null);
        var sync = new PlannerAcademicStore(em, mapper);
        sync.refresh(student,data);
        em.flush();
        em.clear();
        api.perform(get(url).header("Authorization","Bearer alpha"))
                .andExpect(jsonPath("$.history.length()").value(3))
                .andExpect(jsonPath("$.history[0].slot").value(3))
                .andExpect(jsonPath("$.history[0].semester").value("SUMMER"))
                .andExpect(jsonPath("$.history[1].code").value("NONCS"))
                .andExpect(jsonPath("$.history[1].credits").value(3))
                .andExpect(jsonPath("$.history[1].grade").doesNotExist())
                .andExpect(jsonPath("$.history[2].state").value("taking"))
                .andExpect(jsonPath("$.tracks[0]").value("역사문화큐레이션트랙"));
        api.perform(get(url).header("Authorization","Bearer beta"))
                .andExpect(jsonPath("$.history.length()").value(0));
    }

    @Test
    void catalogUsesActualTermAndPreservesRecognition() throws Exception {
        Option term = new Option("20311","2031-1");
        store.saveCourses(term, new Option("A001","[A001] 전공1"),List.of(
                new Row("S","공통",null,"2","전선","2","이론","2","","","","운영")));
        store.saveCourses(term, new Option("B001","[B001] 전공2"),List.of(
                new Row("S","공통",null,"3","전필","3","이론","3","","","","운영")));
        em.flush();
        em.clear();
        api.perform(get(url+"/catalog").header("Authorization","Bearer alpha"))
                .andExpect(jsonPath("$.year").value("2031")).andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].credits").value(2))
                .andExpect(jsonPath("$.rows[1].label").value("전공2"))
                .andExpect(jsonPath("$.rows[1].category").value("전필"));
        api.perform(get(url+"/catalog").param("year","../").header("Authorization","Bearer alpha"))
                .andExpect(status().isBadRequest());
    }
}
