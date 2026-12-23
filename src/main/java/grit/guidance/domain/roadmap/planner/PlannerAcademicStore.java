package grit.guidance.domain.roadmap.planner;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.course.entity.Semester;
import grit.guidance.domain.user.dto.HansungDataResponse;
import grit.guidance.domain.user.entity.Users;
import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class PlannerAcademicStore {
    private final EntityManager em;
    private final ObjectMapper mapper;
    private static final Pattern YEAR = Pattern.compile("(20\\d\\d)\\s*(?:학년도|년도?)");
    public record Records(List<String> tracks, List<History> history, boolean classified, boolean graded) {}
    public record History(String code, String name, int slot, Integer credits, String state, Semester semester,
                          String category) {
        public History(String code,String name,int slot,Integer credits,String state,Semester semester) {
            this(code,name,slot,credits,state,semester,null);
        }
    }

    static int slot(Integer grade, Semester semester) {
        if (grade == null || grade < 1 || grade > 4 || semester == null) return 0;
        return (grade-1)*2 + (semester == Semester.FIRST || semester == Semester.SUMMER ? 1 : 2);
    }

    private static Semester term(String heading) {
        String text = heading.replaceAll("\\s", "");
        if (text.contains("여름") || text.contains("하계")) return Semester.SUMMER;
        if (text.contains("겨울") || text.contains("동계")) return Semester.WINTER;
        if (text.contains("1학기")) return Semester.FIRST;
        if (text.contains("2학기")) return Semester.SECOND;
        return null;
    }

    // The older course/track tables may omit entire departments. Keep the portal's identifiers.
    // No grades, portal response, credentials, student numbers or names are copied here.
    @Transactional
    public void refresh(Users user, HansungDataResponse data) {
        var years = new TreeSet<String>();
        for (var part : data.grades().semesters()) {
            var matcher = YEAR.matcher(part.semester());
            if (matcher.find()) years.add(matcher.group(1));
        }
        var history = new LinkedHashSet<History>();
        for (var part : data.grades().semesters()) {
            var matcher = YEAR.matcher(part.semester());
            int grade = matcher.find() ? years.headSet(matcher.group(1)).size()+1 : 0;
            var sem = term(part.semester());
            for (var course : part.courses()) {
                if (course.grade() == null || !course.grade().strip().matches("P|PASS|[ABCD][+0]?")) continue;
                String value = Objects.toString(course.credits(), "").strip();
                int credits = value.matches("\\d{1,2}(\\.0+)?") ? (int) Double.parseDouble(value) : 0;
                history.add(new History(Objects.toString(course.code(), "").strip(), course.name(),
                        slot(grade, sem), credits, "passed", sem, course.classification()));
            }
        }
        if (data.enrolledCourseNames() != null) {
            for (var name : data.enrolledCourseNames()) {
                if (name != null && !name.isBlank()) history.add(new History("", name.strip(),
                        slot(user.getGrade(), user.getSemester()), 0, "taking", user.getSemester()));
            }
        }
        try {
            String payload = mapper.writeValueAsString(new Records(data.userInfo().tracks(), List.copyOf(history),
                    !data.grades().semesters().isEmpty(),
                    data.grades().creditSummary().getOrDefault("평균평점","").matches("[0-4](\\.\\d+)?")));
            var row = em.find(PlannerAcademicRecord.class, user.getId());
            if (row == null) {
                row = new PlannerAcademicRecord();
                row.owner = user;
                row.payload = payload;
                em.persist(row);
            } else row.payload = payload;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("학사 연동 자료를 변환할 수 없습니다.");
        }
    }

    public Optional<Records> find(Users user) throws JsonProcessingException {
        var record = em.find(PlannerAcademicRecord.class, user.getId());
        if (record == null) return Optional.empty();
        return Optional.of(mapper.readValue(record.payload, Records.class));
    }
}

@Entity
@Table(name = "student_roadmap_academic")
class PlannerAcademicRecord {
    @Id Long id;
    @MapsId @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id") Users owner;
    @Column(nullable = false, columnDefinition = "text") String payload;
}
