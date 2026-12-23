package grit.guidance.domain.course.curriculum;

import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static grit.guidance.domain.course.curriculum.CurriculumImportService.Status;
import static grit.guidance.domain.course.curriculum.CurriculumImportService.Mode;

@RestController
@RequestMapping("/api/admin/courses/curriculum")
@RequiredArgsConstructor
public class CurriculumController {
    private static final String KEY = "X-Curriculum-Key";
    private final CurriculumSettings settings;
    private final CurriculumImportService service;
    private final CurriculumStore store;

    private void authorize(String key) {
        if (!settings.authorize(key)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @PostMapping(value = "/import/all", params = {"!term", "!major"})
    public ResponseEntity<Status> all(@RequestHeader(value = KEY, required = false) String key,
                                      @RequestParam(defaultValue = "false") boolean refreshProfiles) {
        return submit(key, Mode.ALL, null, null, refreshProfiles);
    }

    @PostMapping(value = "/import/latest", params = {"!term", "!major"})
    public ResponseEntity<Status> latest(@RequestHeader(value = KEY, required = false) String key,
                                         @RequestParam(defaultValue = "false") boolean refreshProfiles) {
        return submit(key, Mode.LATEST, null, null, refreshProfiles);
    }

    // 기존 호출과 특정 학기·전공 재수집을 지원한다.
    @PostMapping("/import")
    public ResponseEntity<Status> start(@RequestHeader(value = KEY, required = false) String key,
                                        @RequestParam(required = false) String term,
                                        @RequestParam(required = false) String major,
                                        @RequestParam(defaultValue = "false") boolean refreshProfiles) {
        Mode mode = term == null && major == null ? Mode.ALL : Mode.FILTERED;
        return submit(key, mode, term, major, refreshProfiles);
    }

    private ResponseEntity<Status> submit(String key, Mode mode, String term, String major, boolean refreshProfiles) {
        authorize(key);
        if (term != null && (!term.matches("[0-9]{4}[1-4]") || term.compareTo("20181") < 0)
                || major != null && !major.matches("[A-Za-z0-9_-]{1,40}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        try {
            settings.account();
            settings.password();
        } catch (CurriculumPortal.Failure missing) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, missing.getMessage());
        }
        return service.start(mode, term, major, refreshProfiles)
                .map(s -> ResponseEntity.accepted().body(s))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.CONFLICT).body(service.status()));
    }

    @GetMapping("/import")
    public Status status(@RequestHeader(value = KEY, required = false) String key) {
        authorize(key);
        return service.status();
    }

    @DeleteMapping("/import")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void cancel(@RequestHeader(value = KEY, required = false) String key) {
        authorize(key);
        service.cancel();
    }

    @GetMapping
    public List<CurriculumCourse> courses(@RequestHeader(value = KEY, required = false) String key,
                                          @RequestParam String term,
                                          @RequestParam(required = false) String major,
                                          @RequestParam(required = false) String code) {
        authorize(key);
        return store.courses(term, major, code);
    }

    @GetMapping(value = "/profile", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> profile(@RequestHeader(value = KEY, required = false) String key,
                                           @RequestParam String term, @RequestParam String code) {
        authorize(key);
        return ResponseEntity.of(store.profile(term, code));
    }
}
