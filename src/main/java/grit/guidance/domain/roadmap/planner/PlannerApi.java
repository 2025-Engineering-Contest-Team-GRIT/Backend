package grit.guidance.domain.roadmap.planner;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.roadmap.planner.PlannerAcademicStore.History;
import static grit.guidance.domain.roadmap.planner.PlannerAcademicStore.slot;
import grit.guidance.domain.user.entity.*;
import grit.guidance.domain.user.repository.*;
import grit.guidance.global.jwt.JwtService;
import io.jsonwebtoken.JwtException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.*;

import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api/roadmap/planner")
@RequiredArgsConstructor
public class PlannerApi {
    private final UsersRepository users;
    private final UserTrackRepository tracks;
    private final CompletedCourseRepository completed;
    private final EnrolledCourseRepository enrolled;
    private final JwtService jwt;
    private final EntityManager em;
    private final ObjectMapper mapper;
    private final PlannerCatalog catalog;

    public record Entry(String kind, String key, String name, int slot, int credits, boolean done) {}
    public record Plan(String year, String primary, String secondary, String goal, String future,
                       int limit, List<Entry> items) {}
    public record Update(long version, Plan plan) {}
    private final PlannerAcademicStore academic;

    private Users owner(String header) {
        if (header != null && header.startsWith("Bearer ")) {
            try {
                // getStudentIdFromToken verifies signature and expiration, including on PUT.
                String id = jwt.getStudentIdFromToken(header.substring(7));
                if (id != null && !id.isBlank()) return users.findByStudentId(id)
                        .orElseThrow(() -> new ResponseStatusException(UNAUTHORIZED));
            } catch (JwtException | IllegalArgumentException ignored) {
                throw new ResponseStatusException(UNAUTHORIZED);
            }
        }
        throw new ResponseStatusException(UNAUTHORIZED);
    }

    @GetMapping
    @Transactional(readOnly = true)
    public ResponseEntity<?> get(@RequestHeader(value="Authorization", required=false) String header)
            throws IOException {
        Users user = owner(header);
        StudentPlan saved = em.find(StudentPlan.class, user.getId());
        Plan plan = saved == null ? null : mapper.readValue(saved.getPayload(), Plan.class);
        var records = academic.find(user).orElseGet(() -> legacyRecords(user));
        int current = slot(user.getGrade(), user.getSemester());
        var data = new LinkedHashMap<String,Object>();
        data.put("tracks", records.tracks());
        data.put("earned", user.getEarnedCredits());
        data.put("current", current);
        data.put("history", records.history());
        data.put("plan", plan);
        data.put("version", saved == null ? 0 : saved.getRevision());
        data.put("activities", catalog.activities());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(data);
    }

    private PlannerAcademicStore.Records legacyRecords(Users user) {
        var history = new ArrayList<History>();
        for (var c : completed.findByUsersStudentId(user.getStudentId())) {
            var grade = c.getCompletedGrade();
            if (grade == null || grade == CompletedGrade.F || grade == CompletedGrade.FAIL) continue;
            history.add(new History(c.getCourse().getCourseCode(), c.getCourse().getCourseName(), slot(c.getGradeLevel(), c.getCompletedSemester()),
                    c.getCourse().getCredits(), "passed", c.getCompletedSemester()));
        }
        int current = slot(user.getGrade(), user.getSemester());
        for (var c : enrolled.findByUsersStudentId(user.getStudentId())) {
            history.add(new History(c.getCourse().getCourseCode(), c.getCourse().getCourseName(), current, c.getCourse().getCredits(), "taking", user.getSemester()));
        }
        var names = tracks.findByUsers(user).stream().sorted(Comparator.comparing(UserTrack::getTrackType))
                .map(t -> t.getTrack().getTrackName()).distinct().toList();
        return new PlannerAcademicStore.Records(names, history, false, false);
    }

    @GetMapping("/catalog")
    public PlannerCatalog.Catalog courses(@RequestHeader(value="Authorization", required=false) String header,
                                          @RequestParam(required=false) String year) throws IOException {
        owner(header);
        return catalog.load(year);
    }

    private static void require(boolean condition) {
        if (!condition) throw new ResponseStatusException(BAD_REQUEST);
    }

    private static void validate(Plan p) {
        require(p != null && p.items() != null && p.items().size() <= 240);
        require(p.year() != null && p.year().matches("(20[0-9]{2})?"));
        require(p.primary() != null && p.primary().matches("[A-Z0-9]{0,20}"));
        require(p.secondary() != null && p.secondary().matches("[A-Z0-9]{0,20}"));
        require(p.secondary().isEmpty() || !p.primary().equals(p.secondary()));
        require(p.goal() != null && p.goal().length() <= 150 && p.future() != null && p.future().length() <= 2000);
        require(p.limit() >= 1 && p.limit() <= 30);
        var seen = new HashSet<String>();
        for (Entry e : p.items()) {
            require(e != null && e.kind() != null && Set.of("course","activity","policy","external").contains(e.kind()));
            require(e.key() != null && e.key().matches("[A-Za-z0-9._-]{1,80}") && seen.add(e.kind() + "/" + e.key()));
            require(e.name() != null && !e.name().isBlank() && e.name().length() <= 500);
            require(e.slot() >= 1 && e.slot() <= 8 && e.credits() >= 0 && e.credits() <= 30);
            require(e.kind().equals("course") || e.credits() == 0);
        }
    }

    // Only a private draft. Neither supplied credits nor checkboxes update academic records.
    @PutMapping
    @Transactional
    public Map<String,Long> save(@RequestHeader(value="Authorization", required=false) String header,
                                 @RequestBody Update update) throws IOException {
        Users user = owner(header);
        validate(update.plan());
        // Serialize first saves too, before a plan row exists.
        em.lock(user, LockModeType.PESSIMISTIC_WRITE);
        var saved = em.find(StudentPlan.class, user.getId());
        if (saved == null) saved = new StudentPlan(user);
        if (saved.getRevision() != update.version()) throw new ResponseStatusException(CONFLICT);
        saved.replace(mapper.writeValueAsString(update.plan()));
        if (!em.contains(saved)) em.persist(saved);
        return Map.of("version", saved.getRevision());
    }
}
