package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * {@link CardCompany}에 해당하는 {@link CardCompanyAdapter} 구현체를 O(1)로 조회하는 레지스트리.
 * 신규 카드사 추가 시 Adapter 구현체만 추가하면 서비스 분기 수정 없이 확장된다(OCP).
 */
@Component
public class CardCompanyAdapterRegistry {

    private final Map<CardCompany, CardCompanyAdapter> adapters = new EnumMap<>(CardCompany.class);

    public CardCompanyAdapterRegistry(List<CardCompanyAdapter> adapterList) {
        for (CardCompanyAdapter adapter : adapterList) {
            adapters.put(adapter.supportedCompany(), adapter);
        }
    }

    public CardCompanyAdapter getAdapter(CardCompany cardCompany) {
        CardCompanyAdapter adapter = adapters.get(cardCompany);
        if (adapter == null) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_CARD_COMPANY);
        }
        return adapter;
    }
}
