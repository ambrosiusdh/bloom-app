package com.bloom.app.service.impl;

import com.bloom.app.api.dto.request.goodsreceipt.CancelGoodsReceiptRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CreateGoodsReceiptItemRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CreateGoodsReceiptRequest;
import com.bloom.app.api.dto.request.goodsreceipt.FilterGoodsReceiptRequest;
import com.bloom.app.api.dto.request.supplierpayment.CreateSupplierPaymentRequest;
import com.bloom.app.api.dto.response.goodsreceipt.GoodsReceiptResponse;
import com.bloom.app.api.dto.response.supplierpayment.SupplierPaymentResponse;
import com.bloom.app.domain.enums.DocumentType;
import com.bloom.app.domain.enums.CashSessionStatus;
import com.bloom.app.domain.enums.GoodsReceiptStatus;
import com.bloom.app.domain.enums.SupplierPaymentMethod;
import com.bloom.app.domain.error.ErrorCode;
import com.bloom.app.domain.exception.BusinessException;
import com.bloom.app.domain.exception.CashSessionConflictException;
import com.bloom.app.domain.exception.GoodsReceiptConflictException;
import com.bloom.app.domain.exception.GoodsReceiptIdempotencyConflictException;
import com.bloom.app.domain.exception.InsufficientStockException;
import com.bloom.app.domain.exception.ResourceNotFoundException;
import com.bloom.app.domain.model.GoodsReceipt;
import com.bloom.app.domain.model.GoodsReceiptItem;
import com.bloom.app.domain.model.Item;
import com.bloom.app.domain.model.Supplier;
import com.bloom.app.domain.properties.BloomProperties;
import com.bloom.app.domain.validation.InventoryQuantityValidator;
import com.bloom.app.domain.validation.SupplierCodePolicy;
import com.bloom.app.persistence.repository.GoodsReceiptRepository;
import com.bloom.app.persistence.repository.CashSessionRepository;
import com.bloom.app.persistence.repository.ItemRepository;
import com.bloom.app.persistence.repository.SupplierRepository;
import com.bloom.app.service.DocumentCounterService;
import com.bloom.app.service.GoodsReceiptService;
import com.bloom.app.service.StockMovementService;
import com.bloom.app.service.SupplierPaymentService;
import com.bloom.app.service.mapper.GoodsReceiptMapper;
import com.bloom.app.service.specification.GoodsReceiptSpecification;
import com.bloom.app.service.util.CashMoneyUtil;
import com.bloom.app.service.util.CurrentActorProvider;
import com.bloom.app.service.util.SupplierDebtCalculator;
import com.bloom.app.service.util.SupplierPaymentAmountValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class GoodsReceiptServiceImpl implements GoodsReceiptService {
    private static final Sort RECEIPT_ID_DESC = Sort.by(Sort.Order.desc("id"));
    private static final Sort DEFAULT_HISTORY_SORT =
        Sort.by(Sort.Order.desc("createdAt")).and(RECEIPT_ID_DESC);
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 100;
    private static final int MAX_RECEIPT_CODE_LENGTH = 100;

    private final GoodsReceiptRepository goodsReceiptRepository;
    private final CashSessionRepository cashSessionRepository;
    private final ItemRepository itemRepository;
    private final StockMovementService stockMovementService;
    private final DocumentCounterService documentCounterService;
    private final GoodsReceiptMapper goodsReceiptMapper;
    private final SupplierRepository supplierRepository;
    private final CurrentActorProvider currentActorProvider;
    private final SupplierPaymentService supplierPaymentService;
    private final SupplierDebtCalculator supplierDebtCalculator;
    private final BloomProperties bloomProperties;

    @Override
    @Transactional
    public GoodsReceiptResponse createGoodsReceipt(
            String idempotencyKey, CreateGoodsReceiptRequest request) {
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        validateRequestShape(request);
        String customCode = normalizeCustomCode(request.getCode());
        String requestHash = createRequestHash(request);
        String initialPaymentKey = initialPaymentIdempotencyKey(normalizedKey, request.getInitialPayment());

        goodsReceiptRepository.lockCreateIdempotencyKey(normalizedKey);
        GoodsReceipt existing = goodsReceiptRepository
            .findByCreateIdempotencyKey(normalizedKey)
            .orElse(null);
        if (existing != null) {
            if (!existing.getCreateRequestHash().equals(requestHash)) {
                throw new GoodsReceiptIdempotencyConflictException();
            }
            GoodsReceiptResponse replay = mapResponse(existing);
            if (initialPaymentKey != null) {
                replay.setInitialPayment(supplierPaymentService.findPaymentByIdempotencyKey(initialPaymentKey)
                    .orElseThrow(() -> new IllegalStateException("Recorded initial payment is missing")));
            }
            return replay;
        }

        if (initialPaymentKey != null) {
            supplierPaymentService.lockIdempotencyKey(initialPaymentKey);
        }
        lockCashSessionForInitialPayment(request.getInitialPayment());
        String receiptCode = reserveReceiptCode(customCode);

        String supplierCode = SupplierCodePolicy.normalize(request.getSupplierCode());
        Supplier supplier = supplierRepository.findByCodeForUpdate(supplierCode)
            .orElseThrow(() -> new BusinessException(ErrorCode.SUPPLIER_NOT_FOUND, supplierCode));
        if (!supplier.isActive()) {
            throw new IllegalArgumentException("Supplier must be active: " + supplierCode);
        }

        List<String> requestedSkus = request.getItems().stream()
            .map(line -> line.getItemSku().trim())
            .distinct()
            .sorted()
            .toList();
        List<Item> lockedItems = itemRepository.findBySkuInOrderByIdForUpdate(requestedSkus);
        Map<String, Item> itemBySku = new HashMap<>();
        lockedItems.forEach(item -> itemBySku.put(item.getSku(), item));
        if (lockedItems.size() != requestedSkus.size()) {
            String missingSku = requestedSkus.stream()
                .filter(sku -> !itemBySku.containsKey(sku))
                .findFirst()
                .orElse("unknown");
            throw new ResourceNotFoundException("Item not found: " + missingSku);
        }

        GoodsReceipt receipt = GoodsReceipt.builder()
            .code(receiptCode)
            .receivedDate(request.getReceivedDate())
            .supplier(supplier)
            .supplierNameSnapshot(supplier.getName())
            .createIdempotencyKey(normalizedKey)
            .createRequestHash(requestHash)
            .status(GoodsReceiptStatus.POSTED)
            .description(normalizeOptional(request.getDescription()))
            .build();

        List<GoodsReceiptItem> lines = new ArrayList<>();
        BigDecimal receiptTotal = BigDecimal.ZERO;
        for (CreateGoodsReceiptItemRequest lineRequest : request.getItems()) {
            Item item = itemBySku.get(lineRequest.getItemSku().trim());
            InventoryQuantityValidator.validateIncoming(
                lineRequest.getQuantity(), item.isFractionalQuantityAllowed());
            BigDecimal quantity = lineRequest.getQuantity()
                .setScale(InventoryQuantityValidator.MAX_SCALE, RoundingMode.UNNECESSARY);
            BigDecimal purchasePrice = CashMoneyUtil.requirePositive(
                lineRequest.getPurchasePrice(), "Purchase price");
            BigDecimal lineTotal = CashMoneyUtil.requirePositive(
                CashMoneyUtil.lineAmount(quantity, purchasePrice), "Goods receipt line total after rounding");

            lines.add(GoodsReceiptItem.builder()
                .goodsReceipt(receipt)
                .item(item)
                .quantity(quantity)
                .purchasePrice(purchasePrice)
                .lineTotal(lineTotal)
                .baseUnitOfMeasure(item.getBaseUnitOfMeasure())
                .stockLocation(lineRequest.getStockLocation())
                .build());
            receiptTotal = receiptTotal.add(lineTotal);
        }

        receipt.setItems(lines);
        receipt.setTotalAmount(CashMoneyUtil.requirePositive(receiptTotal, "Goods receipt total"));
        GoodsReceipt savedReceipt;
        try {
            savedReceipt = goodsReceiptRepository.saveAndFlush(receipt);
        } catch (DataIntegrityViolationException exception) {
            // The unique constraint also protects against writers outside this service's advisory lock.
            Throwable cause = exception;
            while (cause != null) {
                if (cause instanceof org.hibernate.exception.ConstraintViolationException constraint
                        && "goods_receipts_code_key".equals(constraint.getConstraintName())) {
                    throw new BusinessException(ErrorCode.GOODS_RECEIPT_CODE_ALREADY_EXISTS, receiptCode);
                }
                cause = cause.getCause();
            }
            throw exception;
        }
        stockMovementService.recordGoodsReceiptPosting(savedReceipt);
        SupplierPaymentResponse initialPayment = null;
        if (request.getInitialPayment() != null) {
            initialPayment = supplierPaymentService.createPayment(
                savedReceipt.getCode(),
                initialPaymentKey,
                request.getInitialPayment()
            );
        }

        log.debug("Created and posted goods receipt {}", savedReceipt.getCode());
        GoodsReceiptResponse response = mapResponse(savedReceipt);
        response.setInitialPayment(initialPayment);
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public GoodsReceiptResponse getGoodsReceiptSubmission(String idempotencyKey) {
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        // Wait behind a create already holding the submission lock before reading its committed result.
        goodsReceiptRepository.lockCreateIdempotencyKey(normalizedKey);
        GoodsReceipt receipt = goodsReceiptRepository.findByCreateIdempotencyKey(normalizedKey)
            .orElseThrow(() -> new BusinessException(ErrorCode.GOODS_RECEIPT_SUBMISSION_NOT_FOUND));
        GoodsReceiptResponse response = mapResponse(receipt);
        response.setInitialPayment(supplierPaymentService.findPaymentByIdempotencyKey(
            initialPaymentIdempotencyKey(normalizedKey))
            .filter(payment -> receipt.getId().equals(payment.getReceiptId())).orElse(null));
        return response;
    }

    @Override
    @Transactional
    public GoodsReceiptResponse cancelGoodsReceipt(
            String code, CancelGoodsReceiptRequest request) {
        String normalizedCode = requireCode(code);
        if (request == null) {
            throw new IllegalArgumentException("Cancel goods receipt request is required");
        }
        String reason = normalizeRequired(request.getReason(), "Cancellation reason");
        GoodsReceipt receipt = goodsReceiptRepository.findByCodeForUpdate(normalizedCode)
            .orElseThrow(() -> new BusinessException(ErrorCode.GOODS_RECEIPT_NOT_FOUND, normalizedCode));

        if (receipt.getStatus() == GoodsReceiptStatus.CANCELLED) {
            return mapResponse(receipt);
        }
        if (receipt.getStatus() != GoodsReceiptStatus.POSTED) {
            throw new GoodsReceiptConflictException(
                "Only a posted goods receipt can be cancelled: " + normalizedCode);
        }
        if (receiptPaymentTotal(receipt) != null) {
            throw new BusinessException(ErrorCode.GOODS_RECEIPT_HAS_PAYMENTS, normalizedCode);
        }

        List<Long> itemIds = receipt.getItems().stream()
            .map(line -> line.getItem().getId())
            .distinct()
            .sorted()
            .toList();
        Map<Long, Item> lockedItems = itemRepository.findByIdInOrderByIdForUpdate(itemIds).stream()
            .collect(Collectors.toMap(Item::getId, item -> item));
        if (lockedItems.size() != itemIds.size()) {
            throw new GoodsReceiptConflictException(
                "A receipt item no longer exists; cancellation cannot safely reverse stock");
        }
        receipt.getItems().forEach(line -> line.setItem(lockedItems.get(line.getItem().getId())));

        try {
            stockMovementService.recordGoodsReceiptCancellation(receipt);
        } catch (InsufficientStockException exception) {
            throw new BusinessException(ErrorCode.GOODS_RECEIPT_INSUFFICIENT_STOCK, exception.getMessage());
        }
        receipt.setStatus(GoodsReceiptStatus.CANCELLED);
        receipt.setCancellationReason(reason);
        receipt.setCancelledAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        receipt.setCancelledBy(currentActorProvider.username());
        GoodsReceipt savedReceipt = goodsReceiptRepository.saveAndFlush(receipt);
        return mapResponse(savedReceipt, null);
    }

    @Override
    @Transactional(readOnly = true)
    public GoodsReceiptResponse getGoodsReceiptDetails(String code) {
        String normalizedCode = requireCode(code);
        GoodsReceipt goodsReceipt = goodsReceiptRepository.findDetailsByCode(normalizedCode)
            .orElseThrow(() -> new ResourceNotFoundException(
                ErrorCode.GOODS_RECEIPT_NOT_FOUND.formatMessage(normalizedCode)));
        return mapResponse(goodsReceipt);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<GoodsReceiptResponse> filterGoodsReceipts(
            FilterGoodsReceiptRequest request, Pageable pageable) {
        FilterGoodsReceiptRequest effectiveRequest = normalizedFilters(request);
        if (effectiveRequest.getReceivedDateFrom() != null
                && effectiveRequest.getReceivedDateTo() != null
                && effectiveRequest.getReceivedDateFrom().isAfter(effectiveRequest.getReceivedDateTo())) {
            throw new IllegalArgumentException("Received date from must not be after received date to");
        }
        Specification<GoodsReceipt> spec = GoodsReceiptSpecification.filter(
            effectiveRequest, bloomProperties.getStoreZoneId());
        Sort sort = pageable.getSortOr(DEFAULT_HISTORY_SORT);
        if (sort.getOrderFor("id") == null) {
            sort = sort.and(RECEIPT_ID_DESC);
        }
        Pageable effectivePageable = pageable.isPaged()
            ? PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort)
            : Pageable.unpaged(sort);
        Page<GoodsReceipt> page = goodsReceiptRepository.findAll(spec, effectivePageable);

        if (page.isEmpty()) {
            return new PageImpl<>(List.of(), effectivePageable, page.getTotalElements());
        }

        List<Long> receiptIds = page.getContent().stream()
            .map(GoodsReceipt::getId)
            .toList();
        Map<Long, GoodsReceipt> readModelsById = goodsReceiptRepository
            .findReadModelsByIdIn(receiptIds)
            .stream()
            .collect(Collectors.toMap(GoodsReceipt::getId, receipt -> receipt));
        Map<Long, BigDecimal> paidByReceipt = supplierDebtCalculator.paidAmountsWithHistory(
            receiptIds);
        List<GoodsReceiptResponse> responses = receiptIds.stream()
            .map(id -> requireReadModel(readModelsById, id))
            .map(receipt -> mapResponse(
                receipt, paidByReceipt.get(receipt.getId())))
            .collect(Collectors.toList());
        return new PageImpl<>(responses, effectivePageable, page.getTotalElements());
    }

    private FilterGoodsReceiptRequest normalizedFilters(FilterGoodsReceiptRequest request) {
        if (request == null) {
            return new FilterGoodsReceiptRequest();
        }
        String supplierCode = request.getSupplierCode();
        if (supplierCode != null && supplierCode.length() > SupplierCodePolicy.MAX_LENGTH) {
            throw new IllegalArgumentException(
                "Supplier code filter must not exceed "
                    + SupplierCodePolicy.MAX_LENGTH + " characters");
        }
        return FilterGoodsReceiptRequest.builder()
            .code(request.getCode())
            .exactCode(normalizeCustomCode(request.getExactCode()))
            .supplierCode(SupplierCodePolicy.normalizeOptional(supplierCode))
            .supplierName(request.getSupplierName())
            .receivedDateFrom(request.getReceivedDateFrom())
            .receivedDateTo(request.getReceivedDateTo())
            .build();
    }

    private GoodsReceipt requireReadModel(
            Map<Long, GoodsReceipt> readModelsById, Long receiptId) {
        GoodsReceipt receipt = readModelsById.get(receiptId);
        if (receipt == null) {
            throw new IllegalStateException(
                "Goods receipt disappeared during read: " + receiptId);
        }
        return receipt;
    }

    private void validateRequestShape(CreateGoodsReceiptRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Create goods receipt request is required");
        }
        if (request.getReceivedDate() == null) {
            throw new IllegalArgumentException("Received date is required");
        }
        if (request.getSupplierCode() == null || request.getSupplierCode().isBlank()) {
            throw new IllegalArgumentException("Supplier code is required");
        }
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new IllegalArgumentException("Goods receipt items are required");
        }
        for (CreateGoodsReceiptItemRequest line : request.getItems()) {
            if (line == null) {
                throw new IllegalArgumentException("Goods receipt line is required");
            }
            if (line.getItemSku() == null || line.getItemSku().isBlank()) {
                throw new IllegalArgumentException("Item SKU is required");
            }
            if (line.getStockLocation() == null) {
                throw new IllegalArgumentException("Stock location is required");
            }
            InventoryQuantityValidator.validateIncoming(line.getQuantity(), true);
            CashMoneyUtil.requirePositive(line.getPurchasePrice(), "Purchase price");
        }
        validateInitialPayment(request.getInitialPayment());
    }

    private String normalizeIdempotencyKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header is required");
        }
        String normalized = key.trim();
        if (normalized.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException(
                "Idempotency-Key must not exceed 100 characters");
        }
        return normalized;
    }

    private String createRequestHash(CreateGoodsReceiptRequest request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateHashField(digest, SupplierCodePolicy.normalize(request.getSupplierCode()));
            updateHashField(digest, request.getReceivedDate().toString());
            updateHashField(digest, canonicalOptional(request.getDescription()));
            updateInitialPaymentHash(digest, request.getInitialPayment());
            List<CreateGoodsReceiptItemRequest> sortedLines = request.getItems().stream()
                .sorted(Comparator
                    .comparing((CreateGoodsReceiptItemRequest line) -> line.getItemSku().trim())
                    .thenComparing(line -> line.getStockLocation().name())
                    .thenComparing(line -> canonicalDecimal(line.getQuantity()))
                    .thenComparing(line -> canonicalDecimal(line.getPurchasePrice())))
                .toList();
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(sortedLines.size()).array());
            for (CreateGoodsReceiptItemRequest line : sortedLines) {
                updateHashField(digest, line.getItemSku().trim());
                updateHashField(digest, line.getStockLocation().name());
                updateHashField(digest, canonicalDecimal(line.getQuantity()));
                updateHashField(digest, canonicalDecimal(line.getPurchasePrice()));
            }
            // Preserve persisted hashes for existing automatic-code submissions.
            String customCode = normalizeCustomCode(request.getCode());
            if (customCode != null) {
                updateHashField(digest, "CUSTOM_RECEIPT_CODE");
                updateHashField(digest, customCode);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private void updateHashField(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private String canonicalDecimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private String canonicalOptional(String value) {
        String normalized = normalizeOptional(value);
        return normalized == null ? "" : normalized;
    }

    private String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String normalizeCustomCode(String code) {
        if (code == null) {
            return null;
        }
        if (code.length() > MAX_RECEIPT_CODE_LENGTH) {
            throw new BusinessException(ErrorCode.GOODS_RECEIPT_CODE_INVALID,
                "Receipt code must not exceed 100 characters (including surrounding whitespace)");
        }
        String normalized = code.strip();
        if (normalized.isEmpty()) {
            throw new BusinessException(ErrorCode.GOODS_RECEIPT_CODE_INVALID,
                "Receipt code must not be blank. Omit code to generate one automatically.");
        }
        if (normalized.codePoints().anyMatch(character -> Character.isWhitespace(character)
                || Character.isSpaceChar(character) || Character.isISOControl(character))) {
            throw new BusinessException(ErrorCode.GOODS_RECEIPT_CODE_INVALID,
                "Receipt code must not contain embedded whitespace or control characters");
        }
        return normalized;
    }

    private String reserveReceiptCode(String customCode) {
        if (customCode != null) {
            goodsReceiptRepository.lockReceiptCode(customCode);
            if (goodsReceiptRepository.existsByCode(customCode)) {
                throw new BusinessException(ErrorCode.GOODS_RECEIPT_CODE_ALREADY_EXISTS, customCode);
            }
            return customCode;
        }
        // A user may reserve a future generated reference. Skip it rather than failing automatic creation.
        while (true) {
            String generated = documentCounterService.generateNextCode(DocumentType.GOODS_RECEIPT);
            goodsReceiptRepository.lockReceiptCode(generated);
            if (!goodsReceiptRepository.existsByCode(generated)) {
                return generated;
            }
        }
    }

    private void validateInitialPayment(CreateSupplierPaymentRequest payment) {
        if (payment == null) {
            return;
        }
        SupplierPaymentAmountValidator.requirePositive(payment.getAmount());
        if (payment.getPaymentMethod() == null) {
            throw new IllegalArgumentException("Payment method is required");
        }
        if (payment.getPaidAt() == null) {
            throw new IllegalArgumentException("Paid at is required");
        }
    }

    private void lockCashSessionForInitialPayment(CreateSupplierPaymentRequest payment) {
        if (payment == null || payment.getPaymentMethod() != SupplierPaymentMethod.CASH) {
            return;
        }
        cashSessionRepository.findFirstByStatusForUpdate(CashSessionStatus.OPEN)
            .orElseThrow(() -> new CashSessionConflictException(
                "An open cash session is required for a CASH supplier payment"));
    }

    private void updateInitialPaymentHash(
            MessageDigest digest, CreateSupplierPaymentRequest payment) {
        updateHashField(digest, payment == null ? "NO_INITIAL_PAYMENT" : "INITIAL_PAYMENT");
        if (payment == null) {
            return;
        }
        updateHashField(digest, canonicalDecimal(payment.getAmount()));
        updateHashField(digest, payment.getPaymentMethod().name());
        updateHashField(digest, payment.getPaidAt().toString());
        updateHashField(digest, canonicalOptional(payment.getReference()));
        updateHashField(digest, canonicalOptional(payment.getNote()));
    }

    private String initialPaymentIdempotencyKey(
            String receiptIdempotencyKey, CreateSupplierPaymentRequest initialPayment) {
        if (initialPayment == null) {
            return null;
        }
        return initialPaymentIdempotencyKey(receiptIdempotencyKey);
    }

    private String initialPaymentIdempotencyKey(String receiptIdempotencyKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(receiptIdempotencyKey.getBytes(StandardCharsets.UTF_8));
            return "RECEIPT-INITIAL:" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private GoodsReceiptResponse mapResponse(GoodsReceipt receipt) {
        return mapResponse(receipt, receiptPaymentTotal(receipt));
    }

    private BigDecimal receiptPaymentTotal(GoodsReceipt receipt) {
        return supplierDebtCalculator.paidAmountsWithHistory(List.of(receipt.getId())).get(receipt.getId());
    }

    private GoodsReceiptResponse mapResponse(GoodsReceipt receipt, BigDecimal paidAmount) {
        return supplierDebtCalculator.apply(
            goodsReceiptMapper.toResponse(receipt), receipt, paidAmount);
    }

    private String normalizeRequired(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " is required");
        }
        return value.trim();
    }

    private String requireCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Goods receipt code is required");
        }
        String normalizedCode = code.trim();
        if (normalizedCode.length() > MAX_RECEIPT_CODE_LENGTH) {
            throw new IllegalArgumentException(
                "Goods receipt code must not exceed " + MAX_RECEIPT_CODE_LENGTH + " characters");
        }
        return normalizedCode;
    }
}
