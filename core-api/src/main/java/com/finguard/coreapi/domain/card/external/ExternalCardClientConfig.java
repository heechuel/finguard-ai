package com.finguard.coreapi.domain.card.external;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * 외부 카드사 HTTP 호출용 Spring {@link RestClient} 구성.
 * 1주차 가드레일에 따라 Resilience4j(CircuitBreaker/Timeout/Bulkhead)는 3주차 Before 실험 이후 적용한다.
 */
@Configuration
@EnableConfigurationProperties(ExternalCardProperties.class)
public class ExternalCardClientConfig {

    @Bean
    public RestClient mockCardRestClient(RestClient.Builder builder, ExternalCardProperties properties) {
        return builder
                .baseUrl(properties.mockCardBaseUrl())
                .build();
    }
}
