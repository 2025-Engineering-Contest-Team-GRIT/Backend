package grit.guidance.domain.graduation.service;

import grit.guidance.domain.graduation.entity.CrawlingGraduation;
import grit.guidance.domain.roadmap.planner.PlannerAcademicStore.History;
import grit.guidance.domain.course.entity.Semester;
import org.junit.jupiter.api.Test;
import java.util.List;

import static grit.guidance.domain.graduation.service.GraduationRules.*;
import static org.assertj.core.api.Assertions.*;

class GraduationRulesTest {
    private Input input(int year, String entry, String path) {
        return new Input(year, entry, path, 800, 8, 4, true, true, true, true);
    }
    private Result check(Input i, int total, List<History> history) {
        var record = CrawlingGraduation.builder().totalCompletedCredits(total)
                .track1MajorBasic(3).track1MajorRequired(15).track1MajorSubtotal(39)
                .track2MajorBasic(3).track2MajorRequired(15).track2MajorSubtotal(39)
                .totalMajorCompleted(78).totalMajorRequired(78).build();
        return assess(i,true,record,2.0,List.of("전공A","전공B"),history,true);
    }
    @Test void boundaries() {
        assertThat(target(input(2015,"NEW","DUAL")).credits()).isEqualTo(140);
        assertThat(target(input(2015,"NEW","DUAL")).points()).isZero();
        assertThat(target(input(2016,"NEW","DUAL")).points()).isEqualTo(800);
        for(int year=2017;year<=2026;year++){
            var t=target(input(year,"NEW","DUAL"));
            assertThat(t.general()).isEqualTo(year<=2018 ? 22 : year<=2023 ? 28 : 31);
            assertThat(t.credits()).isEqualTo(130);
        }
        assertThat(target(input(2022,"TRANSFER","DUAL")).points()).isEqualTo(400);
        assertThat(target(input(2022,"BACHELOR","SINGLE")).credits()).isEqualTo(65);
        assertThat(target(input(2025,"NEW","MINOR")).tracks().get(1).required()).isEqualTo(12);
        assertThat(target(input(2025,"NEW","CREATIVE")).tracks().getFirst().required()).isEqualTo(21);
        assertThatThrownBy(()->target(input(2027,"NEW","DUAL"))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void schoolTotalAndMajorTotalAreDifferent() {
        var result=check(input(2024,"NEW","DUAL"),78,List.of());
        assertThat(result.checks().getFirst().missing()).isEqualTo(52);
        assertThat(result.state()).isEqualTo("SHORT");
        assertThat(assess(input(2024,"NEW","DUAL"),false,null,null,List.of(),List.of(),false).state()).isEqualTo("REVIEW");
    }
    @Test void countOnlyEarnedClassesAndRequireEvidenceForEachTrack() {
        var a = new History("A","기초",1,13,"passed",Semester.FIRST,"교필");
        var b = new History("B","인문",2,15,"passed",Semester.SECOND,"선필교");
        var c = new History("C","선택",3,3,"taking",Semester.FIRST,"일교");
        var r = check(input(2024,"NEW","DUAL"),130,List.of(a,a,b,c));
        assertThat(r.checks()).anyMatch(x->x.label().equals("교양 합계") && x.actual()==28 && x.missing()==3);
        assertThat(r.state()).isEqualTo("SHORT");
        var pass = new History("C","선택",3,3,"passed",Semester.FIRST,"일교");
        assertThat(check(input(2024,"NEW","DUAL"),130,List.of(a,b,pass)).state()).isEqualTo("MET");
        var pending = new Input(2024,"NEW","DUAL",null,8,4,true,null,true,true);
        assertThat(check(pending,130,List.of(a,b,pass)).state()).isEqualTo("REVIEW");
    }
}
