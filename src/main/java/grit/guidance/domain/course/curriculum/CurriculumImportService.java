package grit.guidance.domain.course.curriculum;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;

import static grit.guidance.domain.course.curriculum.CurriculumPortal.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class CurriculumImportService {
    private final CurriculumPortal.Factory factory;
    private final CurriculumStore store;
    private volatile Status status = new Status(null, "IDLE", null, null,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of());
    private volatile boolean stop;
    private Thread worker;

    public enum Mode { ALL, LATEST, FILTERED }

    public record Status(Instant startedAt, String state, String current, Mode mode,
                         int terms, int majors, int savedMajors, int courses, int trackAssignments,
                         int newCourses, int changedCourses, int unconfirmedCourses,
                         int profiles, int savedProfiles, int cachedProfiles,
                         int failures, List<String> errors) {}

    public Status status() { return status; }

    public synchronized Optional<Status> start(Mode mode, String term, String major, boolean refreshProfiles) {
        if (worker != null && worker.isAlive()) return Optional.empty();
        stop = false;
        Job job = new Job(mode, term, major, refreshProfiles);
        Status started = job.publish("STARTING", null);
        worker = Thread.ofPlatform().daemon(true).name("curriculum-import").start(job);
        return Optional.of(started);
    }

    @PreDestroy
    public synchronized void cancel() { stop = true; }

    private final class Job implements Runnable {
        private final Instant startedAt = Instant.now();
        private final Mode mode;
        private final String onlyTerm;
        private final String onlyMajor;
        private final boolean refresh;
        private final Map<String, Map<String, String>> pending = new LinkedHashMap<>();
        private final List<String> errors = new ArrayList<>();
        private int terms, majors, savedMajors, courses, trackAssignments, profiles, savedProfiles, cachedProfiles, failures;
        private int newCourses, changedCourses, unconfirmedCourses;
        private CurriculumPortal portal;

        Job(Mode mode, String term, String major, boolean refresh) {
            this.mode = mode;
            this.onlyTerm = term;
            this.onlyMajor = major;
            this.refresh = refresh;
        }

        Status publish(String state, String current) {
            return status = new Status(startedAt, state, current, mode, terms, majors, savedMajors, courses,
                    trackAssignments, newCourses, changedCourses, unconfirmedCourses,
                    profiles, savedProfiles, cachedProfiles, failures, List.copyOf(errors));
        }

        @Override public void run() {
            String end;
            try {
                portal = factory.open();
                readLists();
                readProfiles();
                end = stop ? "CANCELLED" : failures == 0 ? "COMPLETED" : "PARTIAL";
            } catch (RuntimeException e) {
                failure(status.current(), e);
                end = stop ? "CANCELLED" : "FAILED";
            } finally {
                closePortal();
            }
            publish(end, null);
        }

        // 목록을 먼저 저장한다. 같은 과목을 여러 전공에서 인정해도 프로파일은 학기당 한 번만 읽는다.
        private void readLists() {
            var selected = new TreeMap<String, Option>();
            for (Option term : query(CurriculumPortal::terms)) {
                String code = term.code();
                if (code.matches("[0-9]{4}[1-4]") && code.compareTo("20181") >= 0
                        && (onlyTerm == null || onlyTerm.equals(code))) selected.putIfAbsent(code, term);
            }
            if (selected.isEmpty()) throw new Failure("TERM_NOT_FOUND");
            var targets = mode == Mode.LATEST ? List.of(selected.lastEntry().getValue()) : selected.values();
            terms = targets.size();
            for (Option term : targets) {
                if (stop) return;
                publish("LISTS", term.code());
                List<Option> groups = query(p -> p.majors(term.code()));
                if (groups.isEmpty()) throw new Failure("MAJOR_LIST_EMPTY");
                var visited = new HashSet<String>();
                var names = new HashMap<String, String>();
                var codes = pending.computeIfAbsent(term.code(), key -> new LinkedHashMap<>());
                var added = new HashSet<String>();
                var changed = new HashSet<String>();
                int previousFailures = failures;
                for (Option major : groups) {
                    if (stop) return;
                    if (onlyMajor != null && !onlyMajor.equals(major.code())) continue;
                    if (!visited.add(major.code())) continue;
                    String scope = term.code() + "/" + major.code();
                    majors++;
                    publish("LISTS", scope);
                    List<Row> rows;
                    try {
                        rows = query(p -> p.courses(term.code(), major.code()));
                        validateRows(rows, names, codes);
                        var result = store.saveCourses(term, major, rows);
                        trackAssignments += result.assignments();
                        added.addAll(result.added());
                        changed.addAll(result.changed());
                    } catch (Failure e) {
                        if (!e.getMessage().startsWith("COURSE_")) throw e;
                        failure(scope, e);
                        continue;
                    }
                    savedMajors++;
                    for (Row row : rows) {
                        if (names.putIfAbsent(row.code(), row.name()) == null) courses++;
                        if (row.profile() && codes.putIfAbsent(row.code(), row.profileKey()) == null) profiles++;
                    }
                }
                // 일부 전공만 확인한 결과로 누락이나 폐지를 판단하지 않는다.
                if (onlyMajor == null && previousFailures == failures) {
                    var unseen = store.courseCodes(term.code());
                    unseen.removeAll(names.keySet());
                    unconfirmedCourses += unseen.size();
                }
                var keys = store.profileKeys(term.code());
                codes.forEach((code, key) -> {
                    if (keys.containsKey(code) && !keys.get(code).equals(key)) changed.add(code);
                });
                changed.removeAll(added);
                newCourses += added.size();
                changedCourses += changed.size();
            }
            if (majors == 0) throw new Failure("MAJOR_NOT_FOUND");
            if (courses == 0) throw new Failure("NO_COURSES");
        }

        private void validateRows(List<Row> rows, Map<String, String> names, Map<String, String> keys) {
            var localNames = new HashMap<String, String>();
            var localKeys = new HashMap<String, String>();
            for (Row row : rows) {
                String code = row.code();
                if (!row.name().equals(names.getOrDefault(code, row.name()))
                        || !row.name().equals(localNames.computeIfAbsent(code, k -> row.name()))) {
                    throw new Failure("COURSE_NAME_CONFLICT");
                }
                if (row.profile() && (!row.profileKey().equals(keys.getOrDefault(code, row.profileKey()))
                        || !row.profileKey().equals(localKeys.computeIfAbsent(code, k -> row.profileKey())))) {
                    throw new Failure("COURSE_PROFILE_CONFLICT");
                }
            }
        }

        private void readProfiles() {
            // 조회 키가 같은 프로파일은 여러 학기에 걸쳐서도 한 작업 안에서 한 번만 요청한다.
            record Source(String code, String key) {}
            Set<Source> refreshed = new HashSet<>();
            for (var group : pending.entrySet()) {
                if (stop) return;
                String term = group.getKey();
                Map<String, String> cached = refresh ? Map.of() : store.profileKeys(term);
                for (var entry : group.getValue().entrySet()) {
                    if (stop) return;
                    String code = entry.getKey();
                    String profileKey = entry.getValue();
                    Source source = new Source(code, profileKey);
                    if (profileKey.equals(cached.get(code))) {
                        cachedProfiles++;
                        continue;
                    }
                    String scope = term + "/" + code;
                    publish("PROFILES", scope);
                    if (!refresh || refreshed.contains(source)) {
                        var saved = store.reusableProfile(code, profileKey);
                        if (saved.isPresent()) {
                            store.saveProfile(term, code, profileKey, saved.get());
                            cachedProfiles++;
                            continue;
                        }
                    }
                    String json;
                    try {
                        json = query(p -> p.profile(profileKey));
                    } catch (Failure e) {
                        if (!e.getMessage().startsWith("PROFILE_")) throw e;
                        failure(scope, e);
                        continue;
                    }
                    store.saveProfile(term, code, profileKey, json);
                    if (refresh) refreshed.add(source);
                    savedProfiles++;
                }
            }
        }

        private <T> T query(Function<CurriculumPortal, T> read) {
            try {
                return read.apply(portal);
            } catch (Expired e) {
                closePortal();
                if (stop) throw e;
                portal = factory.open();
                return read.apply(portal);
            }
        }

        private void closePortal() {
            if (portal == null) return;
            try { portal.close(); }
            catch (RuntimeException ignored) { log.warn("교육과정 세션 종료 실패"); }
            finally { portal = null; }
        }

        private void failure(String scope, RuntimeException e) {
            // HTTP 오류 원문에는 폼, 세션, 응답 본문이 담길 수 있다.
            String reason = e instanceof Failure ? e.getMessage() : e.getClass().getSimpleName();
            String entry = (scope == null ? "login" : scope) + " " + reason;
            if (errors.size() < 20) errors.add(entry);
            failures++;
            log.warn("교육과정 수집 실패 {}", entry);
        }
    }
}
