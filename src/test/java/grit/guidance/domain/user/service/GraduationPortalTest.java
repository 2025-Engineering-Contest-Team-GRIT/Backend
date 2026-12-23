package grit.guidance.domain.user.service;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GraduationPortalTest {
    static final String REQUIRED = """
            <h2 class="objHeading_h2">졸업요건</h2>
            <table class="evidence-wide">
             <tr><th>순번</th><th>트랙(학과)</th><th>졸업요건</th><th>비고</th>
             <th>업로드</th><th>증빙자료 승인상태</th><th>졸업요건 합격여부</th><th>비고</th></tr>
             <tr><td>1</td><td>전공 B</td><td>논문 합격</td><td></td><td></td><td>승인</td><td></td><td></td></tr>
             <tr><td>2</td><td>전공 A</td><td></td><td></td><td></td><td>대기</td><td>합격</td><td></td></tr>
            </table>
            """;
    static final String REVIEW = """
            <h2 class="objHeading_h2">졸업(가)사정 결과조회 <button>인쇄</button></h2>
            <table><tr><th>졸업사정일자</th></tr><tr><td data-th="졸업사정일자">2026.11.12</td></tr></table>
            <table><tr><th>비교과포인트</th></tr><tr>
            <td data-th="비교과포인트">1,010</td>
            <td data-th="졸업요건 합격여부(1트랙)">O</td>
            <td data-th="졸업요건 합격여부(2트랙)">X</td></tr></table>
            <table><tr><td data-th="구분">1트랙</td><td data-th="전공명">전공 A</td></tr>
            <tr><td data-th="구분">2트랙</td><td data-th="전공명">전공 B</td></tr></table>
            """;

    @Test void separateApprovalFromPassingAndDefaultFailureFromRejection() {
        var result = GraduationPortal.parse(List.of("전공A", "전공B"), Jsoup.parse(REQUIRED), Jsoup.parse(REVIEW));
        assertThat(result.points()).isEqualTo(1010);
        assertThat(result.date()).isEqualTo("2026-11-12");
        assertThat(result.first()).isEqualTo("PASS");
        assertThat(result.second()).isEqualTo("PENDING");
    }

    @Test void missingAndAmbiguousDoNotBecomeZeroOrFalse() {
        var page = Jsoup.parse("<table><tr><th>졸업에 필요한 비교과포인트</th><td>800</td></tr></table>");
        var result = GraduationPortal.parse(List.of("전공A"), null, page);
        assertThat(result.points()).isNull();
        assertThat(result.first()).isNull();
        var duplicate = GraduationPortal.parse(List.of("전공A"), Jsoup.parse(REQUIRED.replace("전공 B","전공 A")), Jsoup.parse(REVIEW+REVIEW));
        assertThat(duplicate.first()).isNull();
        assertThat(duplicate.points()).isNull();
        assertThat(GraduationPortal.parse(List.of(), null, Jsoup.parse(REVIEW.replace("1,010","0"))).points()).isZero();
        for(String bad : List.of("", "800/800", "-", "1,0", "-1", "100.5", "1234567891234")) {
            assertThat(GraduationPortal.parse(List.of(), null, Jsoup.parse(REVIEW.replace("1,010",bad))).points()).isNull();
        }
    }

    @Test void assessmentOnlyWithMatchingTrackAndUnambiguousOutcome() {
        var review = Jsoup.parse(REVIEW);
        assertThat(GraduationPortal.parse(List.of("전공A"), null, review).first()).isEqualTo("ASSESSED");
        assertThat(GraduationPortal.parse(List.of("전공C"), null, review).first()).isNull();
        assertThat(GraduationPortal.parse(List.of("전공A"), null, Jsoup.parse(REVIEW.replace("1트랙</td>","-</td>"))).first()).isNull();
        assertThat(GraduationPortal.parse(List.of("전공A"), Jsoup.parse(REQUIRED.replace(">합격<",">불합격<")), review).first()).isEqualTo("PENDING");
    }
}
