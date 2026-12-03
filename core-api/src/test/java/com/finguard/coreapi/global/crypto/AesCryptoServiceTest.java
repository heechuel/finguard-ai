package com.finguard.coreapi.global.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import com.finguard.coreapi.global.security.SecurityProperties;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AesCryptoServiceTest {

    // 테스트 전용 32바이트 Base64 키
    private static final String TEST_32BYTE_KEY =
            Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());

    private final AesCryptoService cryptoService = new AesCryptoService(
            new SecurityProperties(TEST_32BYTE_KEY, 1_800_000L, 604_800_000L, TEST_32BYTE_KEY)
    );

    @Test
    @DisplayName("AES-256-GCM 암호화 후 복호화하면 원문이 복원되고, 랜덤 IV로 매번 다른 암호문이 생성된다")
    void encryptAndDecryptWithRandomIv() {
        String plainToken = "card-token-secret-99887766";

        String encrypted1 = cryptoService.encrypt(plainToken);
        String encrypted2 = cryptoService.encrypt(plainToken);

        assertThat(encrypted1).isNotEqualTo(plainToken);
        assertThat(encrypted1).isNotEqualTo(encrypted2);
        assertThat(cryptoService.decrypt(encrypted1)).isEqualTo(plainToken);
        assertThat(cryptoService.decrypt(encrypted2)).isEqualTo(plainToken);
    }

    @Test
    @DisplayName("암호문이 1비트라도 변조되면 GCM 인증 태그 검증에서 CRYPTO_ERROR가 발생한다")
    void tamperedCiphertextFailsAuthentication() {
        String encrypted = cryptoService.encrypt("card-token-secret-12345");
        byte[] bytes = Base64.getDecoder().decode(encrypted);
        bytes[bytes.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(bytes);

        assertThatThrownBy(() -> cryptoService.decrypt(tampered))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CRYPTO_ERROR);
    }

    @Test
    @DisplayName("HMAC-SHA256 fingerprint는 동일 입력에 대해 항상 같은 64자리 Hex 문자열을 반환한다")
    void fingerprintIsDeterministicAnd64HexChars() {
        String fp1 = cryptoService.fingerprint("card-token-A");
        String fp2 = cryptoService.fingerprint("card-token-A");
        String fpOther = cryptoService.fingerprint("card-token-B");

        assertThat(fp1).hasSize(64).matches("^[0-9a-f]{64}$");
        assertThat(fp1).isEqualTo(fp2);
        assertThat(fp1).isNotEqualTo(fpOther);
    }
}
