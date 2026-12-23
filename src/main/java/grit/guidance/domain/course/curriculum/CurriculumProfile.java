package grit.guidance.domain.course.curriculum;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** 프로파일 조회 창의 식별자는 학기와 과목코드다. */
@Entity
@Table(name = "curriculum_profile", uniqueConstraints = @UniqueConstraint(
        columnNames = {"term_code", "course_code"}),
        indexes = @Index(name = "idx_curriculum_profile_source", columnList = "course_code, source_key"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CurriculumProfile {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "term_code", nullable = false, length = 12)
    private String termCode;
    @Column(name = "course_code", nullable = false, length = 40)
    private String courseCode;
    @Column(name = "source_key", nullable = false)
    private String sourceKey;
    @Column(nullable = false, columnDefinition = "text")
    private String profileJson;
    private Instant collectedAt;

    void update(String term, String course, String sourceKey, String json) {
        termCode = term;
        courseCode = course;
        this.sourceKey = sourceKey;
        profileJson = json;
        collectedAt = Instant.now();
    }
}
