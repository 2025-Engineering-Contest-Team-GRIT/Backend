package grit.guidance.domain.user.service;

import grit.guidance.domain.graduation.entity.PortalGraduation;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

final class GraduationPortal {
    private GraduationPortal() {}
    static final String REQUIREMENTS = "/jsp_21/student/graduation/graduation_requirement.jsp";
    static final String ASSESSMENT = "/jsp_21/student/graduation/joluprequire_track.jsp";
    private static final Pattern DATE = Pattern.compile("(20\\d{2})[./-](\\d{1,2})[./-](\\d{1,2})\\.?");

    static PortalGraduation parse(List<String> tracks, Document requirements, Document assessment) {
        if (!hasTitle(requirements, "졸업요건")) requirements = null;
        if (!hasTitle(assessment, "졸업(가)사정결과조회")) assessment = null;
        String first = tracks.isEmpty() ? null : tracks.getFirst();
        String second = tracks.size() < 2 ? null : tracks.get(1);
        boolean ambiguous = second != null && first != null && compact(first).equals(compact(second));
        return new PortalGraduation(points(cell(assessment,"비교과포인트")),
                date(cell(assessment,"졸업사정일자")),
                first, ambiguous ? null : outcome(requirements, assessment, first, 1),
                second, ambiguous ? null : outcome(requirements, assessment, second, 2), System.currentTimeMillis());
    }

    private static String compact(String value) {
        return value.replaceAll("[\\s\\u00a0]+", "");
    }

    private static boolean hasTitle(Document doc, String title) {
        return doc != null && doc.select("h2.objHeading_h2").stream()
                .anyMatch(e -> compact(e.text()).startsWith(title));
    }

    // 가사정표에는 동일한 이름의 제목과 실제 값이 함께 있다. 값 셀 하나만 사용한다.
    private static String cell(Document doc, String label) {
        if (doc == null) return "";
        var matches = doc.select("td[data-th]").stream()
                .filter(td -> compact(td.attr("data-th")).equals(label)).toList();
        return matches.size() == 1 ? matches.getFirst().text().strip() : "";
    }

    private static Integer points(String raw) {
        String number = raw.replaceFirst("(?i)\\s*(?:P|점|포인트)$", "");
        if (!number.matches("\\d{1,6}|\\d{1,3},\\d{3}")) return null;
        return Integer.valueOf(number.replace(",",""));
    }

    private static String date(String raw) {
        var m = DATE.matcher(compact(raw));
        if (!m.matches()) return null;
        try {
            return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3))).toString();
        } catch (DateTimeException ignored) {
            return null;
        }
    }

    private static boolean pass(String result) {
        return Set.of("합격","통과","충족","O","○","인증").contains(result);
    }

    private static String outcome(Document requirements, Document assessment, String name, int index) {
        if (name == null || name.isBlank()) return null;
        if (requirements == null) return assessmentPass(assessment,name,index) ? "ASSESSED" : null;
        var headers = requirements.select("table.evidence-wide tr").stream()
                .filter(row -> row.select("th").stream()
                        .anyMatch(h -> compact(h.text()).equals("졸업요건합격여부"))).toList();
        if (headers.isEmpty()) return assessmentPass(assessment,name,index) ? "ASSESSED" : null;
        if (headers.size() > 1) return null;
        var header = headers.getFirst();
        var labels = header.children().stream().map(h -> compact(h.text())).toList();
        int major = labels.indexOf("트랙(학과)");
        int decision = labels.indexOf("졸업요건합격여부");
        if (major < 0 || labels.lastIndexOf("트랙(학과)") != major
                || labels.lastIndexOf("졸업요건합격여부") != decision) return null;
        var rows = header.closest("table").select("tr").stream()
                .filter(row -> row.childrenSize() == labels.size() && row.child(major).is("td")
                        && compact(row.child(major).text()).equals(compact(name))).toList();
        if (rows.size() != 1) return null;
        // 업로드 여부, 증빙 승인, 졸업요건 설명은 전공별 합격 결과가 아니다.
        String value = compact(rows.getFirst().child(decision).text());
        if (pass(value)) return "PASS";
        if (!value.isBlank() && !value.equals("-")) return "PENDING";
        return assessmentPass(assessment, name, index) ? "ASSESSED" : "PENDING";
    }

    // 가사정의 X는 미입력 기본값일 수 있다. 현재 전공과 구분까지 맞는 합격만 반영한다.
    private static boolean assessmentPass(Document doc, String name, int index) {
        if (!pass(cell(doc,"졸업요건합격여부("+index+"트랙)"))) return false;
        var rows = doc.select("td[data-th=전공명]").stream()
                .filter(td -> compact(td.text()).equals(compact(name))).toList();
        if (rows.size() != 1) return false;
        Element row = rows.getFirst().closest("tr");
        if (row == null) return false;
        var kind = row.select("td[data-th=구분]");
        return kind.size() == 1 && compact(kind.text()).matches("제?"+index+"(트랙|전공)");
    }
}
