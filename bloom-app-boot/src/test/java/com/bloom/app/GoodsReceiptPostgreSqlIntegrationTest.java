package com.bloom.app;

import com.bloom.app.api.dto.request.goodsreceipt.CancelGoodsReceiptRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CreateGoodsReceiptItemRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CreateGoodsReceiptRequest;
import com.bloom.app.api.dto.request.goodsreceipt.FilterGoodsReceiptRequest;
import com.bloom.app.api.dto.request.stockmovement.FilterStockMovementRequest;
import com.bloom.app.api.dto.response.goodsreceipt.GoodsReceiptResponse;
import com.bloom.app.api.dto.request.stockadjustment.CreateStockAdjustmentRequest;
import com.bloom.app.api.dto.request.stockadjustment.StockAdjustmentItemRequest;
import com.bloom.app.api.dto.request.supplier.CreateSupplierRequest;
import com.bloom.app.api.dto.request.supplier.FilterSupplierRequest;
import com.bloom.app.api.dto.request.supplierpayment.CreateSupplierPaymentRequest;
import com.bloom.app.api.dto.request.supplierpayment.VoidSupplierPaymentRequest;
import com.bloom.app.domain.enums.GoodsReceiptStatus;
import com.bloom.app.domain.enums.MovementSourceType;
import com.bloom.app.domain.enums.MovementType;
import com.bloom.app.domain.enums.StockAdjustmentActionType;
import com.bloom.app.domain.enums.StockLocation;
import com.bloom.app.domain.enums.SupplierPaymentMethod;
import com.bloom.app.domain.enums.SupplierPaymentStatus;
import com.bloom.app.domain.error.ErrorCode;
import com.bloom.app.domain.exception.BusinessException;
import com.bloom.app.domain.exception.GoodsReceiptIdempotencyConflictException;
import com.bloom.app.domain.model.GoodsReceipt;
import com.bloom.app.domain.model.Item;
import com.bloom.app.domain.model.Supplier;
import com.bloom.app.domain.model.UnitOfMeasure;
import com.bloom.app.persistence.repository.GoodsReceiptRepository;
import com.bloom.app.persistence.repository.ItemRepository;
import com.bloom.app.persistence.repository.StockMovementRepository;
import com.bloom.app.persistence.repository.SupplierRepository;
import com.bloom.app.service.GoodsReceiptService;
import com.bloom.app.service.DocumentCounterService;
import com.bloom.app.service.StockMovementQueryService;
import com.bloom.app.domain.enums.DocumentType;
import com.bloom.app.service.StockAdjustmentService;
import com.bloom.app.service.SupplierPaymentService;
import com.bloom.app.service.SupplierService;
import com.bloom.app.web.controller.GoodsReceiptController;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.hibernate.SessionFactory;

