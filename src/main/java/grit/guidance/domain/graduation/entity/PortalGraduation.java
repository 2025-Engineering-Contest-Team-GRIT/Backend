package grit.guidance.domain.graduation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.util.List;

/** 종정시 가사정과 HS포털의 본인 인정 포인트. 직접 입력한 점검표나 증빙 파일 정보와 분리한다. */
@Embeddable
public record PortalGraduation(
        @Column(name="assessment_points") Integer points,
        @Column(name="assessment_date",length=10) String date,
        @Column(name="cert_track_one") String firstName,
        @Column(name="cert_result_one",length=16) String first,
        @Column(name="cert_track_two") String secondName,
        @Column(name="cert_result_two",length=16) String second,
        @Column(name="graduation_checked_at") Long updated,
        @Column(name="hs_accepted_points") Integer hsPoints,
        @Column(name="hs_points_status", length=16) String hsStatus,
        @Column(name="hs_points_updated") Long hsUpdated) {

    public PortalGraduation(Integer points, String date, String firstName, String first,
                            String secondName, String second, Long updated) {
        this(points, date, firstName, first, secondName, second, updated, null, null, null);
    }

    public PortalGraduation withHsPoints(Integer value, String status) {
        long now = System.currentTimeMillis();
        return new PortalGraduation(points, date, firstName, first, secondName, second,
                now, value, status, value == null ? null : now);
    }

    public PortalGraduation preserveLastReading(PortalGraduation previous) {
        if (hsPoints != null || previous == null || previous.hsPoints == null) return this;
        return new PortalGraduation(points, date, firstName, first, secondName, second, updated,
                previous.hsPoints, hsStatus, previous.hsUpdated);
    }

    public record Previous(Integer points, Long updated) {}
    public record Linked(Integer points, String date, String primary, String secondary, Long updated,
                         String source, String hs, Previous previous) {}

    public Linked forTracks(List<String> names) {
        // 빠른 로그인에서는 기존 성적표의 전공 순서가 달라졌을 수 있다.
        boolean current = "OK".equals(hsStatus) && hsPoints != null;
        // 이전 성공값은 표시 전용이다. 이번에 확인한 값만 판정에 전달한다.
        Previous previous = !current && hsPoints != null ? new Previous(hsPoints,hsUpdated) : null;
        return new Linked(current ? hsPoints : points, current ? null : date, match(names,0), match(names,1),
                updated, current ? "HS" : points != null ? "ASSESSMENT" : null, hsStatus, previous);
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
