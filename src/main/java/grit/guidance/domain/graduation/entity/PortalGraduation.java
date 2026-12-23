package grit.guidance.domain.graduation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.util.List;

/** 종정시 학사 연동 자료. 직접 입력한 점검표나 증빙 파일 정보와 분리한다. */
@Embeddable
public record PortalGraduation(
        @Column(name="assessment_points") Integer points,
        @Column(name="assessment_date",length=10) String date,
        @Column(name="cert_track_one") String firstName,
        @Column(name="cert_result_one",length=16) String first,
        @Column(name="cert_track_two") String secondName,
        @Column(name="cert_result_two",length=16) String second,
        @Column(name="graduation_checked_at") Long updated) {

    public record Linked(Integer points, String date, String primary, String secondary, Long updated) {}

    public Linked forTracks(List<String> names) {
        // 빠른 로그인에서는 기존 성적표의 전공 순서가 달라졌을 수 있다.
        return new Linked(points, date, match(names,0), match(names,1), updated);
    }

    private String match(List<String> names, int index) {
        if (index >= names.size()) return null;
        String name = names.get(index);
        if (name == null || name.isBlank()) return null;
        if (name.equals(firstName)) return first;
        if (name.equals(secondName)) return second;
        return null;
    }

    @Override public String toString() { return "PortalGraduation[private]"; }
}
