package com.finguard.coreapi.domain.card.service;

import com.finguard.coreapi.domain.card.dto.CardConnectionResponse;
import com.finguard.coreapi.domain.card.dto.ConnectCardRequest;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.external.CardCompanyAdapter;
import com.finguard.coreapi.domain.card.external.CardCompanyAdapterRegistry;
import com.finguard.coreapi.domain.card.external.VerifiedCardInfo;
import com.finguard.coreapi.global.crypto.AesCryptoService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 외부 카드 연동 등록·목록 조회·해지 오케스트레이션 서비스.
 * 외부 카드사 검증({@code RestClient}) 구간에서 DB 커넥션을 점유하지 않도록 메서드에 {@code @Transactional}을 선언하지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CardConnectionService {

    private final CardCompanyAdapterRegistry adapterRegistry;
    private final AesCryptoService aesCryptoService;
    private final CardConnectionPersistenceService persistenceService;

    public CardConnectionResponse connectCard(Long userId, ConnectCardRequest request) {
        CardCompany cardCompany = request.cardCompany();
        String plainToken = request.cardToken().trim();
        String tokenFingerprint = aesCryptoService.fingerprint(cardCompany.name() + ":" + plainToken);

        // 1. 외부 API 호출 전 동일 카드 중복 연동 빠른 차단 (짧은 읽기 트랜잭션)
        persistenceService.validateNotAlreadyConnected(userId, tokenFingerprint);

        // 2. 트랜잭션 밖에서 외부 카드사 토큰 검증 호출
        CardCompanyAdapter adapter = adapterRegistry.getAdapter(cardCompany);
        VerifiedCardInfo verified = adapter.verifyCard(plainToken);

        // 3. AES-256-GCM 암호화 후 짧은 쓰기 트랜잭션으로 저장
        String encryptedToken = aesCryptoService.encrypt(plainToken);
        String resolvedAlias = resolveCardAlias(request.cardAlias(), verified.cardName());

        CardConnectionResponse response = persistenceService.saveOrReconnect(
                userId,
                cardCompany,
                resolvedAlias,
                verified.maskedCardNumber(),
                encryptedToken,
                tokenFingerprint
        );
        log.info("카드 연동 완료: userId={}, connectionId={}, cardCompany={}",
                userId, response.connectionId(), cardCompany);
        return response;
    }

    public List<CardConnectionResponse> getMyCardConnections(Long userId) {
        return persistenceService.findUserConnections(userId);
    }

    public CardConnectionResponse disconnectCard(Long userId, Long connectionId) {
        CardConnectionResponse response = persistenceService.disconnect(userId, connectionId);
        log.info("카드 연동 해지 완료: userId={}, connectionId={}", userId, connectionId);
        return response;
    }

    private static String resolveCardAlias(String requestedAlias, String defaultCardName) {
        if (requestedAlias != null && !requestedAlias.isBlank()) {
            return requestedAlias.trim();
        }
        if (defaultCardName != null && !defaultCardName.isBlank()) {
            return defaultCardName.length() <= 50 ? defaultCardName : defaultCardName.substring(0, 50);
        }
        return "내 카드";
    }
}
