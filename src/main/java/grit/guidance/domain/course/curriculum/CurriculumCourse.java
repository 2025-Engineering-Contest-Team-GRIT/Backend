package grit.guidance.domain.course.curriculum;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 같은 학기의 과목 코드는 전공 수에 관계없이 한 번만 저장한다. */
@Entity
@Table(name = "curriculum_course", uniqueConstraints = @UniqueConstraint(
        name = "uq_curriculum_term_course", columnNames = {"term_code", "course_code"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CurriculumCourse {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "term_code", nullable = false, length = 12)
    private String termCode;
    private String termName;
    @Column(name = "course_code", nullable = false, length = 40)
    private String courseCode;
    @Column(nullable = false, columnDefinition = "text")
    private String courseName;

    @OneToMany(mappedBy = "course")
    @OrderBy("majorCode ASC, category ASC")
    private List<CurriculumTrack> tracks = new ArrayList<>();

    public boolean isProfileAvailable() {
        return tracks.stream().anyMatch(CurriculumTrack::isProfileAvailable);
    }

    void update(CurriculumPortal.Option term, CurriculumPortal.Row row) {
        termCode = term.code();
        termName = term.label();
        courseCode = row.code();
        courseName = row.name();
    }
}
