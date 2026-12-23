package grit.guidance.domain.course.curriculum;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static grit.guidance.domain.course.curriculum.CurriculumPortal.Failure;

final class ProfileParser {
    private static final Pattern SEQ = Pattern.compile("[\"']?seq[\"']?\\s*:\\s*[\"'](\\d+)[\"']");
    private record Cell(boolean label, String text, int rowSpan, int colSpan, List<String> checked) {}
    private record Section(String heading, List<List<Cell>> rows) {}

    // 표 구성과 병합 셀 수가 학기별로 달라 원래 행 구조와 자주 사용하는 항목을 함께 보존한다.
    static String parse(ObjectMapper mapper, String html, String code,
                        Function<String, Map<String, List<Map<String, String>>>> assessments) {
        var doc = Jsoup.parse(html);
        var title = doc.selectFirst("h2:matches((?i)교과목\\s*profile)");
        if (title == null || !doc.select("table").text().contains(code)) throw new Failure("PROFILE_MISMATCH");

        String info = doc.select("li").stream().map(Element::text)
                .filter(t -> t.contains("적용학기") || t.contains("학과(전공)")).findFirst().orElse("");
        var sections = new ArrayList<Section>();
        var fields = new LinkedHashMap<String, String>();
        for (var table : doc.select("table")) {
            var rows = new ArrayList<List<Cell>>();
            for (var tr : table.select("tr")) {
                if (tr.closest("table") != table) continue;
                var cells = tr.children().stream().filter(el -> el.is("th,td")).map(ProfileParser::cell).toList();
                if (cells.isEmpty()) continue;
                rows.add(cells);
                String label = cells.getFirst().text();
                if (cells.size() > 1 && (label.equals("국문명") || label.equals("영문명")
                        || (cells.size() == 2 && cells.getFirst().label() && !label.isBlank()))) {
                    fields.put(label, cells.get(1).text());
                }
            }
            if (rows.isEmpty()) continue;
            String heading = join(rows.getFirst());
            sections.add(new Section(heading, rows));
            if (heading.matches("1\\s*\\..*교과목\\s*학습\\s*목표.*")) {
                fields.put("학습목표", rows.stream().skip(1).map(ProfileParser::join).collect(Collectors.joining("\n")));
            }
        }
        if (sections.isEmpty()) throw new Failure("PROFILE_TABLES_MISSING");
        Map<String, List<Map<String, String>>> grids = Map.of();
        if (doc.selectFirst("#st_bunban") != null) {
            var seq = SEQ.matcher(html);
            if (!seq.find()) throw new Failure("PROFILE_SEQUENCE_MISSING");
            grids = assessments.apply(seq.group(1));
        }
        try {
            return mapper.writeValueAsString(Map.of("title", title.text(), "info", info,
                    "fields", fields, "sections", sections, "assessments", grids));
        } catch (JsonProcessingException e) {
            throw new Failure("PROFILE_JSON_ERROR");
        }
    }

    private static String join(List<Cell> row) {
        return row.stream().map(Cell::text).collect(Collectors.joining(" "));
    }

    private static Cell cell(Element cell) {
        var checked = cell.select("input[checked],option[selected]").stream()
                .map(e -> e.parent() != null && e.parent().is("label") ? e.parent().text() : e.val()).toList();
        String text = cell.wholeText().replace('\u00a0', ' ').replaceAll("[\\t ]+", " ")
                .replaceAll("\\s*\\R\\s*", "\n").strip();
        return new Cell(cell.is("th"), text, span(cell, "rowspan"), span(cell, "colspan"), checked);
    }

    private static int span(Element element, String key) {
        String value = element.attr(key);
        return value.matches("[0-9]{1,5}") ? Integer.parseInt(value) : 1;
    }
}
