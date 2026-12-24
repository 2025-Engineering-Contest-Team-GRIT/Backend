package grit.guidance.domain.graduation.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.graduation.controller.GraduationController;
import grit.guidance.domain.graduation.entity.CrawlingGraduation;
import grit.guidance.domain.graduation.entity.PortalGraduation;
import grit.guidance.domain.user.dto.HansungDataResponse;
import grit.guidance.domain.user.dto.UserInfoResponse;
import grit.guidance.domain.user.dto.TotalGradeResponse;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import grit.guidance.domain.graduation.repository.CrawlingGraduationRepository;
import grit.guidance.domain.roadmap.planner.PlannerAcademicStore;
import grit.guidance.domain.user.entity.Users;
import grit.guidance.domain.user.repository.*;
import grit.guidance.global.jwt.JwtService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@DataJpaTest(showSql=false,properties={"spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
class GraduationApiTest {
    @Autowired UsersRepository users;
    @Autowired EntityManager em;
    @Autowired UserTrackRepository tracks;
    @Autowired GraduationRequirementRepository requirements;
    @Autowired CrawlingGraduationRepository credits;
    @Test void schoolDataIsOwnerScopedAndDoesNotReplaceSavedManualAnswers() throws Exception {
        var student = users.saveAndFlush(Users.builder().studentId("first-user").build());
        users.saveAndFlush(Users.builder().studentId("other-user").build());
        var mapper = new ObjectMapper();
        var academic = new PlannerAcademicStore(em, mapper);
        var service = new GraduationService(users,requirements,credits,tracks,academic,em,mapper);
        var jwt = mock(JwtService.class);
        when(jwt.getStudentIdFromToken("test-a")).thenReturn("first-user");
        when(jwt.getStudentIdFromToken("test-b")).thenReturn("other-user");
        var api = MockMvcBuilders.standaloneSetup(new GraduationController(service,jwt)).build();
        var snapshot = new PortalGraduation(0,"2026-10-28","A","PASS","B","PENDING",123L);
        var data = new HansungDataResponse(new UserInfoResponse("mock",List.of("A","B")),
                new TotalGradeResponse(Map.of("취득학점","102"),List.of()),null,List.of(),null,4,null,snapshot);
        var row = CrawlingGraduation.builder().users(student).build();
        row.sync(data);
        credits.save(row);
        academic.refresh(student,data);
        var answer = new GraduationRules.Input(2022,"NEW","DUAL",950,8,3,false,null,true,true);
        service.update("first-user", new GraduationService.Update(0,answer));
        em.flush();
        em.clear();

        String url = "/api/v1/graduation/dashboard";
        api.perform(get(url).header("Authorization","Bearer test-a"))
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.result.audit.portal.points").value(0))
                .andExpect(jsonPath("$.result.audit.portal.primary").value("PASS"))
                .andExpect(jsonPath("$.result.audit.portal.secondary").value("PENDING"))
                .andExpect(jsonPath("$.result.audit.input.points").value(950));
        api.perform(get(url).param("studentId","first-user").header("Authorization","Bearer test-b"))
                .andExpect(jsonPath("$.result.audit.portal").doesNotExist());
        var checks = service.getDashboardData("first-user").getAudit().checks();
        assertThat(checks).anyMatch(c -> c.label().contains("포인트") && c.missing()==800);
        assertThat(checks).anyMatch(c -> c.label().contains("A 졸업 인증") && c.state().equals("MET"));
        assertThat(checks).anyMatch(c -> c.label().contains("B 졸업 인증") && c.state().equals("REVIEW"));

        var current = credits.findByUsers(users.findByStudentId("first-user").orElseThrow()).orElseThrow();
        current.refreshPortal(new PortalGraduation(null,null,"C","PASS","B","PASS",456L));
        em.flush();
        em.clear();
        var revised = service.getDashboardData("first-user").getAudit();
        assertThat(revised.portal().primary()).isNull();
        assertThat(revised.checks()).anyMatch(c -> c.label().contains("포인트") && c.actual()==950 && c.basis().equals("직접 입력"));
        assertThat(revised.checks()).anyMatch(c -> c.label().contains("A 졸업 인증") && c.state().equals("SHORT"));
        assertThat(revised.checks()).anyMatch(c -> c.label().contains("B 졸업 인증") && c.state().equals("MET"));
        assertThat(revised.checks()).anyMatch(c -> c.label().equals("총 취득학점") && c.actual()==102);
    }

    @Test void earlySemesterPointsAndFailureFallbacksStaySeparate() {
        var student = users.saveAndFlush(Users.builder().studentId("early").build());
        users.saveAndFlush(Users.builder().studentId("other").build());
        var mapper = new ObjectMapper();
        var service = new GraduationService(users,requirements,credits,tracks,new PlannerAcademicStore(em,mapper),em,mapper);
        service.update("early",new GraduationService.Update(0,new GraduationRules.Input(
                2025,"NEW","DUAL",111,3,null,null,null,null,null)));
        var noAssessment = new PortalGraduation(null,null,"A","PENDING","B","PASS",10L);
        var row = CrawlingGraduation.builder().users(student).build();
        row.refreshPortal(noAssessment.withHsPoints(350,"OK"));
        credits.saveAndFlush(row);
        em.clear();
        var first = service.getDashboardData("early").getAudit();
        assertThat(first.portal().source()).isEqualTo("HS");
        assertThat(first.portal().points()).isEqualTo(350);
        assertThat(first.portal().date()).isNull();
        assertThat(first.checks()).anyMatch(c -> c.label().contains("포인트") && c.missing()==450
                && c.basis().equals("HS포털 졸업 인정"));
        assertThat(service.getDashboardData("other").getAudit().portal()).isNull();

        row = credits.findByUsers(users.findByStudentId("early").orElseThrow()).orElseThrow();
        row.refreshPortal(noAssessment.withHsPoints(null,"DUPLICATED"));
        em.flush();
        em.clear();
        var fallback = service.getDashboardData("early").getAudit();
        assertThat(fallback.portal().points()).isNull();
        assertThat(fallback.portal().hs()).isEqualTo("DUPLICATED");
        assertThat(fallback.portal().previous().points()).isEqualTo(350);
        assertThat(fallback.checks()).anyMatch(c -> c.label().contains("포인트") && c.actual()==111
                && c.basis().equals("직접 입력"));

        row = credits.findByUsers(users.findByStudentId("early").orElseThrow()).orElseThrow();
        var assessment = new PortalGraduation(600,"2026-12-01","A","PASS","B","PASS",10L);
        row.refreshPortal(assessment.withHsPoints(null,"UNAVAILABLE"));
        var official = service.getDashboardData("early").getAudit();
        assertThat(official.portal().points()).isEqualTo(600);
        assertThat(official.portal().source()).isEqualTo("ASSESSMENT");
        assertThat(official.portal().date()).isEqualTo("2026-12-01");
        row.refreshPortal(assessment.withHsPoints(0,"OK"));
        var updated = service.getDashboardData("early").getAudit();
        assertThat(updated.portal().points()).isZero();
        assertThat(updated.portal().date()).isNull();
        assertThat(updated.portal().previous()).isNull();
        assertThat(updated.input().points()).isEqualTo(111);
    }

    @Test void ownerAndVersion() throws Exception {
        users.saveAndFlush(Users.builder().studentId("alpha").build());
        users.saveAndFlush(Users.builder().studentId("beta").build());
        var jwt=mock(JwtService.class);
        when(jwt.getStudentIdFromToken("a")).thenReturn("alpha");
        when(jwt.getStudentIdFromToken("b")).thenReturn("beta");
        var mapper=new ObjectMapper();
        var service=new GraduationService(users,requirements,credits,tracks,new PlannerAcademicStore(em,mapper),em,mapper);
        var api=MockMvcBuilders.standaloneSetup(new GraduationController(service,jwt)).build();
        String url="/api/v1/graduation/";
        String body=mapper.writeValueAsString(new GraduationService.Update(0,new GraduationRules.Input(
                2022,"BACHELOR","SINGLE",410,4,null,true,null,true,null)));
        api.perform(get(url+"dashboard")).andExpect(status().isUnauthorized());
        api.perform(put(url+"criteria").header("Authorization","Bearer a").contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.audit.input.points").value(410));
        em.flush();
        em.clear();
        api.perform(get(url+"dashboard").header("Authorization","Bearer a"))
                .andExpect(jsonPath("$.result.trackProgressList.length()").value(1))
                .andExpect(jsonPath("$.result.totalRequiredCredits").value(65));
        api.perform(get(url+"dashboard").param("studentId","alpha").header("Authorization","Bearer b"))
                .andExpect(jsonPath("$.result.audit.confirmed").value(false));
        api.perform(put(url+"criteria").header("Authorization","Bearer a").contentType("application/json").content(body))
                .andExpect(status().isConflict());
        api.perform(put(url+"criteria").header("Authorization","Bearer b").contentType("application/json")
                .content(body.replace("2022","2029"))).andExpect(status().isBadRequest());
    }
}
