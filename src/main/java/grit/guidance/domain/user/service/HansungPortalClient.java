package grit.guidance.domain.user.service;

import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.cookie.BasicCookieStore;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

@Component
public class HansungPortalClient {
    RestTemplate createRestTemplate() {
        return new RestTemplate(createRequestFactory());
    }

    public HttpComponentsClientHttpRequestFactory createRequestFactory() {
        var httpClient = HttpClientBuilder.create()
                .setDefaultCookieStore(new BasicCookieStore())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/108.0.0.0 Safari/537.36")
                .build();

        var factory = new HttpComponentsClientHttpRequestFactory(httpClient);
        factory.setConnectTimeout(java.time.Duration.ofSeconds(5));
        factory.setReadTimeout(java.time.Duration.ofSeconds(12));
        return factory;
    }
}
