package com.bloom.app.web.controller;

import com.bloom.app.api.exception.GlobalExceptionHandler;
import com.bloom.app.domain.exception.SupplierPaymentAmountValidationException;
import com.bloom.app.domain.exception.SupplierPaymentOverpaymentException;
import com.bloom.app.service.GoodsReceiptService;
import com.bloom.app.service.SupplierPaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SupplierPaymentAmountErrorContractTest {
    private GoodsReceiptService receipts;
    private SupplierPaymentService payments;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        receipts = mock(GoodsReceiptService.class);
        payments = mock(SupplierPaymentService.class);
        mvc = MockMvcBuilders.standaloneSetup(new GoodsReceiptController(receipts), new SupplierPaymentController(payments))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void serviceAmountRejectionAddsFieldMetadataWithoutChangingLegacyStatusOrType() throws Exception {
        var failure = new SupplierPaymentAmountValidationException("Supplier payment amount must be positive",
            new IllegalArgumentException("Supplier payment amount must be positive"));
        when(receipts.createGoodsReceipt(anyString(), any())).thenThrow(failure);
        when(payments.createPayment(anyString(), anyString(), any())).thenThrow(failure);
        for (var route : routes()) {
            mvc.perform(post(route.path()).queryParam("code", "GR-TEST").header("Idempotency-Key", "amount-key")
                    .contentType(MediaType.APPLICATION_JSON).content(route.body()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.errorType").value("IllegalArgumentException"))
                .andExpect(jsonPath("$.field").value(route.field()))
                .andExpect(jsonPath("$.validationCode").value("supplier_payment_amount_invalid"));
        }
    }

    @Test
    void overpaymentAddsMaximumAndFieldWithoutChangingLegacyStatusOrType() throws Exception {
        var failure = new SupplierPaymentOverpaymentException(new BigDecimal("8"));
        when(receipts.createGoodsReceipt(anyString(), any())).thenThrow(failure);
        when(payments.createPayment(anyString(), anyString(), any())).thenThrow(failure);
        for (var route : routes()) {
            mvc.perform(post(route.path()).queryParam("code", "GR-TEST").header("Idempotency-Key", "amount-key")
                    .contentType(MediaType.APPLICATION_JSON).content(route.body()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.errorType").value("SupplierPaymentConflictException"))
                .andExpect(jsonPath("$.field").value(route.field()))
                .andExpect(jsonPath("$.validationCode").value("supplier_payment_amount_exceeds_outstanding"))
                .andExpect(jsonPath("$.maximumAmount").value(8));
        }
    }

    @Test
    void unrelatedMalformedFieldsAndDocumentsAreNotMislabelledAsAmountErrors() throws Exception {
        for (var route : routes()) {
            for (String malformed : new String[]{route.body().replace("BANK_TRANSFER", "CARD"), "{"}) {
                mvc.perform(post(route.path()).queryParam("code", "GR-TEST").header("Idempotency-Key", "amount-key")
                        .contentType(MediaType.APPLICATION_JSON).content(malformed))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.field").doesNotExist())
                    .andExpect(jsonPath("$.validationCode").doesNotExist());
            }
        }
    }

    private Route[] routes() {
        String payment = """
            {"amount":25,"paymentMethod":"BANK_TRANSFER","paidAt":"2026-08-25T10:00:00Z"}
            """;
        String receipt = """
            {"receivedDate":"2026-08-25T10:00:00Z","supplierCode":"SUP-TEST","initialPayment":%s,
             "items":[{"itemSku":"ITEM-TEST","quantity":1,"purchasePrice":100,"stockLocation":"STORE"}]}
            """.formatted(payment);
        return new Route[]{
            new Route("/api/goods-receipts", "initialPayment.amount", receipt),
            new Route("/api/goods-receipts/payments", "amount", payment),
            new Route("/api/goods-receipts/GR-TEST/payments", "amount", payment)
        };
    }

    private record Route(String path, String field, String body) {
    }
}
