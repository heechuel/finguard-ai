package com.finguard.coreapi.global.crypto;

import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import com.finguard.coreapi.global.security.SecurityProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/**
 * AES-256-GCM 암복호화 및 HMAC-SHA256 결정론적 지문(fingerprint) 생성 서비스.
 * 카드 식별 토큰 등 민감 정보 평문은 어떠한 경우에도 로그나 예외 메시지에 포함하지 않는다.
 */
@Service
public class AesCryptoService {

    private static final String AES_GCM_ALGORITHM = "AES/GCM/NoPadding";
    private static final String HMAC_SHA256_ALGORITHM = "HmacSHA256";
    private static final int AES_256_KEY_LENGTH_BYTES = 32;
    private static final int GCM_IV_LENGTH_BYTES = 12;
    private static final int GCM_TAG_LENGTH_BITS = 128;

    private final SecretKey aesKey;
    private final SecretKey hmacKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public AesCryptoService(SecurityProperties securityProperties) {
        byte[] keyBytes = decodeAndValidateKey(securityProperties.aesMasterKey());
        this.aesKey = new SecretKeySpec(keyBytes, "AES");
        this.hmacKey = new SecretKeySpec(keyBytes, HMAC_SHA256_ALGORITHM);
    }

    /**
     * 평문을 AES-256-GCM(12바이트 랜덤 IV + 128비트 인증 태그)으로 암호화해 Base64 문자열로 반환한다.
     */
    public String encrypt(String plainText) {
        if (plainText == null || plainText.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "암호화 대상 값이 비어 있습니다.");
        }
        try {
            byte[] iv = new byte[GCM_IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(AES_GCM_ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

            ByteBuffer buffer = ByteBuffer.allocate(iv.length + cipherBytes.length);
            buffer.put(iv);
            buffer.put(cipherBytes);
            return Base64.getEncoder().encodeToString(buffer.array());
        } catch (GeneralSecurityException ex) {
            throw new BusinessException(ErrorCode.CRYPTO_ERROR, ex);
        }
    }

    /**
     * Base64 인코딩된 AES-256-GCM 암호문([IV || CIPHERTEXT+TAG])을 검증 후 복호화한다.
     */
    public String decrypt(String encryptedBase64) {
        if (encryptedBase64 == null || encryptedBase64.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "복호화 대상 값이 비어 있습니다.");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(encryptedBase64);
            if (decoded.length <= GCM_IV_LENGTH_BYTES) {
                throw new BusinessException(ErrorCode.CRYPTO_ERROR);
            }

            byte[] iv = new byte[GCM_IV_LENGTH_BYTES];
            byte[] cipherBytes = new byte[decoded.length - GCM_IV_LENGTH_BYTES];
            System.arraycopy(decoded, 0, iv, 0, GCM_IV_LENGTH_BYTES);
            System.arraycopy(decoded, GCM_IV_LENGTH_BYTES, cipherBytes, 0, cipherBytes.length);

            Cipher cipher = Cipher.getInstance(AES_GCM_ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv));
            byte[] plainBytes = cipher.doFinal(cipherBytes);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            throw new BusinessException(ErrorCode.CRYPTO_ERROR, ex);
        }
    }

    /**
     * 동일 평문에 대해 항상 같은 64자리 Hex 지문을 생성한다 (DB UNIQUE 중복 방지 및 Redis 토큰 해시 비교용).
     * 서버 비밀키 기반 HMAC-SHA256을 사용해 단순 SHA-256 대비 사전 공격을 방어한다.
     */
    public String fingerprint(String plainText) {
        if (plainText == null || plainText.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "지문 생성 대상 값이 비어 있습니다.");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256_ALGORITHM);
            mac.init(hmacKey);
            byte[] digest = mac.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new BusinessException(ErrorCode.CRYPTO_ERROR, ex);
        }
    }

    private static byte[] decodeAndValidateKey(String base64Key) {
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(base64Key);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("AES 마스터 키는 올바른 Base64 형식이어야 합니다.", ex);
        }
        if (keyBytes.length != AES_256_KEY_LENGTH_BYTES) {
            throw new IllegalStateException(
                    "AES-256 마스터 키는 정확히 32바이트여야 합니다. 현재 길이: " + keyBytes.length
            );
        }
        return keyBytes;
    }
}
