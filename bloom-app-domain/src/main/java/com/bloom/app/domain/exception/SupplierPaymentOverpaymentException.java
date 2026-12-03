package com.bloom.app.domain.exception;

import java.math.BigDecimal;

public class SupplierPaymentOverpaymentException extends SupplierPaymentConflictException {
    private final BigDecimal maximumAmount;

    public SupplierPaymentOverpaymentException(BigDecimal maximumAmount) {
        super("Supplier payment exceeds receipt outstanding amount of " + maximumAmount.toPlainString());
        this.maximumAmount = maximumAmount;
    }

    public BigDecimal getMaximumAmount() {
        return maximumAmount;
    }
}
