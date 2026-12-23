package grit.guidance.domain.course.curriculum;

import java.util.List;

/** 각 작업은 독립적인 로그인 세션을 사용한다. */
interface CurriculumPortal extends AutoCloseable {
    record Option(String code, String label) {}
    record Row(String code, String name, String profileKey, String grade, String category,
               String credits, String type, String theory, String practice, String teaching,
               String capstone, String operation) {
        boolean profile() { return profileKey != null; }
    }

    List<Option> terms();
    List<Option> majors(String term);
    List<Row> courses(String term, String major);
    String profile(String profileKey);
    void close();

    interface Factory {
        CurriculumPortal open();
    }

    class Failure extends RuntimeException {
        Failure(String reason) { super(reason); }
    }

    class Expired extends Failure {
        Expired() { super("SESSION_EXPIRED"); }
    }
}
