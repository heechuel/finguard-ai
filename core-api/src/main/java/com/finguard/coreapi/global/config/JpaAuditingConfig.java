package com.finguard.coreapi.global.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

/**
 * JPA Auditing 활성화 설정.
 * {@code @SpringBootApplication}과 분리하여 {@code @WebMvcTest} 등 웹 슬라이스 테스트 시
 * JPA 메타모델 빈 부재로 인한 컨텍스트 로딩 실패를 방지한다.
 */
@Configuration
@EnableJpaAuditing
public class JpaAuditingConfig {
}
