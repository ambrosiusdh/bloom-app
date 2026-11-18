package com.bloom.app.domain.exception;

import java.util.List;

/** Validation failure before any transfer or stock changes are persisted. */
public class StockTransferValidationException extends IllegalArgumentException {
    private final List<ValidationError> errors;

    public StockTransferValidationException(
            String field, Integer lineIndex, String itemSku, String code, String message) {
        super(message);
        this.errors = List.of(new ValidationError(field, lineIndex, itemSku, code, message));
    }

    public List<ValidationError> getErrors() {
        return errors;
    }

    public record ValidationError(
        String field, Integer lineIndex, String itemSku, String code, String message
    ) { }
}
