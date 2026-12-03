package com.bloom.app.domain.exception;

public class SupplierPaymentAmountValidationException extends IllegalArgumentException {
    public SupplierPaymentAmountValidationException(String message, IllegalArgumentException cause) {
        super(message, cause);
    }
}
