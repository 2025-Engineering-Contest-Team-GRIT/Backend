package grit.guidance.domain.roadmap.planner;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.course.curriculum.CurriculumStore;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.*;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Service
@RequiredArgsConstructor
public class PlannerCatalog {
    private final CurriculumStore store;
    private final ObjectMapper mapper;

    public record Row(int semester, String major, String label, String code, String name, String category,
                      int credits, int grade, boolean active, List<String> prior, String choice, String hint) {}
    public record Catalog(String year, Set<String> years, List<Row> rows, Map<Integer,String> sources) {}

    private <T> List<T> read(String name, TypeReference<List<T>> type) throws IOException {
        var resource = new ClassPathResource("planner/" + name + ".json");
        if (!resource.exists()) return List.of();
        try (var in = resource.getInputStream()) {
            return mapper.readValue(in, type);
        }
    }

    List<JsonNode> activities() throws IOException {
        return read("activities", new TypeReference<>() {});
    }

    private static int number(String input) {
        return input != null && input.matches("[0-9]{1,2}") ? Integer.parseInt(input) : 0;
    }

    // DB에 수집된 학기는 그 학기 전체를 우선한다. 다른 연도의 선수정보를 이식하지 않는다.
    @Transactional(readOnly = true)
    public Catalog load(String requested) throws IOException {
        var years = new TreeSet<String>(Comparator.reverseOrder());
        years.addAll(read("years", new TypeReference<>() {}));
        var terms = store.terms();
        terms.stream().filter(t -> t.matches("20[0-9]{2}[12]")).forEach(t -> years.add(t.substring(0,4)));
        String year = requested == null || requested.isBlank() ? (years.isEmpty() ? "" : years.first()) : requested;
        if (year.isEmpty()) return new Catalog("", years, List.of(), Map.of());
        if (!year.matches("20[0-9]{2}") || !years.contains(year)) throw new ResponseStatusException(BAD_REQUEST);
        List<Row> snapshot = read(year, new TypeReference<>() {});
        var rows = new ArrayList<Row>();
        var sources = new LinkedHashMap<Integer,String>();
        record Key(int semester, String major, String code, String category) {}
        var evidence = new HashMap<Key,Row>();
        for (Row row : snapshot) {
            if (terms.contains(year + row.semester())) {
                evidence.put(new Key(row.semester(), row.major(), row.code(), row.category()), row);
            } else {
                rows.add(row);
                sources.put(row.semester(), "보관본");
            }
        }
        for (int sem = 1; sem <= 2; sem++) {
            String term = year + sem;
            if (!terms.contains(term)) continue;
            sources.put(sem, "수집 DB");
            for (var course : store.courses(term, null, null)) {
                for (var t : course.getTracks()) {
                    Row saved = evidence.get(new Key(sem, t.getMajorCode(), course.getCourseCode(), t.getCategory()));
                    boolean matched = saved != null && saved.name().equals(course.getCourseName());
                    rows.add(new Row(sem, t.getMajorCode(), t.getMajorName().replaceFirst("^\\[[^]]+\\]\\s*", ""),
                            course.getCourseCode(), course.getCourseName(), t.getCategory(),
                            number(t.getCredits()), number(t.getGrade()), "운영".equals(t.getOperation()),
                            matched ? saved.prior() : List.of(), matched ? saved.choice() : "",
                            matched ? saved.hint() : ""));
                }
            }
        }
        return new Catalog(year, years, rows, sources);
    }
}
