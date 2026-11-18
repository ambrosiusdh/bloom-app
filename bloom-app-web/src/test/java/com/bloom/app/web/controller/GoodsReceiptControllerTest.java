package com.bloom.app.web.controller;

import com.bloom.app.api.dto.request.goodsreceipt.FilterGoodsReceiptRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CreateGoodsReceiptRequest;
import com.bloom.app.api.dto.response.supplierpayment.SupplierPaymentResponse;
import com.bloom.app.domain.enums.SupplierPaymentStatus;
import com.bloom.app.api.dto.response.goodsreceipt.GoodsReceiptResponse;
import com.bloom.app.api.exception.GlobalExceptionHandler;
import com.bloom.app.domain.enums.GoodsReceiptStatus;
import com.bloom.app.domain.error.ErrorCode;
import com.bloom.app.domain.exception.BusinessException;
import com.bloom.app.service.GoodsReceiptService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GoodsReceiptControllerTest {
    private GoodsReceiptService goodsReceiptService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        goodsReceiptService = mock(GoodsReceiptService.class);
        mockMvc = MockMvcBuilders
            .standaloneSetup(new GoodsReceiptController(goodsReceiptService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
            .build();
    }

    @Test
    void createsImmediatelyPostedReceiptUsingIdempotencyHeader() throws Exception {
        when(goodsReceiptService.createGoodsReceipt(eq("receipt-41"), any()))
            .thenReturn(GoodsReceiptResponse.builder()
                .id(41L)
                .code("GR/VIII-2026/0041")
                .supplierCode("SUP-1")
                .supplierName("Supplier One")
                .totalAmount(new BigDecimal("12.5000"))
                .status(GoodsReceiptStatus.POSTED)
                .build());

        mockMvc.perform(post("/api/goods-receipts")
                .header("Idempotency-Key", "receipt-41")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "receivedDate":"2026-08-25T10:00:00Z",
                      "supplierCode":"SUP-1",
                      "totalAmount":999999.0000,
                      "paidAmount":999999.0000,
                      "items":[{
                        "itemSku":"ITEM-1",
                        "quantity":1.2500,
                        "purchasePrice":10.0000,
                        "stockLocation":"STORE"
                      }]
                    }
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.id").value(41))
            .andExpect(jsonPath("$.data.totalAmount").value(12.5))
            .andExpect(jsonPath("$.data.status").value("POSTED"));

        verify(goodsReceiptService).createGoodsReceipt(eq("receipt-41"), any());
    }

    @Test
    void resolvesUnknownCreateOutcomeWithAReadOnlySubmissionRequest() throws Exception {
        when(goodsReceiptService.getGoodsReceiptSubmission("original-key"))
            .thenReturn(GoodsReceiptResponse.builder().id(42L).code("GR/XI-2026/0042")
                .paidAmount(new BigDecimal("5.0000"))
                .initialPayment(SupplierPaymentResponse.builder().id(83L)
                    .paymentReference("SUPPLIER-PAYMENT-83").build()).build());
        mockMvc.perform(get("/api/goods-receipts/submission").header("Idempotency-Key", "original-key"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(42))
            .andExpect(jsonPath("$.data.initialPayment.paymentReference").value("SUPPLIER-PAYMENT-83"));
        verify(goodsReceiptService).getGoodsReceiptSubmission("original-key");
        mockMvc.perform(get("/api/goods-receipts/submission"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void missingSubmissionReturnsAnExplicitLookupError() throws Exception {
        when(goodsReceiptService.getGoodsReceiptSubmission("unknown-key"))
            .thenThrow(new BusinessException(ErrorCode.GOODS_RECEIPT_SUBMISSION_NOT_FOUND));
        mockMvc.perform(get("/api/goods-receipts/submission").header("Idempotency-Key", "unknown-key"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("goods_receipt_submission_not_found"));
    }

    @Test
    void acceptsCustomCodeAndInitialPaymentAndReturnsAuthoritativeFinancialsAndReference() throws Exception {
        when(goodsReceiptService.createGoodsReceipt(eq("custom-payment"), any()))
            .thenReturn(GoodsReceiptResponse.builder()
                .code("Custom/2026/001")
                .totalAmount(new BigDecimal("12.5000"))
                .paidAmount(new BigDecimal("4.1234"))
                .outstandingAmount(new BigDecimal("8.3766"))
                .paymentStatus(SupplierPaymentStatus.PARTIALLY_PAID)
                .initialPayment(SupplierPaymentResponse.builder().id(83L)
                    .paymentReference("SUPPLIER-PAYMENT-83").reference("BANK-REFERENCE").build())
                .build());
        mockMvc.perform(post("/api/goods-receipts").header("Idempotency-Key", "custom-payment")
                .contentType(MediaType.APPLICATION_JSON).content(customPaymentBody()))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.code").value("Custom/2026/001"))
            .andExpect(jsonPath("$.data.totalAmount").value(12.5))
            .andExpect(jsonPath("$.data.paidAmount").value(4.1234))
            .andExpect(jsonPath("$.data.outstandingAmount").value(8.3766))
            .andExpect(jsonPath("$.data.initialPayment.paymentReference").value("SUPPLIER-PAYMENT-83"));
        var captor = ArgumentCaptor.forClass(CreateGoodsReceiptRequest.class);
        verify(goodsReceiptService).createGoodsReceipt(eq("custom-payment"), captor.capture());
        assertThat(captor.getValue().getCode()).isEqualTo("Custom/2026/001");
        assertThat(captor.getValue().getInitialPayment().getAmount()).isEqualByComparingTo("4.1234");
    }

    @Test
    void validatesNestedInitialPaymentAndCustomCodeLength() throws Exception {
        for (String invalidAmount : List.of("0", "-1", "0.00001", "1000000000000000")) {
            mockMvc.perform(post("/api/goods-receipts").header("Idempotency-Key", "invalid-initial")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(customPaymentBody().replace("4.1234", invalidAmount)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorType").value("ValidationFailed"));
        }
        for (String invalidBody : List.of(
                customPaymentBody().replace("BANK_TRANSFER", "UNSUPPORTED"),
                customPaymentBody().replace("\"paymentMethod\":\"BANK_TRANSFER\",", ""),
                customPaymentBody().replace("\"paidAt\":\"2026-08-25T10:00:00Z\",", ""),
                customPaymentBody().replace("Custom/2026/001", "X".repeat(101)))) {
            mockMvc.perform(post("/api/goods-receipts").header("Idempotency-Key", "invalid-shape")
                    .contentType(MediaType.APPLICATION_JSON).content(invalidBody))
                .andExpect(status().isBadRequest());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {"GOODS_RECEIPT_CODE_INVALID", "GOODS_RECEIPT_CODE_ALREADY_EXISTS"})
    void returnsActionableCustomCodeErrors(ErrorCode errorCode) throws Exception {
        when(goodsReceiptService.createGoodsReceipt(eq("code-error"), any()))
            .thenThrow(new BusinessException(errorCode, "Custom/2026/001"));
        mockMvc.perform(post("/api/goods-receipts").header("Idempotency-Key", "code-error")
                .contentType(MediaType.APPLICATION_JSON).content(customPaymentBody()))
            .andExpect(status().is(errorCode.getStatus().value()))
            .andExpect(jsonPath("$.code").value(errorCode.getCode()));
    }

    @Test
    void bindsEncodedExactHistoryCodeWithoutChangingContainsFilter() throws Exception {
        when(goodsReceiptService.filterGoodsReceipts(any(), any()))
            .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 10), 0));
        mockMvc.perform(get(URI.create("/api/goods-receipts?exactCode=Custom%2F2026%2F001%2B%25&code=2026")))
            .andExpect(status().isOk());
        var captor = ArgumentCaptor.forClass(FilterGoodsReceiptRequest.class);
        verify(goodsReceiptService).filterGoodsReceipts(captor.capture(), any());
        assertThat(captor.getValue().getExactCode()).isEqualTo("Custom/2026/001+%");
        assertThat(captor.getValue().getCode()).isEqualTo("2026");
    }

    private String customPaymentBody() {
        return """
            {
              "code":"Custom/2026/001",
              "receivedDate":"2026-08-25T10:00:00Z",
              "supplierCode":"SUP-1",
              "initialPayment":{
                "amount":4.1234,
                "paymentMethod":"BANK_TRANSFER",
                "paidAt":"2026-08-25T10:00:00Z",
                "reference":"BANK-REFERENCE"
              },
              "items":[{"itemSku":"ITEM-1","quantity":1.25,"purchasePrice":10,"stockLocation":"STORE"}]
            }
            """;
    }

    @Test
    void validatesIdempotencyReceiptLinesAndCancellationReason() throws Exception {
        String validBody = """
            {
              "receivedDate":"2026-08-25T10:00:00Z",
              "supplierCode":"SUP-1",
              "items":[{
                "itemSku":"ITEM-1",
                "quantity":1.0000,
                "purchasePrice":1.0000,
                "stockLocation":"STORE"
              }]
            }
            """;
        mockMvc.perform(post("/api/goods-receipts")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validBody))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/goods-receipts")
                .header("Idempotency-Key", "invalid-price")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "receivedDate":"2026-08-25T10:00:00Z",
                      "supplierCode":"SUP-1",
                      "items":[{
                        "itemSku":"ITEM-1",
                        "quantity":1.0000,
                        "purchasePrice":0.0000,
                        "stockLocation":"STORE"
                      }]
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorType").value("ValidationFailed"));

        mockMvc.perform(post("/api/goods-receipts/cancel").queryParam("code", "GR/VIII-2026/0041")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"  \"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorType").value("ValidationFailed"));
    }

    @Test
    void cancelsThroughQueryEndpointWithAnEncodedGeneratedReference() throws Exception {
        when(goodsReceiptService.cancelGoodsReceipt(eq("GR/VIII-2026/0041"), any()))
            .thenReturn(GoodsReceiptResponse.builder()
                .code("GR/VIII-2026/0041")
                .status(GoodsReceiptStatus.CANCELLED)
                .cancellationReason("Count correction")
                .outstandingAmount(BigDecimal.ZERO)
                .build());

        mockMvc.perform(post(URI.create("/api/goods-receipts/cancel?code=GR%2FVIII-2026%2F0041"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Count correction\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.code").value("GR/VIII-2026/0041"))
            .andExpect(jsonPath("$.data.status").value("CANCELLED"))
            .andExpect(jsonPath("$.data.canCancel").value(false))
            .andExpect(jsonPath("$.data.outstandingAmount").value(0));
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {
        "GOODS_RECEIPT_HAS_PAYMENTS", "GOODS_RECEIPT_INSUFFICIENT_STOCK", "GOODS_RECEIPT_NOT_FOUND"
    })
    void cancellationReturnsStructuredBusinessErrors(ErrorCode errorCode) throws Exception {
        when(goodsReceiptService.cancelGoodsReceipt(eq("GR/VIII-2026/0041"), any()))
            .thenThrow(new BusinessException(errorCode, "GR/VIII-2026/0041"));

        mockMvc.perform(post("/api/goods-receipts/cancel").queryParam("code", "GR/VIII-2026/0041")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Count correction\"}"))
            .andExpect(status().is(errorCode.getStatus().value()))
            .andExpect(jsonPath("$.code").value(errorCode.getCode()));
    }

    @Test
    void cancelsThroughDedicatedCommandEndpoint() throws Exception {
        when(goodsReceiptService.cancelGoodsReceipt(eq("GR-41"), any()))
            .thenReturn(GoodsReceiptResponse.builder()
                .id(41L)
                .status(GoodsReceiptStatus.CANCELLED)
                .cancellationReason("Supplier return")
                .build());

        mockMvc.perform(post("/api/goods-receipts/GR-41/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Supplier return\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("CANCELLED"))
            .andExpect(jsonPath("$.data.cancellationReason").value("Supplier return"));
    }

    @Test
    void mapsDomainArgumentValidationToBadRequest() throws Exception {
        when(goodsReceiptService.createGoodsReceipt(eq("inactive-supplier"), any()))
            .thenThrow(new IllegalArgumentException("Supplier must be active: SUP-1"));

        mockMvc.perform(post("/api/goods-receipts")
                .header("Idempotency-Key", "inactive-supplier")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "receivedDate":"2026-08-25T10:00:00Z",
                      "supplierCode":"SUP-1",
                      "items":[{
                        "itemSku":"ITEM-1",
                        "quantity":1.0000,
                        "purchasePrice":1.0000,
                        "stockLocation":"STORE"
                      }]
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400))
            .andExpect(jsonPath("$.errorType").value("IllegalArgumentException"))
            .andExpect(jsonPath("$.message").value("Supplier must be active: SUP-1"));
    }

    @Test
    void bindsCalendarDateFiltersWithoutClientTimezoneConversion() throws Exception {
        when(goodsReceiptService.filterGoodsReceipts(any(), any())).thenReturn(
            new PageImpl<>(List.of(), PageRequest.of(0, 10), 0));

        mockMvc.perform(get("/api/goods-receipts")
                .param("receivedDateFrom", "2028-02-29")
                .param("receivedDateTo", "2028-03-01")
                .param("page", "1")
                .param("size", "10"))
            .andExpect(status().isOk());

        ArgumentCaptor<FilterGoodsReceiptRequest> filter =
            ArgumentCaptor.forClass(FilterGoodsReceiptRequest.class);
        verify(goodsReceiptService).filterGoodsReceipts(filter.capture(), any(Pageable.class));
        assertThat(filter.getValue().getReceivedDateFrom()).isEqualTo(LocalDate.parse("2028-02-29"));
        assertThat(filter.getValue().getReceivedDateTo()).isEqualTo(LocalDate.parse("2028-03-01"));

        mockMvc.perform(get("/api/goods-receipts")
                .param("receivedDateFrom", "2026-02-29"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void bindsOptionalSupplierCodeAndRejectsValuesBeyondSupplierContractLimit() throws Exception {
        when(goodsReceiptService.filterGoodsReceipts(any(), any())).thenReturn(
            new PageImpl<>(List.of(), PageRequest.of(0, 10), 0));

        mockMvc.perform(get("/api/goods-receipts")
                .param("supplierCode", " sup-001 ")
                .param("page", "1")
                .param("size", "10"))
            .andExpect(status().isOk());

        ArgumentCaptor<FilterGoodsReceiptRequest> filter =
            ArgumentCaptor.forClass(FilterGoodsReceiptRequest.class);
        verify(goodsReceiptService).filterGoodsReceipts(filter.capture(), any(Pageable.class));
        assertThat(filter.getValue().getSupplierCode()).isEqualTo(" sup-001 ");

        mockMvc.perform(get("/api/goods-receipts")
                .param("supplierCode", "S".repeat(256)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorType").value("ValidationFailed"));
    }

    @Test
    void mapsAnInvertedCalendarRangeToTheStandardBadRequestEnvelope() throws Exception {
        when(goodsReceiptService.filterGoodsReceipts(any(), any()))
            .thenThrow(new IllegalArgumentException(
                "Received date from must not be after received date to"));

        mockMvc.perform(get("/api/goods-receipts")
                .param("receivedDateFrom", "2026-09-13")
                .param("receivedDateTo", "2026-09-12"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400))
            .andExpect(jsonPath("$.errorType").value("IllegalArgumentException"))
            .andExpect(jsonPath("$.message")
                .value("Received date from must not be after received date to"));
    }
}
