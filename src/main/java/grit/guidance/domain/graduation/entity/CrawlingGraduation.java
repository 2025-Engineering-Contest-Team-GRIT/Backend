package grit.guidance.domain.graduation.entity;

import grit.guidance.domain.user.entity.Users;
import grit.guidance.domain.user.dto.*;
import grit.guidance.global.common.BaseEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;
import java.time.LocalDateTime;

@Entity
@Table(name = "crawling_graduation")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@SQLDelete(sql = "UPDATE crawling_graduation SET updated_at = NOW(), deleted_at = NOW() WHERE crawling_graduation_id = ?")
@SQLRestriction("deleted_at IS NULL")
public class CrawlingGraduation extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "crawling_graduation_id")
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private Users users;

    @Column(name = "total_completed_credits")
    private Integer totalCompletedCredits;

    @Column(name = "track1_major_basic")
    private Integer track1MajorBasic;

    @Column(name = "track1_major_required")
    private Integer track1MajorRequired;

    @Column(name = "track1_major_subtotal")
    private Integer track1MajorSubtotal;

    @Column(name = "track2_major_basic")
    private Integer track2MajorBasic;

    @Column(name = "track2_major_required")
    private Integer track2MajorRequired;

    @Column(name = "track2_major_subtotal")
    private Integer track2MajorSubtotal;

    @Column(name = "total_major_completed")
    private Integer totalMajorCompleted;

    @Column(name = "total_major_required")
    private Integer totalMajorRequired;

    @Column(name = "last_crawled_time")
    private LocalDateTime lastCrawledTime;

    @Embedded
    private PortalGraduation portal;

    public void refreshPortal(PortalGraduation snapshot) {
        if (snapshot != null) portal = snapshot.preserveLastReading(portal);
    }

    @Builder
    public CrawlingGraduation(Users users, Integer totalCompletedCredits, Integer track1MajorBasic, Integer track1MajorRequired, Integer track1MajorSubtotal, Integer track2MajorBasic, Integer track2MajorRequired, Integer track2MajorSubtotal, Integer totalMajorCompleted, Integer totalMajorRequired) {
        this.users = users;
        this.totalCompletedCredits = totalCompletedCredits;
        this.track1MajorBasic = track1MajorBasic;
        this.track1MajorRequired = track1MajorRequired;
        this.track1MajorSubtotal = track1MajorSubtotal;
        this.track2MajorBasic = track2MajorBasic;
        this.track2MajorRequired = track2MajorRequired;
        this.track2MajorSubtotal = track2MajorSubtotal;
        this.totalMajorCompleted = totalMajorCompleted;
        this.totalMajorRequired = totalMajorRequired;
        this.lastCrawledTime = LocalDateTime.now();
    }

    public void updateCrawlingData(Integer totalCompletedCredits, Integer track1MajorBasic, Integer track1MajorRequired, Integer track1MajorSubtotal, Integer track2MajorBasic, Integer track2MajorRequired, Integer track2MajorSubtotal, Integer totalMajorCompleted, Integer totalMajorRequired) {
        this.totalCompletedCredits = totalCompletedCredits;
        this.track1MajorBasic = track1MajorBasic;
        this.track1MajorRequired = track1MajorRequired;
        this.track1MajorSubtotal = track1MajorSubtotal;
        this.track2MajorBasic = track2MajorBasic;
        this.track2MajorRequired = track2MajorRequired;
        this.track2MajorSubtotal = track2MajorSubtotal;
        this.totalMajorCompleted = totalMajorCompleted;
        this.totalMajorRequired = totalMajorRequired;
        this.lastCrawledTime = LocalDateTime.now();
    }

    private static Integer credit(String raw) {
        if(raw==null) return null;
        var m=java.util.regex.Pattern.compile("^([0-9]{1,3})(?:[.]0+)?(?:학점)?(?:이상)?$").matcher(raw.replace(" ",""));
        return m.matches()?Integer.valueOf(m.group(1)):null;
    }

    // 기준이 없거나 2트랙이 없는 경우를 0학점으로 단정하지 않는다.
    public void sync(HansungDataResponse data) {
        refreshPortal(data.graduation());
        var majors=data.majorCredits();
        var first=majors==null?null:majors.getTrack1();
        var second=majors==null?null:majors.getTrack2();
        var total=majors==null?null:majors.getTotal();
        updateCrawlingData(credit(data.grades().creditSummary().get("취득학점")),
                first==null?null:credit(first.getMajorBasic()), first==null?null:credit(first.getMajorRequired()),
                first==null?null:credit(first.getMajorSubtotal()), second==null?null:credit(second.getMajorBasic()),
                second==null?null:credit(second.getMajorRequired()), second==null?null:credit(second.getMajorSubtotal()),
                total==null?null:credit(total.getCompleted()),total==null?null:credit(total.getRequired()));
    }
}
