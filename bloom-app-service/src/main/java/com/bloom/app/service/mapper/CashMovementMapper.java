package com.bloom.app.service.mapper;

import com.bloom.app.api.dto.response.cashsession.CashMovementResponse;
import com.bloom.app.api.dto.response.cashsession.CashMovementSourceStatus;
import com.bloom.app.domain.model.CashMovement;
import com.bloom.app.persistence.projection.CashMovementSourceRow;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.springframework.web.util.UriComponentsBuilder;

@Mapper(componentModel = "spring")
public interface CashMovementMapper {
    @Mapping(target = "sessionId", source = "session.id")
    @Mapping(target = "sourceStatus", ignore = true)
    @Mapping(target = "sourceUrl", ignore = true)
    @Mapping(target = "paymentId", ignore = true)
    @Mapping(target = "paymentReference", ignore = true)
    @Mapping(target = "receiptId", ignore = true)
    @Mapping(target = "receiptCode", ignore = true)
    @Mapping(target = "originalMovementId", ignore = true)
    CashMovementResponse toResponse(CashMovement movement);

    default CashMovementResponse toHistoryResponse(CashMovementSourceRow row) {
        CashMovementResponse response = toResponse(row.movement());
        String sourceUrl = switch (response.getSourceType()) {
            case SALE -> detailUrl("/api/sales/details", row.saleCode());
            case EXPENSE -> row.expenseId() == null ? null : "/api/expenses/" + row.expenseId();
            case SUPPLIER_PAYMENT -> detailUrl("/api/goods-receipts/payments", row.receiptCode());
        };
        response.setSourceStatus(sourceUrl == null
            ? CashMovementSourceStatus.UNAVAILABLE : CashMovementSourceStatus.AVAILABLE);
        response.setSourceUrl(sourceUrl);
        response.setPaymentId(row.paymentId());
        if (row.paymentId() != null) {
            response.setPaymentReference(SupplierPaymentMapper.paymentReference(row.paymentId()));
        }
        response.setReceiptId(row.receiptId());
        response.setReceiptCode(row.receiptCode());
        response.setOriginalMovementId(row.originalMovementId());
        return response;
    }

    private static String detailUrl(String path, String code) {
        return code == null ? null : UriComponentsBuilder.fromPath(path)
            .queryParam("code", "{code}")
            .encode()
            .buildAndExpand(code)
            .toUriString();
    }
}
