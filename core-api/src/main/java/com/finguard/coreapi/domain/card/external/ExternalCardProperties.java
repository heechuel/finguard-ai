package com.finguard.coreapi.domain.card.external;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 외부 카드사(mock-card-server) 연동 설정 프로퍼티.
 */
@ConfigurationProperties(prefix = "finguard.external")
public record ExternalCardProperties(
        String mockCardBaseUrl,
        int syncPageSize,
        int syncOverlapSeconds
) {
    public ExternalCardProperties {
        if (syncPageSize <= 0) {
            syncPageSize = 100;
        }
        if (syncOverlapSeconds < 0) {
            syncOverlapSeconds = 300;
        }
    }
}
