package com.finguard.coreapi.global.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 문자열의 UTF-8 인코딩 바이트 길이가 지정된 상한 이하인지 검증하는 Bean Validation 제약.
 * BCrypt 72바이트 상한처럼 문자 수(UTF-16)가 아닌 UTF-8 바이트 길이가 보안 경계인 입력값에 사용한다.
 */
@Documented
@Constraint(validatedBy = MaxUtf8BytesValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface MaxUtf8Bytes {

    int max();

    String message() default "UTF-8 기준 최대 {max}바이트 이하이어야 합니다.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
