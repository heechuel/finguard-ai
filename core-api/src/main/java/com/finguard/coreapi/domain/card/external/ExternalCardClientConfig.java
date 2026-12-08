package com.finguard.coreapi.domain.card.external;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 외부 카드사 HTTP 호출용 Spring {@link RestClient} 구성.
 * Connect/Read Timeout을 명시해 외부 카드사 지연이 애플리케이션 워커 스레드 고갈로 번지는 것을 차단한다.
 */
@Configuration
@EnableConfigurationProperties(ExternalCardProperties.class)
public class ExternalCardClientConfig {

    @Bean
    public RestClient mockCardRestClient(RestClient.Builder builder, ExternalCardProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.connectTimeoutMs()))
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMillis(properties.readTimeoutMs()));

        return builder
                .baseUrl(properties.mockCardBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }
}
