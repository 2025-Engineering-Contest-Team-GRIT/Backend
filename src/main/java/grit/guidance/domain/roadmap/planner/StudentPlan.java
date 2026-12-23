package grit.guidance.domain.roadmap.planner;

import grit.guidance.domain.user.entity.Users;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.AccessLevel;

@Entity
@Table(name = "student_roadmap_plan")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class StudentPlan {
    @Id
    private Long id;

    @MapsId @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private Users owner;

    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    private long revision;

    StudentPlan(Users owner) {
        this.owner = owner;
    }

    void replace(String json) {
        payload = json;
        revision++;
    }
}
