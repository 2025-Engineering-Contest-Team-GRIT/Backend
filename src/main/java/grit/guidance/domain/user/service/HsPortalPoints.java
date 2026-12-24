package grit.guidance.domain.user.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** 본인이 인증한 요청에서만 사용한다. 공개 모집 공고 수집과 세션을 공유하지 않는다. */
@Component
@RequiredArgsConstructor
final class HsPortalPoints {
    private static final String ROOT = "https://hsportal.hansung.ac.kr";
    private static final String PAGE = ROOT + "/ko/mypage/point";
    private static final String LOGIN = ROOT + "/ko/process/member/login";
    private static final String LOGOUT = ROOT + "/ko/process/member/logout";
    private static final String LOGIN_FORM = "form#iModuleErrorForm";

    private final ObjectMapper mapper;
    private final HansungPortalClient clients;

    record Reading(Integer value, String state) {
        @Override public String toString() { return "Reading[private]"; }
    }
    private static final Reading UNAVAILABLE = new Reading(null,"UNAVAILABLE");

    Reading fetch(String studentId, String password) {
        // 별도 쿠키 저장소를 요청마다 만들고 리다이렉트와 자동 재시도는 허용하지 않는다.
        var factory = clients.createRequestFactory();
        try {
            factory.setConnectTimeout(Duration.ofSeconds(2));
            factory.setReadTimeout(Duration.ofSeconds(4));
            return query(new RestTemplate(factory), studentId, password);
        } finally {
            try { factory.destroy(); } catch (Exception ignored) { }
        }
    }

    Reading query(RestTemplate client, String studentId, String password) {
        boolean authenticated = false;
        try {
            var entry = Jsoup.parse(page(client));
            if (entry.select(LOGIN_FORM).size() != 1
                    || entry.selectFirst(LOGIN_FORM+" input[name=email]") == null
                    || entry.selectFirst(LOGIN_FORM+" input[name=password]") == null) return UNAVAILABLE;

            String body = "email=" + URLEncoder.encode(studentId, StandardCharsets.UTF_8)
                    + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8);
            var result = mapper.readTree(post(client, LOGIN, body));
            if (result == null) return UNAVAILABLE;
            if ("DUPLICATED".equals(result.path("code").asText())) return new Reading(null, "DUPLICATED");
            authenticated = result.path("success").isBoolean() && result.path("success").asBoolean();
            if (!authenticated) return UNAVAILABLE;

            Integer points = parse(page(client));
            return points == null ? UNAVAILABLE : new Reading(points, "OK");
        } catch (IOException | RuntimeException ignored) {
            // 예외 본문에 포함될 수 있는 로그인 정보와 개인 페이지를 로그에 남기지 않는다.
            return UNAVAILABLE;
        } finally {
            if (authenticated) {
                try { post(client, LOGOUT, ""); } catch (RuntimeException ignored) { }
            }
        }
    }

    private static String page(RestTemplate client) {
        return new String(content(client.getForEntity(PAGE, byte[].class)), StandardCharsets.UTF_8);
    }

    private static byte[] post(RestTemplate client, String url, String body) {
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.ORIGIN, ROOT);
        headers.set(HttpHeaders.REFERER, PAGE);
        headers.set("X-Requested-With", "XMLHttpRequest");
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        var request = new HttpEntity<>(body.getBytes(StandardCharsets.UTF_8), headers);
        return content(client.postForEntity(url, request, byte[].class));
    }

    private static byte[] content(ResponseEntity<byte[]> response) {
        if (!response.getStatusCode().is2xxSuccessful() || !response.hasBody())
            throw new IllegalStateException("HS포털 응답 확인 불가");
        return response.getBody();
    }

    static Integer parse(String html) {
        var doc = Jsoup.parse(html);
        if (doc.selectFirst(LOGIN_FORM) != null) return null;
        // 학기별 지급액, 이월액, 보유액을 합산하면 학교의 인정 한도와 달라질 수 있다.
        var labels = doc.select("div.mileage li > span").stream()
                .filter(el -> el.text().replaceAll("[\\s\\u00a0]+", "").equals("졸업인정비교과포인트"))
                .toList();
        if (labels.size() != 1) return null;
        var amounts = labels.getFirst().parent().children().select("p.point");
        if (amounts.size() != 1) return null;
        String raw = amounts.getFirst().text().strip().replaceFirst("(?i)\\s*(?:P|점|포인트)$", "");
        if (!raw.matches("(?:\\d{1,6}|\\d{1,3},\\d{3})(?:\\.0+)?")) return null;
        return Integer.valueOf(raw.replace(",", "").replaceFirst("\\.0+$", ""));
    }
}
