package com.bloom.app.domain.error;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
@AllArgsConstructor
public enum ErrorCode {
    GOODS_RECEIPT_NOT_FOUND(ErrorCodeConstants.GOODS_RECEIPT_NOT_FOUND_CODE, HttpStatus.NOT_FOUND, ErrorCodeConstants.GOODS_RECEIPT_NOT_FOUND_MESSAGE),
    GOODS_RECEIPT_HAS_PAYMENTS("goods_receipt_has_payments", HttpStatus.CONFLICT,
        "Goods receipt %s cannot be cancelled because it has recorded supplier payments"),
    GOODS_RECEIPT_INSUFFICIENT_STOCK("goods_receipt_insufficient_stock", HttpStatus.CONFLICT, "%s"),
    GOODS_RECEIPT_CODE_INVALID("goods_receipt_code_invalid", HttpStatus.BAD_REQUEST, "%s"),
    GOODS_RECEIPT_CODE_ALREADY_EXISTS("goods_receipt_code_already_exists", HttpStatus.CONFLICT,
        "Receipt code %s is already reserved by an existing receipt. Choose another code or omit code for generation."),
    GOODS_RECEIPT_SUBMISSION_NOT_FOUND("goods_receipt_submission_not_found", HttpStatus.NOT_FOUND,
        "No committed goods receipt is visible for this submission key. Keep the key and resolve the original request outcome."),

    SUPPLIER_NOT_FOUND(ErrorCodeConstants.SUPPLIER_NOT_FOUND_CODE, HttpStatus.NOT_FOUND, ErrorCodeConstants.SUPPLIER_NOT_FOUND_MESSAGE),
    SUPPLIER_CODE_ALREADY_EXISTS(ErrorCodeConstants.SUPPLIER_CODE_ALREADY_EXISTS_CODE, HttpStatus.CONFLICT, ErrorCodeConstants.SUPPLIER_CODE_ALREADY_EXISTS_MESSAGE),
    SUPPLIER_HAS_FINANCIAL_HISTORY(ErrorCodeConstants.SUPPLIER_HAS_FINANCIAL_HISTORY_CODE, HttpStatus.CONFLICT, ErrorCodeConstants.SUPPLIER_HAS_FINANCIAL_HISTORY_MESSAGE),

    ITEM_NOT_FOUND(ErrorCodeConstants.ITEM_NOT_FOUND_CODE, HttpStatus.NOT_FOUND, ErrorCodeConstants.ITEM_NOT_FOUND_MESSAGE),
    ITEM_SKU_ALREADY_EXISTS(ErrorCodeConstants.ITEM_SKU_ALREADY_EXISTS_CODE, HttpStatus.CONFLICT, ErrorCodeConstants.ITEM_SKU_ALREADY_EXISTS_MESSAGE),
    ITEM_QUANTITY_MUST_BE_POSITIVE(ErrorCodeConstants.ITEM_QUANTITY_MUST_BE_POSITIVE_CODE, HttpStatus.BAD_REQUEST, ErrorCodeConstants.ITEM_QUANTITY_MUST_BE_POSITIVE_MESSAGE),

    ITEM_CATEGORY_ALREADY_EXIST(ErrorCodeConstants.ITEM_CATEGORY_ALREADY_EXISTS_CODE, HttpStatus.BAD_REQUEST, ErrorCodeConstants.ITEM_CATEGORY_ALREADY_EXISTS_MESSAGE),
    ITEM_CATEGORY_NOT_FOUND(ErrorCodeConstants.ITEM_CATEGORY_NOT_FOUND_CODE, HttpStatus.NOT_FOUND, ErrorCodeConstants.ITEM_CATEGORY_NOT_FOUND_MESSAGE),

    PRINTER_NOT_FOUND(ErrorCodeConstants.PRINTER_NOT_FOUND_CODE, HttpStatus.INTERNAL_SERVER_ERROR, ErrorCodeConstants.PRINTER_NOT_FOUND_MESSAGE),
    PRINTER_UNAVAILABLE(ErrorCodeConstants.PRINTER_UNAVAILABLE_CODE, HttpStatus.SERVICE_UNAVAILABLE, ErrorCodeConstants.PRINTER_UNAVAILABLE_MESSAGE),

    SALE_NOT_FOUND(ErrorCodeConstants.SALE_NOT_FOUND_CODE, HttpStatus.NOT_FOUND, ErrorCodeConstants.SALE_NOT_FOUND_MESSAGE),
    SALE_INSUFFICIENT_STOCK_STORE(ErrorCodeConstants.SALE_INSUFFICIENT_STOCK_CODE, HttpStatus.CONFLICT, ErrorCodeConstants.SALE_INSUFFICIENT_STOCK_MESSAGE),
    SALE_PAID_LESS_THAN_TOTAL(ErrorCodeConstants.SALE_PAID_LESS_THAN_TOTAL_CODE, HttpStatus.BAD_REQUEST, ErrorCodeConstants.SALE_PAID_LESS_THAN_TOTAL_MESSAGE),
    SALE_QRIS_PAYMENT_MISMATCH(ErrorCodeConstants.SALE_QRIS_PAYMENT_MISMATCH_CODE, HttpStatus.BAD_REQUEST, ErrorCodeConstants.SALE_QRIS_PAYMENT_MISMATCH_MESSAGE),;

    private final String code;
    private final HttpStatus status;
    private final String message;

    public String formatMessage(Object... args) {
        return String.format(this.message, args);
    }
}