import jakarta.persistence.EntityManagerFactory;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class GoodsReceiptPostgreSqlIntegrationTest {
    private static final String EXTERNAL_DATABASE_URL =
        System.getProperty("bloom.test.database.url");
    private static final PostgreSQLContainer<?> POSTGRES = startPostgresWhenRequired();

    @Autowired
    private GoodsReceiptService goodsReceiptService;

    @Autowired
    private DocumentCounterService documentCounterService;

    @Autowired
    private StockMovementQueryService stockMovementQueryService;

    @Autowired
    private SupplierPaymentService supplierPaymentService;

    @Autowired
    private SupplierService supplierService;

    @Autowired
    private StockAdjustmentService stockAdjustmentService;

    @Autowired
    private GoodsReceiptRepository goodsReceiptRepository;

    @Autowired
    private SupplierRepository supplierRepository;

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private StockMovementRepository stockMovementRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        if (POSTGRES != null) {
            registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
            registry.add("spring.datasource.username", POSTGRES::getUsername);
            registry.add("spring.datasource.password", POSTGRES::getPassword);
        } else {
            registry.add("spring.datasource.url", () -> EXTERNAL_DATABASE_URL);
            registry.add("spring.datasource.username",
                () -> System.getProperty("bloom.test.database.username", "postgres"));
            registry.add("spring.datasource.password",
                () -> System.getProperty("bloom.test.database.password", "postgres"));
        }
        registry.add("spring.jpa.properties.hibernate.generate_statistics", () -> "true");
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @AfterAll
    static void stopPostgres() {
        if (POSTGRES != null) {
            POSTGRES.stop();
        }
    }

    @Test
    void createsAndPostsWithServerCalculatedSnapshotsAndIdempotentReplay() {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("RECEIPT-CALC", "0.0000", "0.0000");
        CreateGoodsReceiptRequest request = request(supplier.getCode(), List.of(
            line(item.getSku(), "0.5000", "10005.00", StockLocation.STORE),
            line(item.getSku(), "0.5000", "10005", StockLocation.WAREHOUSE)
        ));
        String key = "goods-receipt-" + UUID.randomUUID();
        long receiptCountBefore = goodsReceiptRepository.count();

        GoodsReceiptResponse created = goodsReceiptService.createGoodsReceipt(key, request);
        BigDecimal roundedLineTotal = new BigDecimal("5003");
        BigDecimal expectedTotal = new BigDecimal("10006");

        assertThat(created.getStatus()).isEqualTo(GoodsReceiptStatus.POSTED);
        assertThat(created.getSupplierId()).isEqualTo(supplier.getId());
        assertThat(created.getSupplierCode()).isEqualTo(supplier.getCode());
        assertThat(created.getSupplierName()).isEqualTo(supplier.getName());
        assertThat(created.getTotalAmount()).isEqualTo(expectedTotal);
        assertThat(created.getPaidAmount()).isEqualByComparingTo("0.0000");
        assertThat(created.getOutstandingAmount()).isEqualByComparingTo(expectedTotal);
        assertThat(created.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.UNPAID);
        assertThat(created.getItems()).extracting(line -> line.getPurchasePrice())
            .containsOnly(new BigDecimal("10005"));
        assertThat(created.getItems()).extracting(line -> line.getLineTotal())
            .containsExactly(roundedLineTotal, roundedLineTotal);
        assertThat(created.getItems()).extracting(line -> line.getBaseUnitOfMeasure())
            .containsOnly(UnitOfMeasure.METER);
        assertThat(created.getItems()).extracting(line -> line.getStockLocation())
            .containsExactly(StockLocation.STORE, StockLocation.WAREHOUSE);

        GoodsReceipt saved = goodsReceiptRepository.findDetailsByCode(created.getCode())
            .orElseThrow();
        assertThat(saved.getSupplier().getId()).isEqualTo(supplier.getId());
        assertThat(saved.getSupplierNameSnapshot()).isEqualTo(supplier.getName());
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT, saved.getId())).hasSize(2);
        assertThat(itemRepository.findById(item.getId()).orElseThrow()).satisfies(postedItem -> {
            assertThat(postedItem.getStockStore()).isEqualTo(new BigDecimal("0.5000"));
            assertThat(postedItem.getStockWarehouse()).isEqualTo(new BigDecimal("0.5000"));
        });

        String originalSupplierName = supplier.getName();
        supplier.setName("Renamed after posting");
        supplierRepository.saveAndFlush(supplier);
        GoodsReceiptResponse replay = goodsReceiptService.createGoodsReceipt(key, request);
        assertThat(replay.getId()).isEqualTo(created.getId());
        assertThat(replay.getSupplierName()).isEqualTo(originalSupplierName);
        assertThat(goodsReceiptRepository.count()).isEqualTo(receiptCountBefore + 1);
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT, saved.getId())).hasSize(2);

        CreateGoodsReceiptRequest changed = request(supplier.getCode(), List.of(
            line(item.getSku(), "0.5000", "10006", StockLocation.STORE),
            line(item.getSku(), "0.5000", "10005", StockLocation.WAREHOUSE)
        ));
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(key, changed))
            .isInstanceOf(GoodsReceiptIdempotencyConflictException.class);
    }

    @Test
    void rejectsAReceiptLineThatRoundsToZeroBeforePostingStock() {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("RECEIPT-ZERO-LINE", "0.0000", "0.0000");
        String key = "goods-receipt-" + UUID.randomUUID();
        var request = request(supplier.getCode(), List.of(
            line(item.getSku(), "0.2500", "1", StockLocation.STORE)));

        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(key, request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Goods receipt line total after rounding must be positive");
        assertThat(itemRepository.findById(item.getId()).orElseThrow().getStockStore()).isZero();
    }

    @Test
    void cancellationPreservesFractionalReceiptAndReversesBothLocationsExactlyOnce() {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("RECEIPT-CANCEL", "5.0000", "2.0000");
        GoodsReceiptResponse created = goodsReceiptService.createGoodsReceipt(
            "goods-receipt-" + UUID.randomUUID(),
            request(supplier.getCode(), List.of(
                line(item.getSku(), "1.2501", "4.0000", StockLocation.STORE),
                line(item.getSku(), "0.0002", "5000", StockLocation.STORE),
                line(item.getSku(), "0.7894", "8.0000", StockLocation.WAREHOUSE))));

        assertThat(created.isCanCancel()).isTrue();
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount())
            .isEqualByComparingTo(created.getTotalAmount());

        GoodsReceiptResponse cancelled = goodsReceiptService.cancelGoodsReceipt(
            created.getCode(), CancelGoodsReceiptRequest.builder().reason(" Supplier return ").build());
        assertThat(cancelled.getStatus()).isEqualTo(GoodsReceiptStatus.CANCELLED);
        assertThat(cancelled.isCanCancel()).isFalse();
        assertThat(cancelled.getCancellationReason()).isEqualTo("Supplier return");
        assertThat(cancelled.getCancelledAt()).isNotNull();
        assertThat(cancelled.getCancelledBy()).isEqualTo("admin");
        assertThat(cancelled.getCode()).isEqualTo(created.getCode());
        assertThat(cancelled.getId()).isEqualTo(created.getId());
        assertThat(cancelled.getTotalAmount()).isEqualByComparingTo(created.getTotalAmount());
        assertThat(cancelled.getItems()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("item")
            .containsExactlyElementsOf(created.getItems());
        assertThat(cancelled.getOutstandingAmount()).isZero();
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount()).isZero();
        assertThat(goodsReceiptService.getGoodsReceiptDetails(created.getCode()).getCancellationReason())
            .isEqualTo(cancelled.getCancellationReason());
        assertThat(itemRepository.findById(item.getId()).orElseThrow()).satisfies(updated -> {
            assertThat(updated.getStockStore()).isEqualByComparingTo("5.0000");
            assertThat(updated.getStockWarehouse()).isEqualByComparingTo("2.0000");
        });
        var originalMovements = stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT, created.getId());
        assertThat(originalMovements).hasSize(2);
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT_CANCELLATION, created.getId())).hasSize(2)
            .allSatisfy(movement -> {
                assertThat(movement.getMovementType()).isEqualTo(MovementType.OUT);
                assertThat(movement.getReferenceNo()).isEqualTo(created.getCode());
                assertThat(movement.getQuantity()).isEqualByComparingTo(
                    movement.getStockLocation() == StockLocation.STORE ? "1.2503" : "0.7894");
                assertThat(originalMovements).anySatisfy(original -> {
                    assertThat(original.getStockLocation()).isEqualTo(movement.getStockLocation());
                    assertThat(original.getQuantity()).isEqualByComparingTo(movement.getQuantity());
                });
            });

        GoodsReceiptResponse replayedCancellation = goodsReceiptService.cancelGoodsReceipt(
            created.getCode(), CancelGoodsReceiptRequest.builder().reason("Ignored retry text").build());
        assertThat(replayedCancellation.getCancelledAt()).isEqualTo(cancelled.getCancelledAt());
        assertThat(replayedCancellation.getCancellationReason()).isEqualTo(cancelled.getCancellationReason());
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT_CANCELLATION, created.getId())).hasSize(2);
        assertThat(itemRepository.findById(item.getId()).orElseThrow().getStockStore())
            .isEqualByComparingTo("5.0000");
        for (int retry = 0; retry < 3; retry++) {
            GoodsReceiptResponse repeated = goodsReceiptService.cancelGoodsReceipt(created.getCode(),
                CancelGoodsReceiptRequest.builder().reason("Repeated cancellation " + retry).build());
            assertThat(repeated.getCancelledAt()).isEqualTo(cancelled.getCancelledAt());
            assertThat(repeated.getCancelledBy()).isEqualTo(cancelled.getCancelledBy());
            assertThat(repeated.getOutstandingAmount()).isZero();
        }
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT_CANCELLATION, created.getId())).hasSize(2);
        assertThat(itemRepository.findById(item.getId()).orElseThrow().getStockWarehouse())
            .isEqualByComparingTo("2.0000");
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount()).isZero();
    }

    @Test
    void submissionLookupResolvesTheCommittedAutomaticCodeWithoutCreatingAnotherReceipt() {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("SUBMISSION-LOOKUP", "0.0000", "0.0000");
        String key = "lookup-" + UUID.randomUUID();
        assertThatThrownBy(() -> goodsReceiptService.getGoodsReceiptSubmission(key))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GOODS_RECEIPT_SUBMISSION_NOT_FOUND));
        var created = goodsReceiptService.createGoodsReceipt(key, request(supplier.getCode(), List.of(
            line(item.getSku(), "0.1250", "8.0000", StockLocation.WAREHOUSE))));
        long count = goodsReceiptRepository.count();
        for (int read = 0; read < 3; read++) {
            var resolved = goodsReceiptService.getGoodsReceiptSubmission(key);
            assertThat(resolved.getId()).isEqualTo(created.getId());
            assertThat(resolved.getCode()).isEqualTo(created.getCode());
            assertThat(resolved.getOutstandingAmount()).isEqualByComparingTo("1.0000");
            assertThat(resolved.getInitialPayment()).isNull();
        }
        assertThat(goodsReceiptRepository.count()).isEqualTo(count);
        assertThat(itemRepository.findById(item.getId()).orElseThrow().getStockWarehouse())
            .isEqualByComparingTo("0.1250");
    }

    @Test
    void customSlashCodeRoundTripsThroughHistoryPayablesPaymentsMovementsAndCancellation() {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("CUSTOM-CODE", "0.0000", "0.0000");
        String code = "Custom/" + UUID.randomUUID() + "/_100%+?#";
        CreateGoodsReceiptRequest request = request(supplier.getCode(), List.of(
            line(item.getSku(), "1.2345", "2.0000", StockLocation.STORE)));
        request.setCode("  " + code + "  ");
        String key = "custom-code-" + UUID.randomUUID();

        GoodsReceiptResponse created = goodsReceiptService.createGoodsReceipt(key, request);
        assertThat(created.getCode()).isEqualTo(code);
        request.setCode(code);
        assertThat(goodsReceiptService.createGoodsReceipt(key, request).getId()).isEqualTo(created.getId());
        assertThat(goodsReceiptService.getGoodsReceiptDetails(code).getId()).isEqualTo(created.getId());
        assertThat(goodsReceiptService.filterGoodsReceipts(
            FilterGoodsReceiptRequest.builder().exactCode(code).supplierCode(supplier.getCode()).build(),
            PageRequest.of(0, 10)).getContent()).extracting(GoodsReceiptResponse::getCode).containsExactly(code);
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount())
            .isEqualByComparingTo("2");
        assertThat(supplierPaymentService.getReceiptPaymentHistory(code, PageRequest.of(0, 10))).isEmpty();
        assertThat(stockMovementQueryService.filterMovements(
            FilterStockMovementRequest.builder().reference(code).build(), PageRequest.of(0, 10)).getContent())
            .hasSize(1).allSatisfy(movement -> assertThat(movement.getReferenceNo()).isEqualTo(code));

        goodsReceiptService.cancelGoodsReceipt(code, CancelGoodsReceiptRequest.builder().reason("Duplicate").build());
        for (int retry = 0; retry < 3; retry++) {
            assertThat(goodsReceiptService.cancelGoodsReceipt(code,
                CancelGoodsReceiptRequest.builder().reason("Retry").build()).getOutstandingAmount()).isZero();
        }
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount()).isZero();
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT_CANCELLATION, created.getId())).hasSize(1);
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt("duplicate-" + UUID.randomUUID(), request))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GOODS_RECEIPT_CODE_ALREADY_EXISTS));
        assertThat(itemRepository.findById(item.getId()).orElseThrow().getStockStore()).isZero();

        request.setCode(code.toLowerCase(java.util.Locale.ROOT));
        assertThat(goodsReceiptService.createGoodsReceipt("case-sensitive-" + UUID.randomUUID(), request).getCode())
            .isEqualTo(code.toLowerCase(java.util.Locale.ROOT));
        assertThat(goodsReceiptService.filterGoodsReceipts(
            FilterGoodsReceiptRequest.builder().exactCode(code).supplierCode(supplier.getCode()).build(),
            PageRequest.of(0, 10)).getContent()).hasSize(1).allSatisfy(receipt -> {
                assertThat(receipt.getCode()).isEqualTo(code);
                assertThat(receipt.getStatus()).isEqualTo(GoodsReceiptStatus.CANCELLED);
            });
        request.setCode(code + "-changed");
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(key, request))
            .isInstanceOf(GoodsReceiptIdempotencyConflictException.class);
    }

    @Test
    void automaticGenerationSkipsCodesAlreadyReservedByCustomReceipts() {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("CUSTOM-COUNTER", "0.0000", "0.0000");
        String previous = documentCounterService.generateNextCode(DocumentType.GOODS_RECEIPT);
        int lastSlash = previous.lastIndexOf('/');
        String next = previous.substring(0, lastSlash + 1)
            + String.format("%04d", Long.parseLong(previous.substring(lastSlash + 1)) + 1);
        CreateGoodsReceiptRequest request = request(supplier.getCode(), List.of(
            line(item.getSku(), "1.0000", "1.0000", StockLocation.STORE)));
        request.setCode(next);
        GoodsReceiptResponse reserved = goodsReceiptService.createGoodsReceipt("reserve-" + UUID.randomUUID(), request);
        goodsReceiptService.cancelGoodsReceipt(reserved.getCode(),
            CancelGoodsReceiptRequest.builder().reason("Reserved code test").build());
        request.setCode(null);
        GoodsReceiptResponse automatic = goodsReceiptService.createGoodsReceipt("auto-" + UUID.randomUUID(), request);
        assertThat(automatic.getCode()).isNotEqualTo(next).startsWith(previous.substring(0, lastSlash + 1));
        assertThat(automatic.getInitialPayment()).isNull();
        assertThat(automatic.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.UNPAID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "HAS SPACE", "EMBEDDED\tTAB", "EMBEDDED\nLINE", "A\u00A0B"})
    void invalidCustomCodeCreatesNoReceiptStockOrPayable(String code) {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("CUSTOM-INVALID", "0.0000", "0.0000");
        var request = request(supplier.getCode(), List.of(
            line(item.getSku(), "1.0000", "1.0000", StockLocation.STORE)));
        request.setCode(code);
        long countBefore = goodsReceiptRepository.count();
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt("invalid-" + UUID.randomUUID(), request))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GOODS_RECEIPT_CODE_INVALID));
        assertThat(goodsReceiptRepository.count()).isEqualTo(countBefore);
        assertThat(itemRepository.findById(item.getId()).orElseThrow().getStockStore()).isZero();
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.0000", "4.0000"})
    void cancellationRejectsPartialOrFullPaymentEvenAfterVoid(String paymentAmount) {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("RECEIPT-PAID", "0.0000", "0.0000");
        GoodsReceiptResponse paid = goodsReceiptService.createGoodsReceipt(
            "goods-receipt-" + UUID.randomUUID(),
            request(supplier.getCode(), List.of(
                line(item.getSku(), "1.0000", "4.0000", StockLocation.WAREHOUSE))));
        var payment = supplierPaymentService.createPayment(
            paid.getCode(),
            "payment-" + UUID.randomUUID(),
            CreateSupplierPaymentRequest.builder()
                .amount(new BigDecimal(paymentAmount))
                .paymentMethod(SupplierPaymentMethod.BANK_TRANSFER)
                .paidAt(Instant.parse("2026-08-25T11:00:00Z"))
                .reference("BANK-REF")
                .build());

        assertThatThrownBy(() -> goodsReceiptService.cancelGoodsReceipt(
            paid.getCode(), CancelGoodsReceiptRequest.builder().reason("Not allowed").build()))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GOODS_RECEIPT_HAS_PAYMENTS));

        supplierPaymentService.voidPayment(payment.getId(),
            VoidSupplierPaymentRequest.builder().reason("Duplicate transfer").build());
        GoodsReceiptResponse afterVoid = goodsReceiptService.getGoodsReceiptDetails(paid.getCode());
        assertThat(afterVoid.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.UNPAID);
        assertThat(afterVoid.isCanCancel()).isFalse();
        assertThatThrownBy(() -> goodsReceiptService.cancelGoodsReceipt(
            paid.getCode(), CancelGoodsReceiptRequest.builder().reason("Still not allowed").build()))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GOODS_RECEIPT_HAS_PAYMENTS));
        assertThat(goodsReceiptRepository.findDetailsByCode(paid.getCode()).orElseThrow().getStatus())
            .isEqualTo(GoodsReceiptStatus.POSTED);
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT_CANCELLATION, paid.getId())).isEmpty();
    }

    @Test
    void insufficientStockInOneLocationRollsBackAllReversalsAndKeepsPayable() {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("RECEIPT-SHORTAGE", "0.0000", "0.0000");
        GoodsReceiptResponse created = goodsReceiptService.createGoodsReceipt(
            "goods-receipt-" + UUID.randomUUID(), request(supplier.getCode(), List.of(
                line(item.getSku(), "1.3210", "2.0000", StockLocation.STORE),
                line(item.getSku(), "3.4321", "4.0000", StockLocation.WAREHOUSE))));
        stockAdjustmentService.createStockAdjustment(CreateStockAdjustmentRequest.builder()
            .reason("Warehouse stock used")
            .items(List.of(StockAdjustmentItemRequest.builder()
                .itemSku(item.getSku())
                .changeQuantity(new BigDecimal("0.0001"))
                .actionType(StockAdjustmentActionType.REMOVE)
                .stockLocation(StockLocation.WAREHOUSE)
                .build()))
            .build());

        assertThatThrownBy(() -> goodsReceiptService.cancelGoodsReceipt(created.getCode(),
            CancelGoodsReceiptRequest.builder().reason("Cancelled in test").build()))
            .isInstanceOfSatisfying(BusinessException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GOODS_RECEIPT_INSUFFICIENT_STOCK);
                assertThat(error.getMessage()).contains("WAREHOUSE", item.getSku());
            });
        assertThat(itemRepository.findById(item.getId()).orElseThrow()).satisfies(updated -> {
            assertThat(updated.getStockStore()).isEqualByComparingTo("1.3210");
            assertThat(updated.getStockWarehouse()).isEqualByComparingTo("3.4320");
        });
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.GOODS_RECEIPT_CANCELLATION, created.getId())).isEmpty();
        GoodsReceiptResponse after = goodsReceiptService.getGoodsReceiptDetails(created.getCode());
        assertThat(after.getStatus()).isEqualTo(GoodsReceiptStatus.POSTED);
        assertThat(after.getCancelledAt()).isNull();
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount())
            .isEqualByComparingTo(created.getTotalAmount());
    }

    @Test
    void reactivatedSupplierKeepsIdentityAndHistoryAndCanReceiveNewStock() {
        authenticate();
        var supplierRequest = CreateSupplierRequest.builder()
            .code("GR-REACTIVATE-" + UUID.randomUUID())
            .name("Reactivation test supplier")
            .contactNumber("021-555-0123")
            .address("Jakarta test address")
            .build();
        supplierService.createSupplier(supplierRequest);
        var original = supplierService.getSupplierDetails(supplierRequest.getCode());
        Long supplierId = supplierRepository.findByCode(original.getCode()).orElseThrow().getId();
        Item item = fractionalItem("RECEIPT-REACTIVATION", "0.0000", "0.0000");
        var receiptRequest = request(original.getCode(), List.of(
            line(item.getSku(), "0.5000", "4.0000", StockLocation.STORE)));
        var historical = goodsReceiptService.createGoodsReceipt("receipt-" + UUID.randomUUID(), receiptRequest);
        var activeSearch = FilterSupplierRequest.builder().query(original.getCode()).build();
        var pageable = PageRequest.of(0, 10);

        assertThat(supplierService.setSupplierActive(original.getCode(), false).isActive()).isFalse();
        assertThat(supplierService.filterSuppliers(activeSearch, pageable)).isEmpty();
        assertThat(supplierService.filterSuppliers(
            FilterSupplierRequest.builder().query(original.getCode()).active(false).build(), pageable))
            .hasSize(1);
        assertThatThrownBy(() -> supplierService.createSupplier(supplierRequest))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.SUPPLIER_CODE_ALREADY_EXISTS));
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt("receipt-" + UUID.randomUUID(), receiptRequest))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Supplier must be active");

        var reactivated = supplierService.setSupplierActive(original.getCode(), true);
        assertThat(reactivated.isActive()).isTrue();
        assertThat(reactivated).usingRecursiveComparison().ignoringFields("updatedAt", "updatedBy")
            .isEqualTo(original);
        activeSearch.setActive(true);
        assertThat(supplierService.filterSuppliers(activeSearch, pageable))
            .extracting(supplier -> supplier.getCode()).containsExactly(original.getCode());
        assertThat(supplierRepository.findByCode(reactivated.getCode()).orElseThrow().getId())
            .isEqualTo(supplierId);
        assertThat(goodsReceiptService.getGoodsReceiptDetails(historical.getCode()).getSupplierId())
            .isEqualTo(supplierId);
        assertThat(goodsReceiptService.createGoodsReceipt("receipt-" + UUID.randomUUID(), receiptRequest).getSupplierId())
            .isEqualTo(supplierId);
    }

    @Test
    void rejectsInactiveSupplierAndInvalidFinancialOrQuantityInputBeforePosting() {
        authenticate();
        Supplier inactiveSupplier = supplier(false);
        Item item = fractionalItem("RECEIPT-VALIDATION", "0.0000", "0.0000");
        CreateGoodsReceiptRequest validShape = request(inactiveSupplier.getCode(), List.of(
            line(item.getSku(), "1.0000", "1.0000", StockLocation.STORE)));

        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(
            "goods-receipt-" + UUID.randomUUID(), validShape))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Supplier must be active");

        Supplier activeSupplier = supplier(true);
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(
            "goods-receipt-" + UUID.randomUUID(),
            request(activeSupplier.getCode(), List.of(
                line(item.getSku(), "1.0000", "0.0000", StockLocation.STORE)))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Purchase price must be positive");
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(
            "goods-receipt-" + UUID.randomUUID(),
            request(activeSupplier.getCode(), List.of(
                line(item.getSku(), "0.0000", "1.0000", StockLocation.STORE)))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Quantity must be positive");
        assertThat(stockMovementRepository.findByProductId(item.getId())).isEmpty();
    }

    @Test
    void rejectsReceiptCodesBeyondTheDatabaseLimitBeforeLookupOrCancellation() {
        assertThatThrownBy(() -> goodsReceiptService.getGoodsReceiptDetails("G".repeat(101)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Goods receipt code must not exceed 100 characters");
        assertThatThrownBy(() -> goodsReceiptService.cancelGoodsReceipt(
            "G".repeat(101), CancelGoodsReceiptRequest.builder().reason("Invalid code").build()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Goods receipt code must not exceed 100 characters");
    }

    @Test
    void calendarFilterAppliesJakartaBoundariesThroughPostgreSql() {
        authenticate();
        Supplier supplier = supplier(true);
        Item item = fractionalItem("RECEIPT-DATE-BOUNDARY", "0.0000", "0.0000");
        GoodsReceiptResponse beforeStart = createReceiptAt(
            supplier, item, Instant.parse("2026-09-11T16:59:59.999999Z"));
        GoodsReceiptResponse atStart = createReceiptAt(
            supplier, item, Instant.parse("2026-09-11T17:00:00Z"));
        GoodsReceiptResponse beforeEnd = createReceiptAt(
            supplier, item, Instant.parse("2026-09-12T16:59:59.999999Z"));
        GoodsReceiptResponse atEnd = createReceiptAt(
            supplier, item, Instant.parse("2026-09-12T17:00:00Z"));

        Set<String> returnedCodes = goodsReceiptService.filterGoodsReceipts(
                FilterGoodsReceiptRequest.builder()
                    .receivedDateFrom(LocalDate.parse("2026-09-12"))
                    .receivedDateTo(LocalDate.parse("2026-09-12"))
                    .build(),
                PageRequest.of(0, 500))
            .getContent()
            .stream()
            .map(GoodsReceiptResponse::getCode)
            .collect(java.util.stream.Collectors.toSet());

        assertThat(returnedCodes)
            .contains(atStart.getCode(), beforeEnd.getCode())
            .doesNotContain(beforeStart.getCode(), atEnd.getCode());
    }

    @Test
    void supplierCodeFilterIsolatesStableIdentityAndPreservesPayableSemantics() {
        authenticate();
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Supplier selected = supplier("GR-FILTER-" + suffix, "Shared Textile", true);
        Supplier similarlyNamed = supplier(
            "GR-FILTER-" + suffix + "-OTHER", "Shared Textile", true);
        Item item = fractionalItem("RECEIPT-SUPPLIER-FILTER", "0.0000", "0.0000");

        GoodsReceiptResponse unpaid = createReceiptAt(
            selected, item, Instant.parse("2026-09-10T02:00:00Z"), "100.0000");
        GoodsReceiptResponse partial = createReceiptAt(
            selected, item, Instant.parse("2026-09-11T02:00:00Z"), "100.0000");
        GoodsReceiptResponse paid = createReceiptAt(
            selected, item, Instant.parse("2026-09-12T02:00:00Z"), "100.0000");
        GoodsReceiptResponse voided = createReceiptAt(
            selected, item, Instant.parse("2026-09-13T02:00:00Z"), "100.0000");
        GoodsReceiptResponse cancelled = createReceiptAt(
            selected, item, Instant.parse("2026-09-14T02:00:00Z"), "100.0000");
        GoodsReceiptResponse otherSupplierReceipt = createReceiptAt(
            similarlyNamed, item, Instant.parse("2026-09-12T03:00:00Z"), "100.0000");

        supplierPaymentService.createPayment(
            partial.getCode(), "supplier-filter-partial-" + UUID.randomUUID(),
            payment("40.0000"));
        supplierPaymentService.createPayment(
            paid.getCode(), "supplier-filter-paid-" + UUID.randomUUID(),
            payment("100.0000"));
        var paymentToVoid = supplierPaymentService.createPayment(
            voided.getCode(), "supplier-filter-void-" + UUID.randomUUID(),
            payment("25.0000"));
        supplierPaymentService.voidPayment(paymentToVoid.getId(),
            VoidSupplierPaymentRequest.builder().reason("Duplicate transfer").build());
        goodsReceiptService.cancelGoodsReceipt(cancelled.getCode(),
            CancelGoodsReceiptRequest.builder().reason("Supplier return").build());

        selected.setActive(false);
        supplierRepository.saveAndFlush(selected);

        var page = goodsReceiptService.filterGoodsReceipts(
            FilterGoodsReceiptRequest.builder()
                .supplierCode("  " + selected.getCode().toLowerCase() + "  ")
                .build(),
            PageRequest.of(0, 20, Sort.by("receivedDate").ascending()));

        assertThat(page.getTotalElements()).isEqualTo(5);
        assertThat(page.getContent()).extracting(GoodsReceiptResponse::getCode)
            .containsExactly(
                unpaid.getCode(), partial.getCode(), paid.getCode(),
                voided.getCode(), cancelled.getCode())
            .doesNotContain(otherSupplierReceipt.getCode());
        assertThat(page.getContent()).allSatisfy(receipt -> {
            assertThat(receipt.getSupplierCode()).isEqualTo(selected.getCode());
            assertThat(receipt.getSupplierName()).isEqualTo("Shared Textile");
            assertThat(receipt.getItems()).isNotEmpty();
        });

        Map<String, GoodsReceiptResponse> byCode = page.getContent().stream()
            .collect(java.util.stream.Collectors.toMap(
                GoodsReceiptResponse::getCode, receipt -> receipt));
        assertThat(byCode.get(unpaid.getCode())).satisfies(receipt -> {
            assertThat(receipt.isCanCancel()).isTrue();
            assertThat(receipt.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.UNPAID);
            assertThat(receipt.getPaidAmount()).isEqualByComparingTo("0.0000");
            assertThat(receipt.getOutstandingAmount()).isEqualByComparingTo("100.0000");
        });
        assertThat(byCode.get(partial.getCode())).satisfies(receipt -> {
            assertThat(receipt.isCanCancel()).isFalse();
            assertThat(receipt.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.PARTIALLY_PAID);
            assertThat(receipt.getPaidAmount()).isEqualByComparingTo("40.0000");
            assertThat(receipt.getOutstandingAmount()).isEqualByComparingTo("60.0000");
        });
        assertThat(byCode.get(paid.getCode())).satisfies(receipt -> {
            assertThat(receipt.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.PAID);
            assertThat(receipt.getPaidAmount()).isEqualByComparingTo("100.0000");
            assertThat(receipt.getOutstandingAmount()).isEqualByComparingTo("0.0000");
        });
        assertThat(byCode.get(voided.getCode())).satisfies(receipt -> {
            assertThat(receipt.isCanCancel()).isFalse();
            assertThat(receipt.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.UNPAID);
            assertThat(receipt.getPaidAmount()).isEqualByComparingTo("0.0000");
            assertThat(receipt.getOutstandingAmount()).isEqualByComparingTo("100.0000");
        });
        assertThat(byCode.get(cancelled.getCode())).satisfies(receipt -> {
            assertThat(receipt.isCanCancel()).isFalse();
            assertThat(receipt.getStatus()).isEqualTo(GoodsReceiptStatus.CANCELLED);
            assertThat(receipt.getOutstandingAmount()).isEqualByComparingTo("0.0000");
        });
    }

    @Test
    void supplierCodeFilterCombinesWithExistingFiltersPagesAndReturnsEmptyWithoutNPlusOne() {
        authenticate();
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Supplier supplier = supplier("GR-PAGE-" + suffix, "Paging Textile " + suffix, true);
        Item item = fractionalItem("RECEIPT-SUPPLIER-PAGE", "0.0000", "0.0000");
        GoodsReceiptResponse first = createReceiptAt(
            supplier, item, Instant.parse("2026-09-11T17:00:00Z"), "10.0000");
        GoodsReceiptResponse second = createReceiptAt(
            supplier, item, Instant.parse("2026-09-12T02:00:00Z"), "20.0000");
        GoodsReceiptResponse third = createReceiptAt(
            supplier, item, Instant.parse("2026-09-12T16:59:59Z"), "30.0000");

        var combined = goodsReceiptService.filterGoodsReceipts(
            FilterGoodsReceiptRequest.builder()
                .supplierCode(supplier.getCode())
                .supplierName("Paging Textile")
                .code(second.getCode())
                .receivedDateFrom(LocalDate.parse("2026-09-12"))
                .receivedDateTo(LocalDate.parse("2026-09-12"))
                .build(),
            PageRequest.of(0, 10));
        assertThat(combined.getContent()).extracting(GoodsReceiptResponse::getCode)
            .containsExactly(second.getCode());

        var firstPage = goodsReceiptService.filterGoodsReceipts(
            FilterGoodsReceiptRequest.builder().supplierCode(supplier.getCode()).build(),
            PageRequest.of(0, 2, Sort.by("receivedDate").ascending()));
        var secondPage = goodsReceiptService.filterGoodsReceipts(
            FilterGoodsReceiptRequest.builder().supplierCode(supplier.getCode()).build(),
            PageRequest.of(1, 2, Sort.by("receivedDate").ascending()));
        assertThat(firstPage.getTotalElements()).isEqualTo(3);
        assertThat(firstPage.getContent()).extracting(GoodsReceiptResponse::getCode)
            .containsExactly(first.getCode(), second.getCode());
        assertThat(secondPage.getContent()).extracting(GoodsReceiptResponse::getCode)
            .containsExactly(third.getCode());

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var completePage = goodsReceiptService.filterGoodsReceipts(
            FilterGoodsReceiptRequest.builder().supplierCode(supplier.getCode()).build(),
            PageRequest.of(0, 10, Sort.by("receivedDate").ascending()));
        assertThat(completePage.getContent()).hasSize(3);
        assertThat(statistics.getPrepareStatementCount()).isLessThanOrEqualTo(4L);

        var missing = goodsReceiptService.filterGoodsReceipts(
            FilterGoodsReceiptRequest.builder()
                .supplierCode("MISSING-" + suffix)
                .build(),
            PageRequest.of(0, 10));
        assertThat(missing.getTotalElements()).isZero();
        assertThat(missing.getContent()).isEmpty();
    }

    @Test
    @Transactional
    void payablesSortByCreationTimeBeforePaginatingFilteredAndUnfilteredReceipts() throws Exception {
        authenticate();
        List<String> existingCodes = jdbcTemplate.queryForList(
            "SELECT code FROM goods_receipts ORDER BY created_at DESC, id DESC", String.class);
        Supplier selected = supplier(true);
        Supplier other = supplier(true);
        Item item = fractionalItem("RECEIPT-PAYABLE-ORDER", "0", "0");
        LocalDateTime fixtureTime = LocalDateTime.parse("2099-11-29T09:49:00");
        Instant receivedDate = Instant.parse("2026-09-24T14:31:00Z");

        List<String> filteredCodes = new ArrayList<>();
        for (int day = 10; day >= 3; day--) {
            filteredCodes.add(createPayableOrderingFixture(selected, item,
                receivedDate, fixtureTime.plusDays(day)));
        }
        filteredCodes.addFirst(createPayableOrderingFixture(selected, item,
            receivedDate.minusSeconds(86_400), fixtureTime.plusDays(11)));
        String tiedLowerId = createPayableOrderingFixture(selected, item,
            receivedDate, fixtureTime.plusDays(2));
        String tiedHigherId = createPayableOrderingFixture(selected, item,
            receivedDate, fixtureTime.plusDays(2));
        filteredCodes.add(tiedHigherId);
        filteredCodes.add(tiedLowerId);

        List<String> unfilteredCodes = new ArrayList<>(filteredCodes);
        unfilteredCodes.add(createPayableOrderingFixture(other, item, receivedDate, fixtureTime));
        unfilteredCodes.addAll(existingCodes);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new GoodsReceiptController(goodsReceiptService))
            .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
            .build();
        for (int page = 1; page <= 2; page++) {
            assertPayableOrder(mvc, page, null, null, unfilteredCodes);
            assertPayableOrder(mvc, page, selected.getCode(), null, filteredCodes);
            assertPayableOrder(mvc, page, null, "createdAt,id,desc", unfilteredCodes);
            assertPayableOrder(mvc, page, selected.getCode(), "createdAt,id,desc", filteredCodes);
        }
    }

    private String createPayableOrderingFixture(
            Supplier supplier, Item item, Instant receivedDate, LocalDateTime createdAt) {
        String code = "PAYABLE-ORDER-" + UUID.randomUUID();
        var request = request(supplier.getCode(), List.of(
            line(item.getSku(), "1", "10", StockLocation.STORE)));
        request.setCode(code);
        request.setReceivedDate(receivedDate);
        GoodsReceiptResponse receipt = goodsReceiptService.createGoodsReceipt(code, request);
        jdbcTemplate.update("UPDATE goods_receipts SET created_at = ? WHERE id = ?",
            createdAt, receipt.getId());
        return code;
    }

    private void assertPayableOrder(MockMvc mvc, int page, String supplierCode, String sort,
            List<String> expectedCodes) throws Exception {
        int pageSize = 10;
        var request = get("/api/goods-receipts")
            .param("page", String.valueOf(page))
            .param("size", String.valueOf(pageSize));
        if (supplierCode != null) {
            request.param("supplierCode", supplierCode)
                .param("receivedDateFrom", "2026-09-23")
                .param("receivedDateTo", "2026-09-24");
        }
        if (sort != null) {
            request.param("sort", sort);
        }
        int start = (page - 1) * pageSize;
        int end = Math.min(start + pageSize, expectedCodes.size());
        mvc.perform(request)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.number").value(page - 1))
            .andExpect(jsonPath("$.data.totalElements").value(expectedCodes.size()))
            .andExpect(jsonPath("$.data.content[*].code",
                contains(expectedCodes.subList(start, end).toArray(String[]::new))));
    }

    private Supplier supplier(boolean active) {
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        return supplier("GR-SUP-" + suffix, "Receipt Supplier " + suffix, active);
    }

    private Supplier supplier(String code, String name, boolean active) {
        return supplierRepository.saveAndFlush(Supplier.builder()
            .code(code)
            .name(name)
            .active(active)
            .build());
    }

    private Item fractionalItem(
            String purpose, String stockStore, String stockWarehouse) {
        Long id = jdbcTemplate.queryForObject(
            """
            INSERT INTO items (
                name, sku, price, stock_store, stock_warehouse,
                base_unit_of_measure, fractional_quantity_allowed, active,
                item_category_id, version
            ) VALUES (?, ?, 10.0000, ?, ?, 'METER', TRUE, TRUE, 1, 0)
            RETURNING id
            """,
            Long.class,
            purpose + " test item",
            purpose + "-" + UUID.randomUUID(),
            new BigDecimal(stockStore),
            new BigDecimal(stockWarehouse));
        return itemRepository.findById(id).orElseThrow();
    }

    private CreateGoodsReceiptRequest request(
            String supplierCode, List<CreateGoodsReceiptItemRequest> lines) {
        return CreateGoodsReceiptRequest.builder()
            .receivedDate(Instant.parse("2026-08-25T10:00:00Z"))
            .supplierCode(supplierCode)
            .description(" Release 1 receipt ")
            .items(lines)
            .build();
    }

    private GoodsReceiptResponse createReceiptAt(
            Supplier supplier, Item item, Instant receivedDate) {
        return createReceiptAt(supplier, item, receivedDate, "1.0000");
    }

    private GoodsReceiptResponse createReceiptAt(
            Supplier supplier, Item item, Instant receivedDate, String purchasePrice) {
        CreateGoodsReceiptRequest request = request(supplier.getCode(), List.of(
            line(item.getSku(), "1.0000", purchasePrice, StockLocation.STORE)));
        request.setReceivedDate(receivedDate);
        return goodsReceiptService.createGoodsReceipt(
            "goods-receipt-date-" + UUID.randomUUID(), request);
    }

    private CreateSupplierPaymentRequest payment(String amount) {
        return CreateSupplierPaymentRequest.builder()
            .amount(new BigDecimal(amount))
            .paymentMethod(SupplierPaymentMethod.BANK_TRANSFER)
            .paidAt(Instant.parse("2026-09-15T02:00:00Z"))
            .build();
    }

    private CreateGoodsReceiptItemRequest line(
            String sku, String quantity, String purchasePrice, StockLocation location) {
        return CreateGoodsReceiptItemRequest.builder()
            .itemSku(sku)
            .quantity(new BigDecimal(quantity))
            .purchasePrice(new BigDecimal(purchasePrice))
            .stockLocation(location)
            .build();
    }

    private void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("admin", "ignored", List.of()));
    }

    private static PostgreSQLContainer<?> startPostgresWhenRequired() {
        if (EXTERNAL_DATABASE_URL != null) {
            return null;
        }
        PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");
        postgres.start();
        return postgres;
    }
}
