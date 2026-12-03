package com.bloom.app.persistence.projection;

import com.bloom.app.domain.model.CashMovement;

public record CashMovementSourceRow(
    CashMovement movement,
    String saleCode,
    Long expenseId,
    Long paymentId,
    Long receiptId,
    String receiptCode,
    Long originalMovementId
) {}
