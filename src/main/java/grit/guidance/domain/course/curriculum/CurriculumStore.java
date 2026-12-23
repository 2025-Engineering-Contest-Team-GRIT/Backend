package grit.guidance.domain.course.curriculum;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static grit.guidance.domain.course.curriculum.CurriculumPortal.*;

@Repository
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CurriculumStore {
    private final EntityManager em;

    public List<String> terms() {
        return em.createQuery("select distinct c.termCode from CurriculumCourse c order by c.termCode desc",
                String.class).getResultList();
    }

    // 전공으로 필터링하더라도 해당 과목을 인정하는 다른 모든 전공까지 가져온다.
    public List<CurriculumCourse> courses(String term, String major, String code) {
        return em.createQuery("""
                select c from CurriculumCourse c join fetch c.tracks
                where c.termCode = :term and (:code is null or c.courseCode = :code)
                and (:major is null or exists (
                    select 1 from CurriculumTrack t where t.course = c and t.majorCode = :major
                ))
                order by c.courseCode
                """, CurriculumCourse.class)
                .setParameter("term", term).setParameter("major", major)
                .setParameter("code", code).getResultList();
    }

    private record TrackKey(String code, String category) {}
    record Saved(int assignments, Set<String> added, Set<String> changed) {}

    public Set<String> courseCodes(String term) {
        return new HashSet<>(em.createQuery("""
                select c.courseCode from CurriculumCourse c where c.termCode = :term
                """, String.class).setParameter("term", term).getResultList());
    }

    // 네트워크 호출이 끝난 전공 한 곳만 한 트랜잭션으로 반영한다.
    @Transactional
    public Saved saveCourses(Option term, Option major, List<Row> rows) {
        if (rows.isEmpty()) return new Saved(0, Set.of(), Set.of());
        var incoming = new LinkedHashMap<TrackKey, Row>();
        for (var row : rows) {
            var key = new TrackKey(row.code(), row.category());
            var previous = incoming.putIfAbsent(key, row);
            if (previous != null && !previous.equals(row)) throw new Failure("COURSE_TRACK_CONFLICT");
        }
        var codes = incoming.keySet().stream().map(TrackKey::code).collect(Collectors.toSet());
        var courses = em.createQuery("""
                select c from CurriculumCourse c where c.termCode = :term and c.courseCode in :codes
                """, CurriculumCourse.class).setParameter("term", term.code()).setParameter("codes", codes)
                .getResultList().stream().collect(Collectors.toMap(CurriculumCourse::getCourseCode, Function.identity()));

        var tracks = em.createQuery("""
                select t from CurriculumTrack t join fetch t.course c
                where c.termCode = :term and t.majorCode = :major and c.courseCode in :codes
                """, CurriculumTrack.class).setParameter("term", term.code()).setParameter("major", major.code())
                .setParameter("codes", codes).getResultList().stream().collect(Collectors.toMap(
                        t -> new TrackKey(t.getCourse().getCourseCode(), t.getCategory()), Function.identity()));

        var added = new HashSet<String>();
        var changed = new HashSet<String>();
        for (var entry : incoming.entrySet()) {
            var row = entry.getValue();
            var course = courses.computeIfAbsent(row.code(), ignored -> new CurriculumCourse());
            if (course.getId() == null) {
                course.update(term, row);
                em.persist(course);
                added.add(row.code());
            } else if (!Objects.equals(course.getTermName(), term.label()) || !course.getCourseName().equals(row.name())) {
                course.update(term, row);
                changed.add(row.code());
            }
            var track = tracks.remove(entry.getKey());
            if (track != null && track.matches(major, row)) continue;
            changed.add(row.code());
            if (track == null) track = new CurriculumTrack();
            track.update(course, major, row);
            if (track.getId() == null) em.persist(track);
        }
        // 재조회한 과목의 이수구분이 바뀐 경우에만 이전 구분을 정리한다.
        tracks.forEach((key, track) -> {
            changed.add(key.code());
            em.remove(track);
        });
        changed.removeAll(added);
        return new Saved(incoming.size(), added, changed);
    }

    public Map<String, String> profileKeys(String term) {
        return em.createQuery("""
                select p.courseCode, p.sourceKey from CurriculumProfile p where p.termCode = :term
                """, Object[].class).setParameter("term", term).getResultList().stream()
                .collect(Collectors.toMap(row -> (String) row[0], row -> (String) row[1]));
    }

    public Optional<String> profile(String term, String code) {
        return em.createQuery("""
                select p.profileJson from CurriculumProfile p
                where p.termCode = :term and p.courseCode = :code
                """, String.class).setParameter("term", term).setParameter("code", code)
                .getResultList().stream().findFirst();
    }

    // 프로파일 버튼의 적용학기와 과목코드가 모두 같아야 다른 학기에서 재사용한다.
    public Optional<String> reusableProfile(String code, String key) {
        return em.createQuery("""
                select p.profileJson from CurriculumProfile p
                where p.courseCode = :code and p.sourceKey = :key
                order by p.collectedAt desc, p.id desc
                """, String.class).setParameter("code", code).setParameter("key", key)
                .setMaxResults(1).getResultList().stream().findFirst();
    }

    @Transactional
    public void saveProfile(String term, String code, String sourceKey, String json) {
        var entity = em.createQuery("""
                select p from CurriculumProfile p where p.termCode = :term and p.courseCode = :code
                """, CurriculumProfile.class)
                .setParameter("term", term).setParameter("code", code)
                .getResultList().stream().findFirst().orElseGet(CurriculumProfile::new);
        entity.update(term, code, sourceKey, json);
        if (!em.contains(entity)) em.persist(entity);
    }
}
