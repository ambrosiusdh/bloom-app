package com.bloom.app.service.util;

import com.bloom.app.domain.exception.SupplierPaymentAmountValidationException;

import java.math.BigDecimal;

public final class SupplierPaymentAmountValidator {
    private SupplierPaymentAmountValidator() {
    }

    public static BigDecimal requirePositive(BigDecimal amount) {
        try {
            return CashMoneyUtil.requirePositive(amount, "Supplier payment amount");
        } catch (IllegalArgumentException exception) {
            // Keep the existing money rules and mark only the field responsible for the failure.
            throw new SupplierPaymentAmountValidationException(exception.getMessage(), exception);
        }
    }
}
