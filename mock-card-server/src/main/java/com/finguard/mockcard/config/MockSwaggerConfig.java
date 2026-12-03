package com.finguard.mockcard.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Mock 카드사 서버 Swagger UI(OpenAPI 3) 문서 설정.
 */
@Configuration
public class MockSwaggerConfig {

    @Bean
    public OpenAPI mockCardOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("FinGuard AI Mock Card Server API")
                        .version("v1")
                        .description("인메모리(ConcurrentHashMap) 기반 Mock 카드사 A/B 외부 연동 시뮬레이터"));
    }
}
