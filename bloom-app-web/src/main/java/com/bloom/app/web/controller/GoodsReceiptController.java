package com.bloom.app.web.controller;

import com.bloom.app.api.helper.PagingHelper;
import com.bloom.app.api.helper.ResponseHelper;
import com.bloom.app.api.dto.request.goodsreceipt.CreateGoodsReceiptRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CancelGoodsReceiptRequest;
import com.bloom.app.api.dto.request.goodsreceipt.FilterGoodsReceiptRequest;
import com.bloom.app.api.dto.response.ApiResponse;
import com.bloom.app.api.dto.response.goodsreceipt.GoodsReceiptResponse;
import com.bloom.app.service.GoodsReceiptService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Validated
@RestController
@RequestMapping("/api/goods-receipts")
@RequiredArgsConstructor
public class GoodsReceiptController {

    private final GoodsReceiptService goodsReceiptService;

    @PostMapping
    @Operation(summary = "Create Goods Receipt", description = "Atomically post a receipt and optional initial recorded payment. "
        + "Omit code for generation or supply a unique custom code. Resolve unknown outcomes through the read-only submission endpoint.")
    public ResponseEntity<ApiResponse<GoodsReceiptResponse>> createGoodsReceipt(
        @RequestHeader("Idempotency-Key")
        @NotBlank(message = "Idempotency-Key header is required")
        @Size(max = 100, message = "Idempotency-Key must not exceed 100 characters")
        String idempotencyKey,
        @Valid @RequestBody CreateGoodsReceiptRequest request
    ) {
        GoodsReceiptResponse response = goodsReceiptService.createGoodsReceipt(idempotencyKey, request);
        return ResponseHelper.created("Goods Receipt created successfully", response);
    }

    @GetMapping("/submission")
    @Operation(summary = "Resolve a receipt submission by its original idempotency key",
        description = "Read a committed receipt and initial payment without resubmitting. A missing result is not proof the original request failed.")
    public ResponseEntity<ApiResponse<GoodsReceiptResponse>> getGoodsReceiptSubmission(
        @RequestHeader("Idempotency-Key")
        @NotBlank(message = "Idempotency-Key header is required")
        @Size(max = 100, message = "Idempotency-Key must not exceed 100 characters") String idempotencyKey
    ) {
        return ResponseHelper.ok(goodsReceiptService.getGoodsReceiptSubmission(idempotencyKey));
    }

    @PostMapping("/cancel")
    @Operation(
        summary = "Cancel Goods Receipt",
        description = "Cancel a posted receipt with no payment history, using its code as a query parameter."
    )
    public ResponseEntity<ApiResponse<GoodsReceiptResponse>> cancelGoodsReceipt(
        @RequestParam
        @NotBlank(message = "Goods receipt code is required")
        @Size(max = 100, message = "Goods receipt code must not exceed 100 characters")
        String code,
        @Valid @RequestBody CancelGoodsReceiptRequest request
    ) {
        return ResponseHelper.ok(goodsReceiptService.cancelGoodsReceipt(code, request));
    }

    @PostMapping("/{code}/cancel")
    @Operation(summary = "Cancel Goods Receipt by path (legacy)", deprecated = true)
    public ResponseEntity<ApiResponse<GoodsReceiptResponse>> cancelGoodsReceiptByPath(
        @PathVariable
        @NotBlank(message = "Goods receipt code is required")
        @Size(max = 100, message = "Goods receipt code must not exceed 100 characters")
        String code,
        @Valid @RequestBody CancelGoodsReceiptRequest request
    ) {
        return cancelGoodsReceipt(code, request);
    }

    @GetMapping("/details")
    @Operation(summary = "Get Details Goods Receipt", description = "Get details of a specific goods receipt by code.")
    public ResponseEntity<ApiResponse<GoodsReceiptResponse>> getGoodsReceiptDetails(
        @RequestParam
        @NotBlank(message = "Goods receipt code is required")
        @Size(max = 100, message = "Goods receipt code must not exceed 100 characters")
        String code
    ) {
        GoodsReceiptResponse response = goodsReceiptService.getGoodsReceiptDetails(code);
        return ResponseHelper.ok(response);
    }

    @GetMapping
    @Operation(
        summary = "Filter Goods Receipt",
        description = "Filter and paginate goods receipts, optionally by exact stable supplier code."
    )
    public ResponseEntity<ApiResponse<Page<GoodsReceiptResponse>>> filterGoodsReceipts(
        @Valid @ModelAttribute FilterGoodsReceiptRequest request,
        Pageable pageable
    ) {
        Page<GoodsReceiptResponse> page = goodsReceiptService.filterGoodsReceipts(request, PagingHelper.toPageRequest(pageable));
        return ResponseHelper.ok(page);
    }
}
