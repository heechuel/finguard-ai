package com.finguard.coreapi.global.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * FinGuard AI 표준 오류 코드 및 HTTP 상태 매핑.
 */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    // 공통
    INVALID_INPUT_VALUE(HttpStatus.BAD_REQUEST, "COMMON_400", "입력값이 올바르지 않습니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "COMMON_405", "지원하지 않는 HTTP 메서드입니다."),
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "COMMON_500", "서버 내부 오류가 발생했습니다."),

    // 인증·인가
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "AUTH_401", "인증이 필요합니다."),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH_INVALID_TOKEN", "유효하지 않은 토큰입니다."),
    EXPIRED_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH_EXPIRED_TOKEN", "만료된 토큰입니다."),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH_INVALID_REFRESH_TOKEN", "유효하지 않거나 만료된 리프레시 토큰입니다."),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "AUTH_INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않습니다."),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "AUTH_403", "접근 권한이 없습니다."),

    // 회원
    DUPLICATE_EMAIL(HttpStatus.CONFLICT, "USER_DUPLICATE_EMAIL", "이미 사용 중인 이메일입니다."),
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "회원을 찾을 수 없습니다."),
    USER_INACTIVE(HttpStatus.FORBIDDEN, "USER_INACTIVE", "비활성화되었거나 탈퇴한 계정입니다."),

    // 보안·암호화
    CRYPTO_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "CRYPTO_500", "암복호화 처리 중 오류가 발생했습니다."),

    // 카드 연동·증분 동기화
    CARD_CONNECTION_NOT_FOUND(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "연동된 카드 정보를 찾을 수 없습니다."),
    DUPLICATE_CARD_CONNECTION(HttpStatus.CONFLICT, "CARD_DUPLICATE_CONNECTION", "이미 연동된 카드입니다."),
    CARD_CONNECTION_DISCONNECTED(HttpStatus.BAD_REQUEST, "CARD_DISCONNECTED", "연동 해지된 카드는 동기화할 수 없습니다."),
    INVALID_CARD_TOKEN(HttpStatus.BAD_REQUEST, "CARD_INVALID_TOKEN", "카드사 인증에 실패했습니다. 카드 식별 토큰을 확인해주세요."),
    EXTERNAL_CARD_API_ERROR(HttpStatus.BAD_GATEWAY, "CARD_EXTERNAL_API_ERROR", "외부 카드사 연동 중 일시적 오류가 발생했습니다."),
    EXTERNAL_CARD_CIRCUIT_OPEN(HttpStatus.SERVICE_UNAVAILABLE, "CARD_CIRCUIT_OPEN", "외부 카드사 장애가 감지되어 요청이 일시 차단되었습니다. 잠시 후 다시 시도해주세요."),
    EXTERNAL_CARD_BULKHEAD_FULL(HttpStatus.SERVICE_UNAVAILABLE, "CARD_BULKHEAD_FULL", "외부 카드사 동시 요청 한도를 초과했습니다. 잠시 후 다시 시도해주세요."),
    EXTERNAL_CARD_USER_CONCURRENCY_LIMIT(HttpStatus.TOO_MANY_REQUESTS, "CARD_USER_CONCURRENCY_LIMIT", "사용자당 외부 카드사 동시 요청 한도를 초과했습니다. 잠시 후 다시 시도해주세요."),
    CARD_SYNC_IN_PROGRESS(HttpStatus.CONFLICT, "CARD_SYNC_IN_PROGRESS", "해당 카드의 거래내역 동기화가 이미 진행 중입니다. 잠시 후 다시 시도해주세요."),
    UNSUPPORTED_CARD_COMPANY(HttpStatus.BAD_REQUEST, "CARD_UNSUPPORTED_COMPANY", "지원하지 않는 카드사입니다."),

    // 예산·알림
    BUDGET_NOT_FOUND(HttpStatus.NOT_FOUND, "BUDGET_NOT_FOUND", "예산 정보를 찾을 수 없습니다."),
    ALERT_NOT_FOUND(HttpStatus.NOT_FOUND, "ALERT_NOT_FOUND", "알림 정보를 찾을 수 없습니다.");

    private final HttpStatus status;
    private final String code;
    private final String message;
}
