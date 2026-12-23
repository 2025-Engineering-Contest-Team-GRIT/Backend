package grit.guidance.domain.course.curriculum;

import io.github.cdimascio.dotenv.Dotenv;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
final class CurriculumSettings {
    private final Dotenv env = Dotenv.configure().ignoreIfMissing().load();

    boolean authorize(String supplied) {
        String key = env.get("CURRICULUM_ADMIN_KEY");
        return key != null && !key.isBlank() && supplied != null
                && MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),
                                         supplied.getBytes(StandardCharsets.UTF_8));
    }

    String account() { return required("HANSUNG_ID"); }
    String password() { return required("HANSUNG_PW"); }

    private String required(String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) throw new CurriculumPortal.Failure("MISSING_" + name);
        return value;
    }
}
