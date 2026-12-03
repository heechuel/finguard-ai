package com.finguard.mockcard.exception;

import java.time.Instant;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * Mock 카드사 API 예외.
 */
@Getter
public class MockCardException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public MockCardException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public record MockErrorResponse(
            String code,
            String message,
            Instant timestamp
    ) {
        public static MockErrorResponse of(String code, String message) {
            return new MockErrorResponse(code, message, Instant.now());
        }
    }
}
