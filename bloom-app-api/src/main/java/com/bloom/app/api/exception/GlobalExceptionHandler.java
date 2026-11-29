package com.bloom.app.api.exception;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.bloom.app.domain.exception.BaseUnitOfMeasureImmutableException;
import com.bloom.app.domain.exception.BusinessException;
import com.bloom.app.domain.exception.CashMovementIdempotencyConflictException;
import com.bloom.app.domain.exception.CashSessionConflictException;
import com.bloom.app.domain.exception.CheckoutIdempotencyConflictException;
import com.bloom.app.domain.exception.ExpenseIdempotencyConflictException;
import com.bloom.app.domain.exception.FractionalQuantityPolicyImmutableException;
import com.bloom.app.domain.exception.IdempotencyConflictException;
import com.bloom.app.domain.exception.GoodsReceiptConflictException;
import com.bloom.app.domain.exception.GoodsReceiptIdempotencyConflictException;
import com.bloom.app.domain.exception.InsufficientStockException;
import com.bloom.app.domain.exception.ItemSkuAlreadyExistsException;
import com.bloom.app.domain.exception.ResourceNotFoundException;
import com.bloom.app.domain.exception.StockConcurrencyException;
import com.bloom.app.domain.exception.StockTransferValidationException;
import com.bloom.app.domain.exception.SupplierPaymentConflictException;
import com.bloom.app.domain.exception.SupplierPaymentIdempotencyConflictException;
import com.bloom.app.domain.exception.SupplierPaymentAmountValidationException;
import com.bloom.app.domain.exception.SupplierPaymentOverpaymentException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {
    @ExceptionHandler(StockTransferValidationException.class)
    public ResponseEntity<?> handleStockTransferValidation(StockTransferValidationException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("code", HttpStatus.BAD_REQUEST.value());
        body.put("errorType", ex.getClass().getSimpleName());
        body.put("message", ex.getMessage());
        body.put("errors", ex.getErrors());
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<?> handleValidationErrors(HttpServletRequest request, MethodArgumentNotValidException ex) {
        List<Map<String, String>> errors = new ArrayList<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            Map<String, String> error = new HashMap<>();
            error.put("field", fieldError.getField());
            error.put("message", fieldError.getDefaultMessage());
            errors.add(error);
        }

        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("errorType", "ValidationFailed");
        body.put("message", errors);
        String amountField = supplierPaymentAmountField(request);
        if (amountField != null && errors.stream().anyMatch(error -> amountField.equals(error.get("field")))) {
            body.put("field", amountField);
            body.put("validationCode", "supplier_payment_amount_invalid");
        }

        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<?> handleUnreadableRequest(HttpServletRequest request, HttpMessageNotReadableException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", "Malformed request body or unsupported value");
        body.put("code", HttpStatus.BAD_REQUEST.value());
        body.put("errorType", ex.getClass().getSimpleName());
        String amountField = supplierPaymentAmountField(request);
        Throwable cause = ex;
        while (amountField != null && cause != null) {
            if (cause instanceof JsonMappingException mapping) {
                String path = mapping.getPath().stream().map(JsonMappingException.Reference::getFieldName)
                    .filter(java.util.Objects::nonNull).collect(Collectors.joining("."));
                if (amountField.equals(path)) {
                    body.put("field", amountField);
                    body.put("validationCode", "supplier_payment_amount_invalid");
                    body.put("message", "Payment amount must be a valid decimal number");
                    break;
                }
            }
            cause = cause.getCause();
        }
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(SupplierPaymentAmountValidationException.class)
    public ResponseEntity<?> handleSupplierPaymentAmount(
            HttpServletRequest request, SupplierPaymentAmountValidationException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("code", HttpStatus.BAD_REQUEST.value());
        body.put("errorType", "IllegalArgumentException");
        body.put("message", ex.getMessage());
        body.put("field", supplierPaymentAmountField(request));
        body.put("validationCode", "supplier_payment_amount_invalid");
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(SupplierPaymentOverpaymentException.class)
    public ResponseEntity<?> handleSupplierPaymentOverpayment(
            HttpServletRequest request, SupplierPaymentOverpaymentException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("code", HttpStatus.CONFLICT.value());
        body.put("errorType", "SupplierPaymentConflictException");
        body.put("message", ex.getMessage());
        body.put("field", supplierPaymentAmountField(request));
        body.put("validationCode", "supplier_payment_amount_exceeds_outstanding");
        body.put("maximumAmount", ex.getMaximumAmount());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    private String supplierPaymentAmountField(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            return null;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if ("/api/goods-receipts".equals(path)) {
            return "initialPayment.amount";
        }
        if (path.startsWith("/api/goods-receipts/") && path.endsWith("/payments")) {
            return "amount";
        }
        return null;
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<?> handleMissingRequestHeader(MissingRequestHeaderException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", ex.getHeaderName() + " header is required");
        body.put("code", HttpStatus.BAD_REQUEST.value());
        body.put("errorType", ex.getClass().getSimpleName());
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<?> handleMissingRequestParameter(MissingServletRequestParameterException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", ex.getParameterName() + " parameter is required");
        body.put("code", HttpStatus.BAD_REQUEST.value());
        body.put("errorType", ex.getClass().getSimpleName());
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<?> handleResponseStatusException(ResponseStatusException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", ex.getReason());
        body.put("code", ex.getStatusCode().value());
        body.put("errorType", ex.getClass().getSimpleName());

        return ResponseEntity.status(ex.getStatusCode()).body(body);
    }

    @ExceptionHandler(ItemSkuAlreadyExistsException.class)
    public ResponseEntity<?> handleItemSkuAlreadyExists(ItemSkuAlreadyExistsException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", ex.getMessage());
        body.put("code", ex.getErrorCode().getCode());
        body.put("errorType", ex.getClass().getSimpleName());
        body.put("field", "sku");
        body.put("rejectedValue", ex.getSku());
        return ResponseEntity.status(ex.getErrorCode().getStatus()).body(body);
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<?> handleBusinessException(BusinessException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", ex.getMessage());
        body.put("code", ex.getErrorCode().getCode());
        body.put("errorType", ex.getClass().getSimpleName());

        return ResponseEntity.status(ex.getErrorCode().getStatus()).body(body);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<?> handleResourceNotFoundException(ResourceNotFoundException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", ex.getMessage());
        body.put("code", HttpStatus.NOT_FOUND.value());
        body.put("errorType", ex.getClass().getSimpleName());

        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> handleIllegalArgumentException(IllegalArgumentException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", ex.getMessage());
        body.put("code", HttpStatus.BAD_REQUEST.value());
        body.put("errorType", ex.getClass().getSimpleName());

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(InsufficientStockException.class)
    public ResponseEntity<?> handleInsufficientStock(InsufficientStockException ex) {
        return domainError(ex, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler({
        StockConcurrencyException.class,
        BaseUnitOfMeasureImmutableException.class,
        FractionalQuantityPolicyImmutableException.class,
        IdempotencyConflictException.class,
        CashMovementIdempotencyConflictException.class,
        CheckoutIdempotencyConflictException.class,
        ExpenseIdempotencyConflictException.class,
        GoodsReceiptConflictException.class,
        GoodsReceiptIdempotencyConflictException.class,
        CashSessionConflictException.class,
        SupplierPaymentConflictException.class,
        SupplierPaymentIdempotencyConflictException.class
    })
    public ResponseEntity<?> handleDomainConflict(RuntimeException ex) {
        return domainError(ex, HttpStatus.CONFLICT);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<?> handleAuthenticationException(AuthenticationException ex) {
        return domainError(ex, HttpStatus.UNAUTHORIZED);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<?> handleConstraintViolation(ConstraintViolationException ex) {
        return domainError(ex, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<?> handleOptimisticLockingFailure(OptimisticLockingFailureException ex) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", "The resource was modified by another transaction. Reload and retry.");
        body.put("code", HttpStatus.CONFLICT.value());
        body.put("errorType", ex.getClass().getSimpleName());

        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> handleGenericException(HttpServletRequest request, Exception ex) {
        log.error("Unhandled exception caught at endpoint {}: {}", request.getRequestURI(), ex.getMessage(), ex);
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", "An unexpected error occurred");
        body.put("code", HttpStatus.INTERNAL_SERVER_ERROR.value());
        body.put("errorType", "InternalServerError");

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }

    private ResponseEntity<?> domainError(RuntimeException exception, HttpStatus status) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", exception.getMessage());
        body.put("code", status.value());
        body.put("errorType", exception.getClass().getSimpleName());
        return ResponseEntity.status(status).body(body);
    }
}
