package com.finguard.mockcard.exception;

import com.finguard.mockcard.exception.MockCardException.MockErrorResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Mock 카드사 전역 예외 처리기.
 */
@Slf4j
@RestControllerAdvice
public class MockExceptionHandler {

    @ExceptionHandler(MockCardException.class)
    public ResponseEntity<MockErrorResponse> handleMockCardException(MockCardException ex) {
        return ResponseEntity
                .status(ex.getStatus())
                .body(MockErrorResponse.of(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<MockErrorResponse> handleMissingHeader(MissingRequestHeaderException ex) {
        return ResponseEntity
                .status(HttpStatus.UNAUTHORIZED)
                .body(MockErrorResponse.of("MOCK_TOKEN_REQUIRED", "필수 인증 헤더가 누락되었습니다: " + ex.getHeaderName()));
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class,
            IllegalArgumentException.class
    })
    public ResponseEntity<MockErrorResponse> handleBadRequest(Exception ex) {
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(MockErrorResponse.of("MOCK_BAD_REQUEST", "요청 파라미터가 올바르지 않습니다."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<MockErrorResponse> handleUnexpected(Exception ex) {
        log.error("Mock 카드사 서버 내부 오류", ex);
        return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(MockErrorResponse.of("MOCK_INTERNAL_ERROR", "외부 카드사 서버 내부 오류가 발생했습니다."));
    }
}
