package grit.guidance.domain.course.curriculum;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;

/** 과목을 인정하는 트랙과 해당 트랙의 교육과정 기준. 학점, 학년, 시수도 트랙별로 다를 수 있다. */
@Entity
@Table(name = "curriculum_track", uniqueConstraints = @UniqueConstraint(
        name = "uq_curriculum_track_category", columnNames = {"course_id", "major_code", "category"}),
        indexes = @Index(name = "idx_curriculum_track_major", columnList = "major_code, course_id"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CurriculumTrack {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @JsonIgnore
    private Long id;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "course_id", nullable = false)
    private CurriculumCourse course;
    @Column(name = "major_code", length = 40, nullable = false)
    private String majorCode;
    private String majorName;
    @Column(nullable = false, name = "category")
    private String category;
    private String grade;
    private String credits;
    private String courseType;
    private String theoryHours;
    private String practiceHours;
    private String teaching;
    private String capstone;
    private String operation;
    private boolean profileAvailable;
    @JsonIgnore
    private Instant lastSeenAt;

    boolean matches(CurriculumPortal.Option major, CurriculumPortal.Row row) {
        // course_id, major_code, category는 조회 키로 이미 일치한다.
        return Objects.equals(majorName, major.label()) && Objects.equals(grade, row.grade())
                && Objects.equals(credits, row.credits()) && Objects.equals(courseType, row.type())
                && Objects.equals(theoryHours, row.theory()) && Objects.equals(practiceHours, row.practice())
                && Objects.equals(teaching, row.teaching()) && Objects.equals(capstone, row.capstone())
                && Objects.equals(operation, row.operation()) && profileAvailable == row.profile();
    }

    void update(CurriculumCourse course, CurriculumPortal.Option major, CurriculumPortal.Row row) {
        this.course = course;
        majorCode = major.code();
        majorName = major.label();
        category = row.category();
        grade = row.grade();
        credits = row.credits();
        courseType = row.type();
        theoryHours = row.theory();
        practiceHours = row.practice();
        teaching = row.teaching();
        capstone = row.capstone();
        operation = row.operation();
        profileAvailable = row.profile();
        lastSeenAt = Instant.now();
    }
}
