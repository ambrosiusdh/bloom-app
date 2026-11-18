package com.bloom.app;

import com.bloom.app.api.dto.request.sale.CreateSaleRequest;
import com.bloom.app.api.dto.request.sale.FilterSaleRequest;
import com.bloom.app.api.dto.request.saleitem.CreateSaleItemRequest;
import com.bloom.app.api.dto.request.stockadjustment.CreateStockAdjustmentRequest;
import com.bloom.app.api.dto.request.stockadjustment.StockAdjustmentItemRequest;
import com.bloom.app.api.dto.request.stocktransfer.CreateStockTransferRequest;
import com.bloom.app.api.dto.request.stocktransfer.FilterStockTransferRequest;
import com.bloom.app.api.dto.request.stocktransfer.StockTransferLineRequest;
import com.bloom.app.api.dto.request.stockmovement.FilterStockMovementRequest;
import com.bloom.app.api.dto.request.supplier.FilterSupplierRequest;
import com.bloom.app.api.dto.response.sale.SaleResponse;
import com.bloom.app.api.dto.response.stockadjustment.StockAdjustmentResponse;
import com.bloom.app.api.dto.response.stockadjustment.CreateStockAdjustmentResponse;
import com.bloom.app.api.dto.response.stocktransfer.StockTransferResponse;
import com.bloom.app.api.dto.response.stocktransfer.StockTransferSummaryResponse;
import com.bloom.app.api.dto.response.stockmovement.StockMovementResponse;
import com.bloom.app.domain.enums.DocumentType;
import com.bloom.app.domain.enums.MovementSourceType;
import com.bloom.app.domain.enums.MovementType;
import com.bloom.app.domain.enums.PaymentType;
import com.bloom.app.domain.enums.StockAdjustmentActionType;
import com.bloom.app.domain.enums.StockLocation;
import com.bloom.app.domain.exception.StockConcurrencyException;
import com.bloom.app.domain.exception.IdempotencyConflictException;
import com.bloom.app.domain.exception.ResourceNotFoundException;
import com.bloom.app.domain.model.DocumentCounter;
import com.bloom.app.domain.model.Item;
import com.bloom.app.domain.model.Sale;
import com.bloom.app.domain.model.SaleItem;
import com.bloom.app.domain.model.StockTransfer;
import com.bloom.app.domain.model.Supplier;
import com.bloom.app.domain.model.UnitOfMeasure;
import com.bloom.app.persistence.repository.DocumentCounterRepository;
import com.bloom.app.persistence.repository.ItemRepository;
import com.bloom.app.persistence.repository.ItemCategoryCounterRepository;
import com.bloom.app.persistence.repository.SaleRepository;
import com.bloom.app.persistence.repository.StockAdjustmentRepository;
import com.bloom.app.persistence.repository.StockMovementRepository;
import com.bloom.app.persistence.repository.StockTransferRepository;
import com.bloom.app.persistence.repository.SupplierRepository;
import com.bloom.app.service.SaleService;
import com.bloom.app.service.StockAdjustmentService;
import com.bloom.app.service.StockMovementService;
import com.bloom.app.service.StockMovementQueryService;
import com.bloom.app.service.StockTransferService;
import com.bloom.app.service.specification.SupplierSpecification;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PostgreSqlMigrationAndContextTest {

    private static final String EXTERNAL_DATABASE_URL =
        System.getProperty("bloom.test.database.url");
    private static final PostgreSQLContainer<?> POSTGRES = startPostgresWhenRequired();

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DocumentCounterRepository documentCounterRepository;

    @Autowired
    private ItemCategoryCounterRepository itemCategoryCounterRepository;

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private StockMovementRepository stockMovementRepository;

    @Autowired
    private StockMovementService stockMovementService;

    @Autowired
    private StockMovementQueryService stockMovementQueryService;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private SaleService saleService;

    @Autowired
    private StockAdjustmentService stockAdjustmentService;

    @Autowired
    private SaleRepository saleRepository;

    @Autowired
    private StockAdjustmentRepository stockAdjustmentRepository;

    @Autowired
    private StockTransferRepository stockTransferRepository;

    @Autowired
    private StockTransferService stockTransferService;

    @Autowired
    private SupplierRepository supplierRepository;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        if (POSTGRES != null) {
            registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
            registry.add("spring.datasource.username", POSTGRES::getUsername);
            registry.add("spring.datasource.password", POSTGRES::getPassword);
        } else {
            registry.add("spring.datasource.url", () -> EXTERNAL_DATABASE_URL);
            registry.add(
                "spring.datasource.username",
                () -> System.getProperty("bloom.test.database.username", "postgres")
            );
            registry.add(
                "spring.datasource.password",
                () -> System.getProperty("bloom.test.database.password", "postgres")
            );
        }
        registry.add("spring.jpa.properties.hibernate.generate_statistics", () -> "true");
    }

    @AfterAll
    static void stopPostgres() {
        if (POSTGRES != null) {
            POSTGRES.stop();
        }
    }

    @Test
    void appliesAllMigrationsAndRemovesOnlySupersededContracts() {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("23");

        List<Map<String, Object>> stockRows = jdbcTemplate.queryForList("""
            SELECT sku, stock_store, stock_warehouse,
                   base_unit_of_measure, fractional_quantity_allowed
            FROM items
            WHERE id BETWEEN 1 AND 6
            ORDER BY id
            """);

        assertThat(stockRows).hasSize(6);
        assertThat(stockRows)
            .extracting(row -> (BigDecimal) row.get("stock_store"))
            .containsExactly(
                new BigDecimal("50.0000"),
                new BigDecimal("400.0000"),
                new BigDecimal("0.0000"),
                new BigDecimal("10.0000"),
                new BigDecimal("30.0000"),
                new BigDecimal("10.0000")
            );
        assertThat(stockRows).allSatisfy(row -> {
            assertThat((BigDecimal) row.get("stock_store")).hasScaleOf(4);
            assertThat((BigDecimal) row.get("stock_warehouse")).isEqualByComparingTo("0.0000");
            assertThat(row.get("base_unit_of_measure")).isEqualTo("PIECE");
            assertThat(row.get("fractional_quantity_allowed")).isEqualTo(false);
        });

        assertThat(tableExists("item_audit_logs")).isFalse();
        assertThat(tableExists("stock_movement_legacy_audit_links")).isFalse();
        assertThat(columnExists("stock_movements", "reference_no")).isTrue();
        assertThat(columnExists("stock_movements", "adjustment_action_type")).isTrue();
        assertThat(columnIsNullable("stock_movements", "reference_no")).isFalse();
        assertThat(columnExists("items", "stock_quantity")).isFalse();
        assertThat(tableExists("suppliers")).isTrue();
        assertThat(columnExists("suppliers", "active")).isTrue();
        assertThat(columnExists("goods_receipts", "create_idempotency_key")).isTrue();
        assertThat(columnExists("goods_receipts", "create_request_hash")).isTrue();
        assertThat(columnExists("goods_receipts", "status")).isTrue();
        assertThat(columnExists("goods_receipts", "cancellation_reason")).isTrue();
        assertThat(columnExists("goods_receipts", "supplier_name")).isFalse();
        assertThat(columnExists("goods_receipts", "supplier_name_snapshot")).isTrue();
        assertThat(columnExists("goods_receipt_items", "base_unit_of_measure")).isTrue();
        assertThat(columnExists("goods_receipt_items", "line_total")).isTrue();
        assertThat(tableExists("cash_sessions")).isTrue();
        assertThat(tableExists("cash_movements")).isTrue();
        assertThat(tableExists("expenses")).isTrue();
        assertThat(tableExists("stock_transfers")).isTrue();
        assertThat(tableExists("stock_transfer_lines")).isTrue();
        assertThat(columnExists("cash_sessions", "version")).isTrue();
        assertThat(columnExists("cash_sessions", "opened_by_id")).isTrue();
        assertThat(columnExists("cash_sessions", "closed_by_id")).isTrue();
        assertThat(columnExists("cash_sessions", "expected_closing_cash")).isTrue();
        assertThat(columnExists("cash_sessions", "actual_closing_cash")).isTrue();
        assertThat(columnExists("cash_sessions", "difference")).isTrue();
        assertThat(columnExists("sales", "cash_session_id")).isTrue();
        assertThat(columnExists("sales", "change_amount")).isTrue();
        assertThat(columnExists("sales", "checkout_idempotency_key")).isTrue();
        assertThat(columnExists("sales", "checkout_request_hash")).isTrue();
        assertThat(columnExists("expenses", "version")).isTrue();
        assertThat(columnExists("expenses", "voided_at")).isTrue();
        assertThat(columnExists("expenses", "voided_by")).isTrue();
        assertThat(columnExists("expenses", "create_idempotency_key")).isTrue();
        assertThat(columnExists("expenses", "create_request_hash")).isTrue();
        assertThat(columnExists("item_category_counters", "version")).isFalse();
        assertThat(constraintExists(
            "item_category_counters",
            "uq_item_category_counters_category"
        )).isTrue();
        assertThat(constraintExists(
            "item_category_counters",
            "uq_item_category_counters_category_sequence"
        )).isFalse();
        assertThat(constraintExists(
            "stock_movements",
            "chk_stock_movements_balance_equation"
        )).isTrue();
        assertThat(constraintExists(
            "stock_movements",
            "chk_stock_movements_adjustment_action"
        )).isTrue();
        assertThat(indexExists("uq_stock_movements_sale_item_location")).isTrue();
        assertThat(indexExists("uq_stock_movements_goods_receipt_item_location")).isTrue();
        assertThat(indexExists("uq_stock_movements_goods_receipt_cancel_item_location")).isTrue();
        assertThat(indexExists("uq_stock_movements_transfer_item_location")).isTrue();
        assertThat(indexExists("idx_stock_transfers_history_order")).isTrue();
        assertThat(indexExists("idx_stock_transfer_lines_item_transfer")).isTrue();
        assertThat(indexExists("idx_stock_movements_history_order")).isTrue();
        assertThat(indexExists("idx_stock_movements_product_history")).isTrue();
        assertThat(indexExists("uq_cash_sessions_single_open")).isTrue();
        assertThat(indexExists("uq_cash_movements_idempotency_key")).isTrue();
        assertThat(indexExists("uq_cash_movements_expense_posting")).isTrue();
        assertThat(indexExists("uq_cash_movements_expense_reversal")).isTrue();
        assertThat(indexExists("uq_cash_movements_supplier_payment_posting")).isTrue();
        assertThat(indexExists("uq_cash_movements_supplier_payment_reversal")).isTrue();
        assertThat(indexExists("idx_supplier_payments_active_receipt")).isTrue();
        assertThat(indexExists("idx_supplier_payments_active_supplier")).isTrue();
        assertThat(constraintExists(
            "supplier_payments", "uq_supplier_payments_idempotency_key")).isTrue();
        assertThat(constraintExists(
            "expenses", "uq_expenses_create_idempotency_key")).isTrue();
        assertThat(constraintExists(
            "goods_receipts", "uq_goods_receipts_create_idempotency_key")).isTrue();
        assertThat(constraintExists(
            "sales", "uq_sales_checkout_idempotency_key")).isTrue();
        assertThat(constraintExists(
            "sales", "chk_sales_payment_settlement")).isTrue();
        assertThat(constraintExists(
            "stock_transfers", "uq_stock_transfers_request_key")).isTrue();
        assertThat(constraintExists(
            "item_category_counters", "chk_item_category_counters_sequence_nonnegative")).isTrue();
        assertThat(constraintExists(
            "sale_items", "chk_sale_items_location")).isTrue();
        assertThat(constraintExists(
            "stock_adjustment_items", "chk_stock_adjustment_items_location")).isTrue();
        assertThat(constraintExists(
            "goods_receipt_items", "chk_goods_receipt_items_location")).isTrue();
        assertThat(indexExists("idx_sales_cash_session_id")).isTrue();
        assertThat(triggerExists("sales", "trg_sales_immutable")).isTrue();
        assertThat(triggerExists("sale_items", "trg_sale_items_immutable")).isTrue();

        assertThat(foreignKeyDeleteRule("items", "fk_item_category")).isEqualTo("RESTRICT");
        assertThat(foreignKeyDeleteRule("sale_items", "fk_sale_items_sale")).isEqualTo("RESTRICT");
        assertThat(foreignKeyDeleteRule(
            "goods_receipt_items", "fk_goods_receipt_items_receipt")).isEqualTo("RESTRICT");

        assertThat(numericScale("items", "price")).isEqualTo(4);
        assertThat(numericScale("sales", "subtotal_amount")).isEqualTo(4);
        assertThat(numericScale("sales", "discount_amount")).isEqualTo(4);
        assertThat(numericScale("sales", "total_amount")).isEqualTo(4);
        assertThat(numericScale("sales", "paid_amount")).isEqualTo(4);
        assertThat(numericScale("sales", "change_amount")).isEqualTo(4);
        assertThat(numericScale("sale_items", "unit_price")).isEqualTo(4);
        assertThat(numericScale("sale_items", "subtotal")).isEqualTo(4);
        assertThat(numericScale("goods_receipts", "total_amount")).isEqualTo(4);
        assertThat(columnExists("goods_receipts", "paid_amount")).isFalse();
        assertThat(numericScale("supplier_payments", "amount")).isEqualTo(4);
        assertThat(numericScale("goods_receipt_items", "purchase_price")).isEqualTo(4);
        assertThat(numericScale("goods_receipt_items", "line_total")).isEqualTo(4);
        assertThat(numericScale("cash_sessions", "opening_cash")).isEqualTo(4);
        assertThat(numericScale("cash_sessions", "expected_closing_cash")).isEqualTo(4);
        assertThat(numericScale("cash_sessions", "actual_closing_cash")).isEqualTo(4);
        assertThat(numericScale("cash_sessions", "difference")).isEqualTo(4);
        assertThat(numericScale("cash_movements", "amount")).isEqualTo(4);
        assertThat(numericScale("expenses", "amount")).isEqualTo(4);
        assertThat(numericScale("items", "stock_store")).isEqualTo(4);
        assertThat(numericScale("items", "stock_warehouse")).isEqualTo(4);
        assertThat(numericScale("sale_items", "quantity")).isEqualTo(4);
        assertThat(numericScale("goods_receipt_items", "quantity")).isEqualTo(4);
        assertThat(numericScale("stock_adjustment_items", "change_quantity")).isEqualTo(4);
        assertThat(numericScale("stock_adjustment_items", "previous_stock")).isEqualTo(4);
        assertThat(numericScale("stock_adjustment_items", "new_stock")).isEqualTo(4);
        assertThat(numericScale("stock_movements", "quantity")).isEqualTo(4);
        assertThat(numericScale("stock_movements", "qty_before")).isEqualTo(4);
        assertThat(numericScale("stock_movements", "qty_after")).isEqualTo(4);
        assertThat(numericScale("stock_transfer_lines", "quantity")).isEqualTo(4);
        assertThat(numericPrecision("items", "price")).isEqualTo(19);
        assertThat(numericPrecision("sales", "total_amount")).isEqualTo(19);
        assertThat(numericPrecision("goods_receipts", "total_amount")).isEqualTo(19);
        assertThat(numericPrecision("supplier_payments", "amount")).isEqualTo(19);
        assertThat(columnExists("stock_transfer_lines", "item_sku")).isTrue();
        assertThat(columnExists("stock_transfer_lines", "item_name")).isTrue();
        assertThat(columnExists("stock_transfer_lines", "unit_of_measure")).isTrue();

        assertThatThrownBy(() -> jdbcTemplate.update("""
            UPDATE items SET stock_store = -0.0001 WHERE id = 1
            """))
            .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> jdbcTemplate.update("""
            INSERT INTO stock_movements (
                product_id, movement_type, source_type, source_id, reference_no, quantity,
                created_at, stock_location, qty_before, qty_after
            ) VALUES (1, 'IN', 'OPENING_BALANCE', 1, 'OPENING-1', 1.0000,
                      CURRENT_TIMESTAMP, 'STORE', 0.0000, 2.0000)
            """))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseRejectsInvalidPaymentFactsAndRecordedSaleMutation() {
        closeAnyOpenCashSession();
        Long sessionId = jdbcTemplate.queryForObject("""
            INSERT INTO cash_sessions (
                opened_by_id, opening_cash, expected_closing_cash,
                status, opened_at, version
            ) VALUES (1, 100.0000, 100.0000, 'OPEN', CURRENT_TIMESTAMP, 0)
            RETURNING id
            """, Long.class);
        String suffix = UUID.randomUUID().toString();

        try {
            assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO sales (
                    code, subtotal_amount, discount_amount, total_amount,
                    paid_amount, change_amount, payment_type, cash_session_id,
                    checkout_idempotency_key, checkout_request_hash, created_at
                ) VALUES (?, 100.0000, 0.0000, 100.0000,
                    5.0000, 0.0000, 'CASH', ?, ?, REPEAT('a', 64), CURRENT_TIMESTAMP)
                """, "INVALID-CASH-" + suffix, sessionId, "invalid-cash-" + suffix))
                .isInstanceOf(DataAccessException.class);

            assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO sales (
                    code, subtotal_amount, discount_amount, total_amount,
                    paid_amount, change_amount, payment_type, cash_session_id,
                    checkout_idempotency_key, checkout_request_hash, created_at
                ) VALUES (?, 100.0000, 0.0000, 100.0000,
                    500.0000, 400.0000, 'QRIS', ?, ?, REPEAT('b', 64), CURRENT_TIMESTAMP)
                """, "INVALID-QRIS-" + suffix, sessionId, "invalid-qris-" + suffix))
                .isInstanceOf(DataAccessException.class);

            Long saleId = jdbcTemplate.queryForObject("""
                INSERT INTO sales (
                    code, subtotal_amount, discount_amount, total_amount,
                    paid_amount, change_amount, payment_type, cash_session_id,
                    checkout_idempotency_key, checkout_request_hash, created_at
                ) VALUES (?, 100.0000, 0.0000, 100.0000,
                    120.0000, 20.0000, 'CASH', ?, ?, REPEAT('c', 64), CURRENT_TIMESTAMP)
                RETURNING id
                """, Long.class, "IMMUTABLE-SALE-" + suffix, sessionId,
                "immutable-sale-" + suffix);
            Long saleItemId = jdbcTemplate.queryForObject("""
                INSERT INTO sale_items (
                    sale_id, item_id, quantity, unit_price, subtotal, stock_location
                ) VALUES (?, 1, 1.0000, 100.0000, 100.0000, 'STORE')
                RETURNING id
                """, Long.class, saleId);

            assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE sales SET description = 'changed' WHERE id = ?", saleId))
                .isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE sale_items SET unit_price = 50.0000 WHERE id = ?", saleItemId))
                .isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM sale_items WHERE id = ?", saleItemId))
                .isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM sales WHERE id = ?", saleId))
                .isInstanceOf(DataAccessException.class);

            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sales WHERE id = ?", Long.class, saleId)).isEqualTo(1L);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sale_items WHERE id = ?", Long.class, saleItemId))
                .isEqualTo(1L);
        } finally {
            closeAnyOpenCashSession();
        }
    }

    @Test
    void saleHistoryAndDetailUseBoundedQueriesAndMinimalItemProjection() {
        closeAnyOpenCashSession();
        jdbcTemplate.update("""
            INSERT INTO cash_sessions (
                opened_by_id, opening_cash, expected_closing_cash,
                status, opened_at, version
            ) VALUES (1, 100.0000, 100.0000, 'OPEN', CURRENT_TIMESTAMP, 0)
            """);
        Long itemId = insertInventoryItem("SALE-READ", new BigDecimal("2.0000"));
        Item item = itemRepository.findById(itemId).orElseThrow();
        CreateSaleRequest request = CreateSaleRequest.builder()
            .paidAmount(new BigDecimal("10.0000"))
            .discountAmount(BigDecimal.ZERO)
            .paymentType(PaymentType.QRIS)
            .saleItemList(List.of(saleLine(item.getSku(), "1.0000")))
            .build();

        try {
            SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin", "ignored", List.of()));
            SaleResponse created = saleService.createSale(
                "sale-read-" + UUID.randomUUID(), request);
            Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

            statistics.clear();
            Page<SaleResponse> history = saleService.filterSales(
                FilterSaleRequest.builder().code(created.getCode()).build(),
                PageRequest.of(0, 10)
            );

            assertThat(history.getContent()).singleElement().satisfies(sale -> {
                assertThat(sale.getCode()).isEqualTo(created.getCode());
                assertThat(sale.getSaleItems()).singleElement().satisfies(line -> {
                    assertThat(line.getItem().getSku()).isEqualTo(item.getSku());
                    assertThat(line.getItem().getName()).isEqualTo(item.getName());
                    assertThat(line.getItem().getBaseUnitOfMeasure()).isEqualTo(UnitOfMeasure.PIECE);
                    assertThat(line.getUnitPrice()).isEqualByComparingTo("10.0000");
                });
            });
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(2L);

            statistics.clear();
            SaleResponse detail = saleService.getSaleDetails(created.getCode());
            assertThat(detail.getSaleItems()).singleElement().satisfies(line ->
                assertThat(line.getItem().getSku()).isEqualTo(item.getSku()));
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(1L);
        } finally {
            SecurityContextHolder.clearContext();
            closeAnyOpenCashSession();
        }
    }

    @Test
    @Transactional
    void supplierRepositoryFiltersLifecycleStateAndDetectsFinancialHistory() {
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Supplier activeSupplier = supplierRepository.saveAndFlush(Supplier.builder()
            .code("SUP-A-" + suffix)
            .name("Bloom Textile " + suffix)
            .contactNumber("021-555")
            .address("Jakarta")
            .active(true)
            .build());
        supplierRepository.saveAndFlush(Supplier.builder()
            .code("SUP-I-" + suffix)
            .name("Inactive Textile " + suffix)
            .active(false)
            .build());

        Page<Supplier> activeResults = supplierRepository.findAll(
            SupplierSpecification.filter(FilterSupplierRequest.builder()
                .query("bloom textile " + suffix.toLowerCase())
                .build()),
            PageRequest.of(0, 10)
        );
        Page<Supplier> inactiveResults = supplierRepository.findAll(
            SupplierSpecification.filter(FilterSupplierRequest.builder()
                .code("SUP-I-" + suffix)
                .active(false)
                .build()),
            PageRequest.of(0, 10)
        );
        Page<Supplier> defaultLifecycleResults = supplierRepository.findAll(
            SupplierSpecification.filter(FilterSupplierRequest.builder().build()),
            PageRequest.of(0, 100)
        );

        assertThat(activeResults.getContent())
            .extracting(Supplier::getCode)
            .containsExactly("SUP-A-" + suffix);
        assertThat(inactiveResults.getContent())
            .extracting(Supplier::getCode)
            .containsExactly("SUP-I-" + suffix);
        assertThat(defaultLifecycleResults.getContent())
            .extracting(Supplier::getCode)
            .contains("SUP-A-" + suffix)
            .doesNotContain("SUP-I-" + suffix);
        assertThat(supplierRepository.existsByCode("SUP-A-" + suffix)).isTrue();
        assertThat(supplierRepository.findByCode("SUP-A-" + suffix)).contains(activeSupplier);
        assertThat(applicationContext.getBean(com.bloom.app.persistence.repository.GoodsReceiptRepository.class)
            .existsBySupplierId(activeSupplier.getId())).isFalse();

        jdbcTemplate.update("""
            INSERT INTO goods_receipts (
                code, received_date, supplier_name_snapshot, description, created_at, created_by,
                supplier_id, total_amount, create_idempotency_key,
                create_request_hash, status, version
            ) VALUES (?, CURRENT_TIMESTAMP, ?, NULL, CURRENT_TIMESTAMP, 'test', ?, 10.0000,
                ?, REPEAT('0', 64), 'POSTED', 0)
            """, "GR-" + suffix, activeSupplier.getName(), activeSupplier.getId(),
            "test-receipt-" + suffix);

        assertThat(applicationContext.getBean(com.bloom.app.persistence.repository.GoodsReceiptRepository.class)
            .existsBySupplierId(activeSupplier.getId())).isTrue();
    }

    @Test
    void loadsApplicationContextWithHibernateValidationAndStringDocumentType() {
        assertThat(applicationContext).isNotNull();
        assertThat(applicationContext.getBean(ItemCategoryCounterRepository.class)).isNotNull();

        DocumentCounter counter = documentCounterRepository.saveAndFlush(
            DocumentCounter.builder()
                .documentType(DocumentType.SALE)
                .year(2026)
                .month(7)
                .currentSequence(1L)
                .build()
        );

        String storedDocumentType = jdbcTemplate.queryForObject(
            "SELECT document_type FROM document_counters WHERE id = ?",
            String.class,
            counter.getId()
        );
        assertThat(storedDocumentType).isEqualTo("SALE");
    }

    @Test
    void allocatesItemCategorySequencesAtomically() {
        String categoryCode = "CONCURRENT-" + UUID.randomUUID();
        Long categoryId = jdbcTemplate.queryForObject(
            """
            INSERT INTO item_categories (name, code, active)
            VALUES ('Concurrent allocation test', ?, TRUE)
            RETURNING id
            """,
            Long.class,
            categoryCode
        );

        int allocationCount = 12;
        ExecutorService executor = Executors.newFixedThreadPool(6);
        List<Long> allocatedSequences;
        try {
            List<CompletableFuture<Long>> allocations = Stream.generate(() ->
                    CompletableFuture.supplyAsync(
                        () -> itemCategoryCounterRepository.incrementAndGetSequence(categoryId),
                        executor
                    )
                )
                .limit(allocationCount)
                .toList();

            allocatedSequences = allocations.stream()
                .map(CompletableFuture::join)
                .toList();
        } finally {
            executor.shutdownNow();
        }

        assertThat(allocatedSequences).containsExactlyInAnyOrderElementsOf(
            LongStream.rangeClosed(1, allocationCount).boxed().toList()
        );
        assertThat(jdbcTemplate.queryForObject(
            "SELECT current_sequence FROM item_category_counters WHERE item_category_id = ?",
            Long.class,
            categoryId
        )).isEqualTo(allocationCount);
    }

    @Test
    void enforcesSingleGlobalOpenCashSessionAndRequiredExpenseSession() {
        closeAnyOpenCashSession();
        assertThat(columnIsNullable("expenses", "cash_session_id")).isFalse();

        jdbcTemplate.update("""
            INSERT INTO cash_sessions (
                opened_by_id, opening_cash, expected_closing_cash, status, opened_at, version
            ) VALUES (1, 100.0000, 100.0000, 'OPEN', CURRENT_TIMESTAMP, 0)
            """);

        assertThatThrownBy(() -> jdbcTemplate.update("""
            INSERT INTO cash_sessions (
                opened_by_id, opening_cash, expected_closing_cash, status, opened_at, version
            ) VALUES (1, 200.0000, 200.0000, 'OPEN', CURRENT_TIMESTAMP, 0)
            """))
            .isInstanceOf(DataIntegrityViolationException.class);

        closeAnyOpenCashSession();
    }

    @Test
    void rejectsOversizedLedgerReferenceBeforeChangingBalance() {
        Long itemId = insertInventoryItem("ROLLBACK", new BigDecimal("1.0000"));
        Item item = itemRepository.findById(itemId).orElseThrow();
        Sale sale = Sale.builder()
            .id(itemId)
            .code("X".repeat(101))
            .items(List.of(SaleItem.builder()
                .item(item)
                .quantity(new BigDecimal("1.0000"))
                .stockLocation(StockLocation.STORE)
                .build()))
            .build();

        assertThatThrownBy(() -> stockMovementService.recordSaleMovements(sale))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Movement reference must not exceed 100 characters");

        assertThat(itemRepository.findById(itemId).orElseThrow().getStockStore())
            .isEqualByComparingTo("1.0000");
        assertThat(stockMovementRepository.findByProductId(itemId)).isEmpty();
    }

    @Test
    void filtersStockMovementRepositoryWithoutNPlusOneQueries() {
        Long itemId = insertInventoryItem("LEDGER-QUERY", new BigDecimal("5.0000"));
        Long otherItemId = insertInventoryItem("LEDGER-QUERY-OTHER", new BigDecimal("5.0000"));
        String sku = jdbcTemplate.queryForObject(
            "SELECT sku FROM items WHERE id = ?", String.class, itemId);
        Instant first = Instant.parse("2098-08-10T10:00:00Z");
        Instant second = Instant.parse("2098-08-11T10:00:00Z");

        insertStockMovement(itemId, MovementType.OUT, MovementSourceType.SALE, 91L,
            StockLocation.STORE, first, "SALE-REF-91");
        insertStockMovement(itemId, MovementType.OUT, MovementSourceType.SALE, 92L,
            StockLocation.STORE, second, "SALE-REF-92");
        insertStockMovement(otherItemId, MovementType.OUT, MovementSourceType.SALE, 93L,
            StockLocation.STORE, second, "SALE-REF-93");
        insertStockMovement(itemId, MovementType.IN, MovementSourceType.RETURN, 94L,
            StockLocation.WAREHOUSE, second, "RETURN-REF-94");

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        Page<StockMovementResponse> result = stockMovementQueryService.filterMovements(
            FilterStockMovementRequest.builder()
                .itemId(itemId)
                .itemSku("  " + sku.toLowerCase() + "  ")
                .sourceType(MovementSourceType.SALE)
                .movementType(MovementType.OUT)
                .location(StockLocation.STORE)
                .startDate(Instant.parse("2098-08-10T00:00:00Z"))
                .endDate(Instant.parse("2098-08-12T00:00:00Z"))
                .reference(" ref ")
                .build(),
            PageRequest.of(0, 1)
        );

        assertThat(result.getTotalElements()).isEqualTo(2);
        assertThat(result.getContent()).singleElement().satisfies(movement -> {
            assertThat(movement.getReferenceNo()).isEqualTo("SALE-REF-92");
            assertThat(movement.getItem().getSku()).isEqualTo(sku);
            assertThat(movement.getItem().getCategory()).isNotNull();
            assertThat(movement.getLocation()).isEqualTo(StockLocation.STORE);
        });
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(2L);
        assertThat(stockMovementQueryService.filterMovements(
            FilterStockMovementRequest.builder().itemId(itemId).reference("_").build(),
            PageRequest.of(0, 10)).getContent()).isEmpty();
        assertThat(stockMovementQueryService.filterMovements(
            FilterStockMovementRequest.builder().itemId(itemId).reference("%").build(),
            PageRequest.of(0, 10)).getContent()).isEmpty();
    }

    @Test
    void treatsStockMovementEndDateAsAnExactInclusiveInstant() {
        Long itemId = insertInventoryItem("LEDGER-END-INSTANT", new BigDecimal("5.0000"));
        Instant boundary = Instant.parse("2098-08-31T23:59:59Z");
        Long includedId = insertStockMovement(
            itemId, MovementType.OUT, MovementSourceType.RETURN, 91_001L,
            StockLocation.STORE, boundary, "RETURN-AT-BOUNDARY");
        insertStockMovement(
            itemId, MovementType.OUT, MovementSourceType.RETURN, 91_002L,
            StockLocation.STORE, boundary.plusMillis(500), "RETURN-AFTER-BOUNDARY");

        Page<StockMovementResponse> result = stockMovementQueryService.filterMovements(
            FilterStockMovementRequest.builder().itemId(itemId).endDate(boundary).build(),
            PageRequest.of(0, 10)
        );

        assertThat(result.getContent())
            .extracting(StockMovementResponse::getId)
            .containsExactly(includedId);
    }

    @Test
    void oneOfTwoConcurrentSaleDeductionsFailsWithDomainConflict() throws Exception {
        Long itemId = insertInventoryItem("CONCURRENCY", new BigDecimal("1.0000"));
        Item firstView = itemRepository.findById(itemId).orElseThrow();
        Item secondView = itemRepository.findById(itemId).orElseThrow();
        Sale firstSale = concurrentSale(itemId + 10_000, firstView);
        Sale secondSale = concurrentSale(itemId + 20_000, secondView);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        List<RuntimeException> outcomes;
        try {
            List<CompletableFuture<RuntimeException>> attempts = List.of(firstSale, secondSale).stream()
                .map(sale -> CompletableFuture.supplyAsync(() -> {
                    ready.countDown();
                    try {
                        start.await(10, TimeUnit.SECONDS);
                        stockMovementService.recordSaleMovements(sale);
                        return null;
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        return new IllegalStateException(exception);
                    } catch (RuntimeException exception) {
                        return exception;
                    }
                }, executor))
                .toList();

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            outcomes = attempts.stream().map(CompletableFuture::join).toList();
        } finally {
            start.countDown();
            executor.shutdownNow();
        }

        assertThat(outcomes).filteredOn(java.util.Objects::isNull).hasSize(1);
        assertThat(outcomes).filteredOn(StockConcurrencyException.class::isInstance).hasSize(1);
        assertThat(itemRepository.findById(itemId).orElseThrow().getStockStore())
            .isEqualByComparingTo("0.2500");
        assertThat(stockMovementRepository.findByProductId(itemId)).hasSize(1);
    }

    @Test
    @Transactional
    void createsAggregatedFractionalSaleWithSnapshotsAndOneDeduction() {
        closeAnyOpenCashSession();
        Long sessionId = jdbcTemplate.queryForObject("""
            INSERT INTO cash_sessions (
                opened_by_id, opening_cash, expected_closing_cash,
                status, opened_at, version
            ) VALUES (1, 100.0000, 100.0000, 'OPEN', CURRENT_TIMESTAMP, 0)
            RETURNING id
            """, Long.class);
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("admin", "ignored", List.of()));
        Long itemId = insertInventoryItem("SALE-INTEGRATION", new BigDecimal("1.0000"));
        Item item = itemRepository.findById(itemId).orElseThrow();
        CreateSaleRequest request = CreateSaleRequest.builder()
            .paidAmount(new BigDecimal("7.5000"))
            .discountAmount(BigDecimal.ZERO)
            .paymentType(PaymentType.CASH)
            .saleItemList(List.of(
                saleLine(item.getSku(), "0.2500"),
                saleLine(item.getSku(), "0.5000")
            ))
            .build();

        SaleResponse response;
        try {
            response = saleService.createSale("sale-integration-" + UUID.randomUUID(), request);
        } finally {
            SecurityContextHolder.clearContext();
        }

        Sale savedSale = saleRepository.findByCode(response.getCode()).orElseThrow();
        assertThat(savedSale.getItems()).hasSize(1);
        assertThat(savedSale.getItems().getFirst().getQuantity()).isEqualByComparingTo("0.7500");
        assertThat(savedSale.getItems().getFirst().getUnitPrice()).isEqualByComparingTo("10.0000");
        assertThat(savedSale.getItems().getFirst().getSubtotal()).isEqualByComparingTo("7.5000");
        assertThat(savedSale.getTotalAmount()).isEqualByComparingTo("7.5000");
        assertThat(savedSale.getCashSession().getId()).isEqualTo(sessionId);
        assertThat(response.getSessionId()).isEqualTo(sessionId);
        assertThat(response.getChangeAmount()).isEqualByComparingTo("0.0000");
        assertThat(itemRepository.findById(itemId).orElseThrow().getStockStore())
            .isEqualByComparingTo("0.2500");

        var movements = stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.SALE, savedSale.getId());
        assertThat(movements).singleElement().satisfies(movement -> {
            assertThat(movement.getMovementType()).isEqualTo(MovementType.OUT);
            assertThat(movement.getQuantity()).isEqualByComparingTo("0.7500");
            assertThat(movement.getQtyBefore()).isEqualByComparingTo("1.0000");
            assertThat(movement.getQtyAfter()).isEqualByComparingTo("0.2500");
        });

        stockMovementService.recordSaleMovements(savedSale);
        assertThat(itemRepository.findById(itemId).orElseThrow().getStockStore())
            .isEqualByComparingTo("0.2500");
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.SALE, savedSale.getId())).hasSize(1);
    }

    @Test
    @Transactional
    void createsCorrectionAsAbsoluteTargetWithDerivedMovement() {
        Long itemId = insertInventoryItem("CORRECTION-INTEGRATION", new BigDecimal("1.0000"));
        Item item = itemRepository.findById(itemId).orElseThrow();
        CreateStockAdjustmentRequest request = CreateStockAdjustmentRequest.builder()
            .reason("Physical count")
            .items(List.of(StockAdjustmentItemRequest.builder()
                .itemSku(item.getSku())
                .changeQuantity(new BigDecimal("0.2500"))
                .actionType(StockAdjustmentActionType.CORRECTION)
                .stockLocation(StockLocation.STORE)
                .build()))
            .build();

        CreateStockAdjustmentResponse postingResponse = stockAdjustmentService.createStockAdjustment(request);
        StockAdjustmentResponse response = postingResponse.getAdjustment();

        var adjustment = stockAdjustmentRepository
            .findByStockAdjustmentCode(response.getStockAdjustmentCode()).orElseThrow();
        assertThat(adjustment.getItems()).singleElement().satisfies(adjustmentItem -> {
            assertThat(adjustmentItem.getChangeQuantity()).isEqualByComparingTo("0.2500");
            assertThat(adjustmentItem.getPreviousStock()).isEqualByComparingTo("1.0000");
            assertThat(adjustmentItem.getNewStock()).isEqualByComparingTo("0.2500");
        });
        assertThat(itemRepository.findById(itemId).orElseThrow().getStockStore())
            .isEqualByComparingTo("0.2500");
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.STOCK_ADJUSTMENT, adjustment.getId()))
            .singleElement()
            .satisfies(movement -> {
                assertThat(movement.getMovementType()).isEqualTo(MovementType.OUT);
                assertThat(movement.getQuantity()).isEqualByComparingTo("0.7500");
                assertThat(movement.getQtyBefore()).isEqualByComparingTo("1.0000");
                assertThat(movement.getQtyAfter()).isEqualByComparingTo("0.2500");
                assertThat(movement.getAdjustmentActionType())
                    .isEqualTo(StockAdjustmentActionType.CORRECTION);
            });
        assertThat(postingResponse.getMovements()).singleElement().satisfies(movement -> {
            assertThat(movement.getId()).isNotNull();
            assertThat(movement.getSourceType()).isEqualTo(MovementSourceType.STOCK_ADJUSTMENT);
            assertThat(movement.getSourceId()).isEqualTo(adjustment.getId());
            assertThat(movement.getReferenceNo()).isEqualTo(response.getStockAdjustmentCode());
            assertThat(movement.getLocation()).isEqualTo(StockLocation.STORE);
            assertThat(movement.getQtyBefore()).isEqualByComparingTo("1.0000");
            assertThat(movement.getQtyAfter()).isEqualByComparingTo("0.2500");
        });
    }

    @Test
    void rollsBackMultiLineAdjustmentWhenMovementPersistenceFails() {
        Long firstItemId = insertInventoryItem("ADJUSTMENT-ROLLBACK-FIRST", new BigDecimal("5.0000"));
        Long failingItemId = insertInventoryItem("ADJUSTMENT-ROLLBACK-SECOND", new BigDecimal("3.0000"));
        Item firstItem = itemRepository.findById(firstItemId).orElseThrow();
        Item failingItem = itemRepository.findById(failingItemId).orElseThrow();
        long adjustmentCountBefore = stockAdjustmentRepository.count();

        CreateStockAdjustmentRequest request = CreateStockAdjustmentRequest.builder()
            .reason("Injected movement failure")
            .items(List.of(
                StockAdjustmentItemRequest.builder()
                    .itemSku(firstItem.getSku())
                    .changeQuantity(new BigDecimal("1.0000"))
                    .actionType(StockAdjustmentActionType.REMOVE)
                    .stockLocation(StockLocation.STORE)
                    .build(),
                StockAdjustmentItemRequest.builder()
                    .itemSku(failingItem.getSku())
                    .changeQuantity(new BigDecimal("1.0000"))
                    .actionType(StockAdjustmentActionType.REMOVE)
                    .stockLocation(StockLocation.STORE)
                    .build()))
            .build();

        jdbcTemplate.execute("""
            CREATE OR REPLACE FUNCTION fail_stock_adjustment_movement()
            RETURNS trigger AS $$
            BEGIN
                IF NEW.source_type = 'STOCK_ADJUSTMENT'
                   AND NEW.product_id = %d THEN
                    RAISE EXCEPTION 'injected stock adjustment movement failure';
                END IF;
                RETURN NEW;
            END;
            $$ LANGUAGE plpgsql
            """.formatted(failingItemId));
        jdbcTemplate.execute("""
            CREATE TRIGGER trg_fail_stock_adjustment_movement
            BEFORE INSERT ON stock_movements
            FOR EACH ROW EXECUTE FUNCTION fail_stock_adjustment_movement()
            """);

        try {
            assertThatThrownBy(() -> stockAdjustmentService.createStockAdjustment(request))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("injected stock adjustment movement failure");
        } finally {
            jdbcTemplate.execute(
                "DROP TRIGGER IF EXISTS trg_fail_stock_adjustment_movement ON stock_movements");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_stock_adjustment_movement()");
        }

        assertThat(stockAdjustmentRepository.count()).isEqualTo(adjustmentCountBefore);
        assertThat(itemRepository.findById(firstItemId).orElseThrow().getStockStore())
            .isEqualByComparingTo("5.0000");
        assertThat(itemRepository.findById(failingItemId).orElseThrow().getStockStore())
            .isEqualByComparingTo("3.0000");
        assertThat(jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*) FROM stock_movements
            WHERE source_type = 'STOCK_ADJUSTMENT' AND product_id IN (?, ?)
            """,
            Long.class,
            firstItemId,
            failingItemId
        )).isZero();
    }

    @Test
    void createsMultiLineTransferAndReplaysIdenticalRequestWithoutMoreMovements() {
        Long firstItemId = insertInventoryItem("TRANSFER-FIRST", new BigDecimal("5.0000"));
        Long secondItemId = insertInventoryItem("TRANSFER-SECOND", new BigDecimal("3.0000"));
        Item firstItem = itemRepository.findById(firstItemId).orElseThrow();
        Item secondItem = itemRepository.findById(secondItemId).orElseThrow();
        String requestKey = "transfer-" + UUID.randomUUID();
        CreateStockTransferRequest request = transferRequest(
            "Store replenishment",
            transferLine(firstItem.getSku(), "1.2500"),
            transferLine(secondItem.getSku(), "0.5000")
        );

        StockTransferResponse created = stockTransferService.createStockTransfer(requestKey, request);
        StockTransfer saved = stockTransferRepository.findByRequestKey(requestKey).orElseThrow();

        assertThat(created.getId()).isEqualTo(saved.getId());
        assertThat(created.getCode()).isEqualTo(saved.getCode());
        assertThat(created.getRequestKey()).isEqualTo(requestKey);
        assertThat(created.getSourceLocation()).isEqualTo(StockLocation.STORE);
        assertThat(created.getDestinationLocation()).isEqualTo(StockLocation.WAREHOUSE);
        assertThat(created.getLines()).hasSize(2);
        assertThat(created.getLines()).extracting(line -> line.getItemSku())
            .containsExactly(firstItem.getSku(), secondItem.getSku());
        assertThat(created.getLines()).extracting(line -> line.getItemName())
            .containsExactly(firstItem.getName(), secondItem.getName());
        assertThat(created.getLines()).extracting(line -> line.getUnitOfMeasure())
            .containsOnly(UnitOfMeasure.PIECE);
        assertThat(saved.getLines()).extracting(line -> line.getQuantity())
            .containsExactlyInAnyOrder(new BigDecimal("1.2500"), new BigDecimal("0.5000"));

        assertThat(itemRepository.findById(firstItemId).orElseThrow()).satisfies(item -> {
            assertThat(item.getStockStore()).isEqualByComparingTo("3.7500");
            assertThat(item.getStockWarehouse()).isEqualByComparingTo("1.2500");
        });
        assertThat(itemRepository.findById(secondItemId).orElseThrow()).satisfies(item -> {
            assertThat(item.getStockStore()).isEqualByComparingTo("2.5000");
            assertThat(item.getStockWarehouse()).isEqualByComparingTo("0.5000");
        });

        var movements = stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.TRANSFER, saved.getId());
        assertThat(movements).hasSize(4);
        assertThat(movements).allSatisfy(movement -> {
            assertThat(movement.getSourceType()).isEqualTo(MovementSourceType.TRANSFER);
            assertThat(movement.getSourceId()).isEqualTo(saved.getId());
            assertThat(movement.getReferenceNo()).isEqualTo(saved.getCode());
        });
        assertThat(movements).filteredOn(movement -> movement.getMovementType() == MovementType.OUT)
            .extracting(movement -> movement.getStockLocation())
            .containsOnly(StockLocation.STORE);
        assertThat(movements).filteredOn(movement -> movement.getMovementType() == MovementType.IN)
            .extracting(movement -> movement.getStockLocation())
            .containsOnly(StockLocation.WAREHOUSE);
        String renamedSku = "RENAMED-" + UUID.randomUUID();
        jdbcTemplate.update(
            "UPDATE items SET name = ?, sku = ?, version = version + 1 WHERE id = ?",
            "Renamed after transfer",
            renamedSku,
            firstItemId
        );

        StockTransferResponse replayed = stockTransferService.createStockTransfer(requestKey, request);
        // Transfer snapshots and ledger facts remain stable. The additive movement
        // item field follows StockMovementResponse and contains current item metadata.
        assertThat(replayed).usingRecursiveComparison()
            .ignoringFieldsMatchingRegexes("movements.*\\.item.*")
            .isEqualTo(created);
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.TRANSFER, saved.getId())).hasSize(4);

        CreateStockTransferRequest changedRequest = transferRequest(
            "Different semantic request",
            transferLine(firstItem.getSku(), "1.2500"),
            transferLine(secondItem.getSku(), "0.5000")
        );
        assertThatThrownBy(() -> stockTransferService.createStockTransfer(requestKey, changedRequest))
            .isInstanceOf(IdempotencyConflictException.class)
            .hasMessage("Idempotency key has already been used for a different stock transfer request");
    }

    @Test
    void rollsBackCompleteMultiLineTransferWhenInjectedInboundWriteFails() {
        Long firstItemId = insertInventoryItem("TRANSFER-ROLLBACK-FIRST", new BigDecimal("5.0000"));
        Long failingItemId = insertInventoryItem("TRANSFER-ROLLBACK-SECOND", new BigDecimal("3.0000"));
        Item firstItem = itemRepository.findById(firstItemId).orElseThrow();
        Item failingItem = itemRepository.findById(failingItemId).orElseThrow();
        String requestKey = "transfer-rollback-" + UUID.randomUUID();
        CreateStockTransferRequest request = transferRequest(
            "Injected failure",
            transferLine(firstItem.getSku(), "1.0000"),
            transferLine(failingItem.getSku(), "1.0000")
        );

        jdbcTemplate.execute("""
            CREATE OR REPLACE FUNCTION fail_stock_transfer_inbound()
            RETURNS trigger AS $$
            BEGIN
                IF NEW.source_type = 'TRANSFER'
                   AND NEW.movement_type = 'IN'
                   AND NEW.product_id = %d THEN
                    RAISE EXCEPTION 'injected transfer inbound failure';
                END IF;
                RETURN NEW;
            END;
            $$ LANGUAGE plpgsql
            """.formatted(failingItemId));
        jdbcTemplate.execute("""
            CREATE TRIGGER trg_fail_stock_transfer_inbound
            BEFORE INSERT ON stock_movements
            FOR EACH ROW EXECUTE FUNCTION fail_stock_transfer_inbound()
            """);

        try {
            assertThatThrownBy(() -> stockTransferService.createStockTransfer(requestKey, request))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("injected transfer inbound failure");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fail_stock_transfer_inbound ON stock_movements");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_stock_transfer_inbound()");
        }

        assertThat(stockTransferRepository.findByRequestKey(requestKey)).isEmpty();
        assertThat(itemRepository.findById(firstItemId).orElseThrow()).satisfies(item -> {
            assertThat(item.getStockStore()).isEqualByComparingTo("5.0000");
            assertThat(item.getStockWarehouse()).isEqualByComparingTo("0.0000");
        });
        assertThat(itemRepository.findById(failingItemId).orElseThrow()).satisfies(item -> {
            assertThat(item.getStockStore()).isEqualByComparingTo("3.0000");
            assertThat(item.getStockWarehouse()).isEqualByComparingTo("0.0000");
        });
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id IN (?, ?)",
            Long.class,
            firstItemId,
            failingItemId
        )).isZero();
    }

    @Test
    void serializesConcurrentIdenticalRequestKeysAndWritesMovementsOnce() throws Exception {
        Long itemId = insertInventoryItem("TRANSFER-CONCURRENT-RETRY", new BigDecimal("2.0000"));
        Item item = itemRepository.findById(itemId).orElseThrow();
        String requestKey = "transfer-concurrent-" + UUID.randomUUID();
        CreateStockTransferRequest request = transferRequest(
            "Concurrent retry",
            transferLine(item.getSku(), "0.5000")
        );
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        List<StockTransferResponse> results;
        try {
            List<CompletableFuture<StockTransferResponse>> attempts = Stream.generate(() ->
                    CompletableFuture.supplyAsync(() -> {
                        ready.countDown();
                        try {
                            start.await(10, TimeUnit.SECONDS);
                            return stockTransferService.createStockTransfer(requestKey, request);
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(exception);
                        }
                    }, executor)
                )
                .limit(2)
                .toList();

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            results = attempts.stream().map(CompletableFuture::join).toList();
        } finally {
            start.countDown();
            executor.shutdownNow();
        }

        assertThat(results).extracting(StockTransferResponse::getId).containsOnly(results.getFirst().getId());
        assertThat(results.get(1)).usingRecursiveComparison()
            .ignoringFieldsMatchingRegexes("movements.*\\.item.updatedAt")
            .isEqualTo(results.getFirst());
        StockTransfer transfer = stockTransferRepository.findByRequestKey(requestKey).orElseThrow();
        assertThat(stockMovementRepository.findBySourceTypeAndSourceId(
            MovementSourceType.TRANSFER, transfer.getId())).hasSize(2);
        assertThat(itemRepository.findById(itemId).orElseThrow()).satisfies(reloaded -> {
            assertThat(reloaded.getStockStore()).isEqualByComparingTo("1.5000");
            assertThat(reloaded.getStockWarehouse()).isEqualByComparingTo("0.5000");
        });
    }

    @Test
    @Transactional
    void discoversTransferHistoryWithDeterministicPaginationAndEveryFilter() {
        String unique = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Long firstItemId = insertInventoryItem("HISTORY-FIRST-" + unique, new BigDecimal("5.0000"));
        Long secondItemId = insertInventoryItem("HISTORY-SECOND-" + unique, new BigDecimal("5.0000"));
        Instant tiedAt = Instant.parse("2099-01-01T10:00:00Z");
        Instant newestAt = Instant.parse("2099-01-02T10:00:00Z");
        String firstCode = "ST/HISTORY/" + unique + "/A";
        String secondCode = "ST/HISTORY/" + unique + "/B";
        String newestCode = "ST/HISTORY/" + unique + "/C";

        Long firstId = insertHistoryTransfer(
            firstCode, StockLocation.STORE, StockLocation.WAREHOUSE,
            "Two lines", "history-user-a", tiedAt, firstItemId, secondItemId);
        Long secondId = insertHistoryTransfer(
            secondCode, StockLocation.WAREHOUSE, StockLocation.STORE,
            "Same timestamp", "history-user-b", tiedAt, firstItemId);
        Long newestId = insertHistoryTransfer(
            newestCode, StockLocation.STORE, StockLocation.WAREHOUSE,
            "Newest", "history-user-c", newestAt, secondItemId);

        FilterStockTransferRequest historyWindow = FilterStockTransferRequest.builder()
            .createdFrom(Instant.parse("2099-01-01T00:00:00Z"))
            .createdTo(Instant.parse("2099-01-03T00:00:00Z"))
            .build();
        Page<StockTransferSummaryResponse> ordered = stockTransferService.listStockTransfers(
            historyWindow, PageRequest.of(0, 3));
        assertThat(ordered.getContent()).extracting(StockTransferSummaryResponse::getId)
            .containsExactly(newestId, secondId, firstId);
        assertThat(ordered.getContent()).extracting(StockTransferSummaryResponse::getLineCount)
            .containsExactly(1L, 1L, 2L);

        Page<StockTransferSummaryResponse> firstItemFirstPage = stockTransferService.listStockTransfers(
            FilterStockTransferRequest.builder()
                .itemId(firstItemId)
                .createdFrom(historyWindow.getCreatedFrom())
                .createdTo(historyWindow.getCreatedTo())
                .build(),
            PageRequest.of(0, 1)
        );
        assertThat(firstItemFirstPage.getTotalElements()).isEqualTo(2);
        assertThat(firstItemFirstPage.getTotalPages()).isEqualTo(2);
        assertThat(firstItemFirstPage.getContent()).extracting(StockTransferSummaryResponse::getId)
            .containsExactly(secondId);
        assertThat(stockTransferService.listStockTransfers(
            FilterStockTransferRequest.builder()
                .itemId(firstItemId)
                .createdFrom(historyWindow.getCreatedFrom())
                .createdTo(historyWindow.getCreatedTo())
                .build(),
            PageRequest.of(1, 1)
        ).getContent()).extracting(StockTransferSummaryResponse::getId)
            .containsExactly(firstId);

        assertThat(stockTransferService.listStockTransfers(
            FilterStockTransferRequest.builder()
                .code(" st / history / " + unique.toLowerCase() + " / a ")
                .build(), PageRequest.of(0, 10)).getContent())
            .extracting(StockTransferSummaryResponse::getId)
            .containsExactly(firstId);
        assertThat(stockTransferService.listStockTransfers(
            FilterStockTransferRequest.builder()
                .sourceLocation(StockLocation.WAREHOUSE)
                .createdFrom(historyWindow.getCreatedFrom())
                .createdTo(historyWindow.getCreatedTo())
                .build(), PageRequest.of(0, 10)).getContent())
            .extracting(StockTransferSummaryResponse::getId)
            .containsExactly(secondId);
        assertThat(stockTransferService.listStockTransfers(
            FilterStockTransferRequest.builder()
                .destinationLocation(StockLocation.WAREHOUSE)
                .createdFrom(historyWindow.getCreatedFrom())
                .createdTo(historyWindow.getCreatedTo())
                .build(), PageRequest.of(0, 10)).getContent())
            .extracting(StockTransferSummaryResponse::getId)
            .containsExactly(newestId, firstId);
        assertThat(stockTransferService.listStockTransfers(
            FilterStockTransferRequest.builder().createdFrom(newestAt).build(),
            PageRequest.of(0, 10)).getContent())
            .extracting(StockTransferSummaryResponse::getId)
            .containsExactly(newestId);
        assertThat(stockTransferService.listStockTransfers(
            FilterStockTransferRequest.builder()
                .createdFrom(historyWindow.getCreatedFrom()).createdTo(tiedAt).build(),
            PageRequest.of(0, 10)).getContent())
            .extracting(StockTransferSummaryResponse::getId)
            .containsExactly(secondId, firstId);

        StockTransferResponse detail = stockTransferService.getStockTransferDetails(firstCode);
        assertThat(detail.getCode()).isEqualTo(firstCode);
        assertThat(detail.getCreatedBy()).isEqualTo("history-user-a");
        assertThat(detail.getLines()).hasSize(2);
        String snapshottedName = detail.getLines().getFirst().getItemName();
        jdbcTemplate.update("UPDATE items SET name = ? WHERE id = ?", "Changed later", firstItemId);
        assertThat(stockTransferService.getStockTransferDetails(firstCode).getLines())
            .extracting(line -> line.getItemName())
            .contains(snapshottedName);
        assertThatThrownBy(() -> stockTransferService.getStockTransferDetails("TRF-NOT-FOUND"))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasMessage("Stock transfer not found: TRF-NOT-FOUND");
    }

    private boolean tableExists(String tableName) {
        Boolean exists = jdbcTemplate.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1
                FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name = ?
            )
            """,
            Boolean.class,
            tableName
        );
        return Boolean.TRUE.equals(exists);
    }

    private int numericScale(String tableName, String columnName) {
        Integer scale = jdbcTemplate.queryForObject(
            """
            SELECT numeric_scale
            FROM information_schema.columns
            WHERE table_schema = 'public'
              AND table_name = ?
              AND column_name = ?
            """,
            Integer.class,
            tableName,
            columnName
        );
        return scale == null ? -1 : scale;
    }

    private int numericPrecision(String tableName, String columnName) {
        Integer precision = jdbcTemplate.queryForObject(
            """
            SELECT numeric_precision
            FROM information_schema.columns
            WHERE table_schema = 'public'
              AND table_name = ?
              AND column_name = ?
            """,
            Integer.class,
            tableName,
            columnName
        );
        return precision == null ? -1 : precision;
    }

    private String foreignKeyDeleteRule(String tableName, String constraintName) {
        return jdbcTemplate.queryForObject(
            """
            SELECT rc.delete_rule
            FROM information_schema.referential_constraints rc
            WHERE rc.constraint_schema = 'public'
              AND rc.constraint_name = ?
              AND rc.constraint_name IN (
                  SELECT tc.constraint_name
                  FROM information_schema.table_constraints tc
                  WHERE tc.table_schema = 'public'
                    AND tc.table_name = ?
              )
            """,
            String.class,
            constraintName,
            tableName
        );
    }

    private boolean columnIsNullable(String tableName, String columnName) {
        String nullable = jdbcTemplate.queryForObject(
            """
            SELECT is_nullable
            FROM information_schema.columns
            WHERE table_schema = 'public'
              AND table_name = ?
              AND column_name = ?
            """,
            String.class,
            tableName,
            columnName
        );
        return "YES".equals(nullable);
    }

    private boolean columnExists(String tableName, String columnName) {
        Boolean exists = jdbcTemplate.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1
                FROM information_schema.columns
                WHERE table_schema = 'public'
                  AND table_name = ?
                  AND column_name = ?
            )
            """,
            Boolean.class,
            tableName,
            columnName
        );
        return Boolean.TRUE.equals(exists);
    }

    private boolean constraintExists(String tableName, String constraintName) {
        Boolean exists = jdbcTemplate.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1
                FROM information_schema.table_constraints
                WHERE table_schema = 'public'
                  AND table_name = ?
                  AND constraint_name = ?
            )
            """,
            Boolean.class,
            tableName,
            constraintName
        );
        return Boolean.TRUE.equals(exists);
    }

    private boolean triggerExists(String tableName, String triggerName) {
        Boolean exists = jdbcTemplate.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1
                FROM pg_trigger database_trigger
                JOIN pg_class relation ON relation.oid = database_trigger.tgrelid
                JOIN pg_namespace schema_name ON schema_name.oid = relation.relnamespace
                WHERE schema_name.nspname = 'public'
                  AND relation.relname = ?
                  AND database_trigger.tgname = ?
                  AND NOT database_trigger.tgisinternal
            )
            """,
            Boolean.class,
            tableName,
            triggerName
        );
        return Boolean.TRUE.equals(exists);
    }

    private boolean indexExists(String indexName) {
        Boolean exists = jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM pg_indexes WHERE schemaname = 'public' AND indexname = ?)",
            Boolean.class,
            indexName
        );
        return Boolean.TRUE.equals(exists);
    }


    private Long insertInventoryItem(String purpose, BigDecimal storeStock) {
        return jdbcTemplate.queryForObject(
            """
            INSERT INTO items (
                name, sku, price, stock_store, stock_warehouse,
                base_unit_of_measure, fractional_quantity_allowed, active,
                item_category_id, version
            ) VALUES (?, ?, 10.0000, ?, 0.0000, 'PIECE', TRUE, TRUE, 1, 0)
            RETURNING id
            """,
            Long.class,
            purpose + " test item",
            purpose + "-" + UUID.randomUUID(),
            storeStock
        );
    }

    private Long insertStockMovement(
            Long itemId,
            MovementType movementType,
            MovementSourceType sourceType,
            Long sourceId,
            StockLocation location,
            Instant createdAt,
            String referenceNo) {
        BigDecimal before = movementType == MovementType.IN
            ? BigDecimal.ZERO : new BigDecimal("2.0000");
        BigDecimal after = BigDecimal.ONE;
        return jdbcTemplate.queryForObject(
            """
            INSERT INTO stock_movements (
                product_id, movement_type, source_type, source_id, reference_no,
                quantity, created_at, created_by, stock_location, qty_before, qty_after
            ) VALUES (?, ?, ?, ?, ?, 1.0000, ?, 'query-test', ?, ?, ?)
            RETURNING id
            """,
            Long.class,
            itemId,
            movementType.name(),
            sourceType.name(),
            sourceId,
            referenceNo,
            Timestamp.from(createdAt),
            location.name(),
            before,
            after
        );
    }

    private Long insertHistoryTransfer(
            String code,
            StockLocation sourceLocation,
            StockLocation destinationLocation,
            String description,
            String createdBy,
            Instant createdAt,
            Long... itemIds) {
        Long transferId = jdbcTemplate.queryForObject(
            """
            INSERT INTO stock_transfers (
                code, request_key, request_hash, source_location,
                destination_location, description, created_by, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            RETURNING id
            """,
            Long.class,
            code,
            "history-" + UUID.randomUUID(),
            "a".repeat(64),
            sourceLocation.name(),
            destinationLocation.name(),
            description,
            createdBy,
            Timestamp.from(createdAt)
        );
        for (Long itemId : itemIds) {
            Map<String, Object> item = jdbcTemplate.queryForMap(
                "SELECT sku, name, base_unit_of_measure FROM items WHERE id = ?", itemId);
            jdbcTemplate.update(
                """
                INSERT INTO stock_transfer_lines (
                    stock_transfer_id, item_id, item_sku, item_name,
                    unit_of_measure, quantity
                ) VALUES (?, ?, ?, ?, ?, 1.0000)
                """,
                transferId,
                itemId,
                item.get("sku"),
                item.get("name"),
                item.get("base_unit_of_measure")
            );
        }
        return transferId;
    }

    private Sale concurrentSale(long saleId, Item item) {
        return Sale.builder()
            .id(saleId)
            .code("CONCURRENT-SALE-" + saleId)
            .items(List.of(SaleItem.builder()
                .item(item)
                .quantity(new BigDecimal("0.7500"))
                .stockLocation(StockLocation.STORE)
                .build()))
            .build();
    }

    private CreateSaleItemRequest saleLine(String sku, String quantity) {
        return CreateSaleItemRequest.builder()
            .itemSku(sku)
            .quantity(new BigDecimal(quantity))
            .stockLocation(StockLocation.STORE)
            .build();
    }

    private CreateStockTransferRequest transferRequest(
            String description, StockTransferLineRequest... lines) {
        return CreateStockTransferRequest.builder()
            .sourceLocation(StockLocation.STORE)
            .destinationLocation(StockLocation.WAREHOUSE)
            .description(description)
            .lines(List.of(lines))
            .build();
    }

    private StockTransferLineRequest transferLine(String sku, String quantity) {
        return StockTransferLineRequest.builder()
            .itemSku(sku)
            .quantity(new BigDecimal(quantity))
            .unitOfMeasure(UnitOfMeasure.PIECE)
            .build();
    }

    private void closeAnyOpenCashSession() {
        jdbcTemplate.update("""
            UPDATE cash_sessions
            SET status = 'CLOSED',
                actual_closing_cash = expected_closing_cash,
                difference = 0.0000,
                closed_at = CURRENT_TIMESTAMP,
                closed_by_id = opened_by_id,
                version = version + 1
            WHERE status = 'OPEN'
            """);
    }

    private static PostgreSQLContainer<?> startPostgresWhenRequired() {
        if (EXTERNAL_DATABASE_URL != null) {
            return null;
        }

        PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:15-alpine");
        postgres.start();
        return postgres;
    }
}
