package com.finguard.coreapi.global.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.finguard.coreapi.global.error.ErrorResponse;
import java.time.Instant;
import lombok.Getter;

/**
 * 모든 REST API 응답을 일관된 구조로 감싸는 공통 응답 래퍼.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ApiResponse<T> {

    private final boolean success;
    private final T data;
    private final ErrorResponse error;
    private final Instant timestamp;

    private ApiResponse(boolean success, T data, ErrorResponse error) {
        this.success = success;
        this.data = data;
        this.error = error;
        this.timestamp = Instant.now();
    }

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, data, null);
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(true, null, null);
    }

    public static ApiResponse<Void> fail(ErrorResponse error) {
        return new ApiResponse<>(false, null, error);
    }
}
