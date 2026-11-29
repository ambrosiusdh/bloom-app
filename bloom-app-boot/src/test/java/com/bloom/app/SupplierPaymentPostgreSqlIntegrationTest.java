package com.bloom.app;

import com.bloom.app.api.dto.request.cashsession.CloseCashSessionRequest;
import com.bloom.app.api.dto.request.cashsession.OpenCashSessionRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CancelGoodsReceiptRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CreateGoodsReceiptItemRequest;
import com.bloom.app.api.dto.request.goodsreceipt.CreateGoodsReceiptRequest;
import com.bloom.app.api.dto.request.sale.CreateSaleRequest;
import com.bloom.app.api.dto.request.saleitem.CreateSaleItemRequest;
import com.bloom.app.api.dto.request.supplier.UpdateSupplierRequest;
import com.bloom.app.api.dto.request.supplierpayment.CreateSupplierPaymentRequest;
import com.bloom.app.api.dto.request.supplierpayment.VoidSupplierPaymentRequest;
import com.bloom.app.api.dto.response.cashsession.CashMovementResponse;
import com.bloom.app.api.dto.response.cashsession.CashMovementSourceStatus;
import com.bloom.app.api.dto.response.goodsreceipt.GoodsReceiptResponse;
import com.bloom.app.api.dto.response.sale.SaleResponse;
import com.bloom.app.api.dto.response.supplierpayment.SupplierPaymentResponse;
import com.bloom.app.api.exception.GlobalExceptionHandler;
import com.bloom.app.web.controller.CashSessionController;
import com.bloom.app.web.controller.GoodsReceiptController;
import com.bloom.app.web.controller.SupplierPaymentController;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bloom.app.domain.enums.CashMovementDirection;
import com.bloom.app.domain.enums.CashMovementSourceType;
import com.bloom.app.domain.enums.CashMovementType;
import com.bloom.app.domain.enums.GoodsReceiptStatus;
import com.bloom.app.domain.enums.PaymentType;
import com.bloom.app.domain.enums.StockLocation;
import com.bloom.app.domain.enums.SupplierPaymentMethod;
import com.bloom.app.domain.enums.SupplierPaymentStatus;
import com.bloom.app.domain.error.ErrorCode;
import com.bloom.app.domain.exception.BusinessException;
import com.bloom.app.domain.exception.SupplierPaymentConflictException;
import com.bloom.app.domain.exception.SupplierPaymentIdempotencyConflictException;
import com.bloom.app.domain.exception.CashSessionConflictException;
import com.bloom.app.domain.model.Item;
import com.bloom.app.domain.model.ItemCategory;
import com.bloom.app.domain.model.Supplier;
import com.bloom.app.persistence.repository.CashMovementRepository;
import com.bloom.app.persistence.repository.ItemRepository;
import com.bloom.app.persistence.repository.ItemCategoryRepository;
import com.bloom.app.persistence.repository.SupplierPaymentRepository;
import com.bloom.app.persistence.repository.SupplierRepository;
import com.bloom.app.service.CashSessionService;
import com.bloom.app.service.CashMovementService;
import com.bloom.app.service.GoodsReceiptService;
import com.bloom.app.service.SaleService;
import com.bloom.app.service.SupplierPaymentService;
import com.bloom.app.service.SupplierService;
import com.bloom.app.service.command.RecordCashMovementCommand;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SupplierPaymentPostgreSqlIntegrationTest {
    private static final String EXTERNAL_DATABASE_URL =
        System.getProperty("bloom.test.database.url");
    private static final PostgreSQLContainer<?> POSTGRES = startPostgresWhenRequired();

    @Autowired
    private SupplierPaymentService supplierPaymentService;

    @Autowired
    private GoodsReceiptService goodsReceiptService;

    @Autowired
    private SaleService saleService;

    @Autowired
    private SupplierService supplierService;

    @Autowired
    private CashSessionService cashSessionService;

    @Autowired
    private CashMovementService cashMovementService;

    @Autowired
    private SupplierPaymentRepository supplierPaymentRepository;

    @Autowired
    private CashMovementRepository cashMovementRepository;

    @Autowired
    private SupplierRepository supplierRepository;

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private ItemCategoryRepository itemCategoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ObjectMapper objectMapper;

    private MockMvc amountMockMvc;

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
    }

    @BeforeEach
    void authenticate() {
        setAuthentication();
        amountMockMvc = MockMvcBuilders.standaloneSetup(
                new GoodsReceiptController(goodsReceiptService), new SupplierPaymentController(supplierPaymentService))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void closeOpenSessionAndClearSecurity() {
        cashSessionService.getCurrentSession().ifPresent(session -> {
            var reconciliation = cashSessionService.calculateExpectedCash(session.getId());
            cashSessionService.closeSession(session.getId(), CloseCashSessionRequest.builder()
                .actualClosingCash(reconciliation.getExpectedClosingCash())
                .build());
        });
        SecurityContextHolder.clearContext();
    }

    @AfterAll
    static void stopPostgres() {
        if (POSTGRES != null) {
            POSTGRES.stop();
        }
    }

    @ParameterizedTest
    @MethodSource("rejectedAmountCases")
    void amountRejectionIsFieldSpecificAndAtomicAcrossAllPaymentEntryPoints(
            SupplierPaymentMethod method, String rawAmount, int httpStatus, String validationCode) throws Exception {
        var session = cashSessionService.openSession(OpenCashSessionRequest.builder()
            .openingCash(new BigDecimal("1000.0000")).build());
        Supplier supplier = supplier();
        var request = receiptRequest(supplier, payment("12.00", method));
        String receiptKey = key("amount-rejected");
        Map<String, Long> before = paymentBusinessFacts();
        amountMockMvc.perform(post("/api/goods-receipts").header("Idempotency-Key", receiptKey)
                .contentType(MediaType.APPLICATION_JSON).content(withRawAmount(request, rawAmount)))
            .andExpect(status().is(httpStatus))
            .andExpect(jsonPath("$.field").value("initialPayment.amount"))
            .andExpect(jsonPath("$.validationCode").value(validationCode));
        assertThat(paymentBusinessFacts()).isEqualTo(before);
        assertPostingRolledBack(receiptKey, request.getItems().getFirst().getItemSku());
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount()).isZero();
        assertThat(cashSessionService.calculateExpectedCash(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("1000.0000");

        var unpaidRequest = receiptRequest(supplier, null);
        unpaidRequest.setCode("AMOUNT-" + UUID.randomUUID());
        var unpaid = goodsReceiptService.createGoodsReceipt(key("amount-existing"), unpaidRequest);
        for (boolean legacy : new boolean[]{false, true}) {
            before = paymentBusinessFacts();
            String path = legacy ? "/api/goods-receipts/" + unpaid.getCode() + "/payments"
                : "/api/goods-receipts/payments";
            amountMockMvc.perform(post(path).queryParam("code", unpaid.getCode())
                    .header("Idempotency-Key", key("amount-payment-rejected"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(withRawAmount(payment("12.00", method), rawAmount)))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.field").value("amount"))
                .andExpect(jsonPath("$.validationCode").value(validationCode));
            assertThat(paymentBusinessFacts()).isEqualTo(before);
            assertThat(goodsReceiptService.getGoodsReceiptDetails(unpaid.getCode()).getPaidAmount()).isZero();
            assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount())
                .isEqualByComparingTo("100.0000");
            assertThat(itemRepository.findItemBySku(unpaidRequest.getItems().getFirst().getItemSku())
                .orElseThrow().getStockStore()).isEqualByComparingTo("1.0000");
            assertThat(cashSessionService.calculateExpectedCash(session.getId()).getExpectedClosingCash())
                .isEqualByComparingTo("1000.0000");
        }
    }

    static Stream<Arguments> rejectedAmountCases() {
        return Stream.of(SupplierPaymentMethod.values()).flatMap(method -> Stream.of(
            "-1", "0", "\"not-a-number\"", "1.00001", "1.01", "1000000000000000",
            "101", "null", "true", "{}", "\"1,25\"")
            .map(raw -> Arguments.of(method, raw, "101".equals(raw) ? 409 : 400,
                "101".equals(raw) ? "supplier_payment_amount_exceeds_outstanding"
                    : "supplier_payment_amount_invalid")));
    }

    @ParameterizedTest
    @MethodSource("validAmountCases")
    void validPartialAndFullAmountsRemainExactAcrossAllPaymentEntryPoints(
            SupplierPaymentMethod method, String rawAmount) throws Exception {
        Long sessionId = method == SupplierPaymentMethod.CASH
            ? cashSessionService.openSession(OpenCashSessionRequest.builder()
                .openingCash(new BigDecimal("1000.0000")).build()).getId() : null;
        BigDecimal amount = new BigDecimal(rawAmount).setScale(0);
        Supplier supplier = supplier();
        var request = receiptRequest(supplier, payment("12.00", method));
        String receiptKey = key("valid-amount-initial");
        amountMockMvc.perform(post("/api/goods-receipts").header("Idempotency-Key", receiptKey)
                .contentType(MediaType.APPLICATION_JSON).content(withRawAmount(request, rawAmount)))
            .andExpect(status().isCreated());
        var initialReceipt = goodsReceiptService.getGoodsReceiptSubmission(receiptKey);
        assertExactPayment(initialReceipt.getCode(), initialReceipt.getInitialPayment().getId(), amount);

        for (boolean legacy : new boolean[]{false, true}) {
            var unpaidRequest = receiptRequest(supplier, null);
            unpaidRequest.setCode("VALID-AMOUNT-" + UUID.randomUUID());
            var unpaid = goodsReceiptService.createGoodsReceipt(key("valid-amount-existing"), unpaidRequest);
            String path = legacy ? "/api/goods-receipts/" + unpaid.getCode() + "/payments"
                : "/api/goods-receipts/payments";
            var response = amountMockMvc.perform(post(path).queryParam("code", unpaid.getCode())
                    .header("Idempotency-Key", key("valid-amount-payment"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(withRawAmount(payment("12.00", method), rawAmount)))
                .andExpect(status().isCreated()).andReturn().getResponse();
            Long paymentId = objectMapper.readTree(response.getContentAsString()).path("data").path("id").longValue();
            assertExactPayment(unpaid.getCode(), paymentId, amount);
        }
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount())
            .isEqualByComparingTo(new BigDecimal("100.0000").subtract(amount).multiply(new BigDecimal("3")));
        if (sessionId != null) {
            assertThat(cashSessionService.calculateExpectedCash(sessionId).getExpectedClosingCash())
                .isEqualByComparingTo(new BigDecimal("1000.0000").subtract(amount.multiply(new BigDecimal("3"))));
        } else {
            assertThat(cashSessionService.getCurrentSession()).isEmpty();
        }
    }

    static Stream<Arguments> validAmountCases() {
        return Stream.of(SupplierPaymentMethod.values()).flatMap(method -> Stream.of("1", "1.00000", "25.00", "100.0000")
            .map(raw -> Arguments.of(method, raw)));
    }

    private void assertExactPayment(String code, Long paymentId, BigDecimal amount) {
        assertThat(supplierPaymentRepository.findById(paymentId).orElseThrow().getAmount()).isEqualTo(amount);
        var receipt = goodsReceiptService.getGoodsReceiptDetails(code);
        assertThat(receipt.getTotalAmount()).isEqualByComparingTo("100.0000");
        assertThat(receipt.getPaidAmount()).isEqualTo(amount);
        assertThat(receipt.getOutstandingAmount()).isEqualByComparingTo(new BigDecimal("100.0000").subtract(amount));
        assertThat(receipt.getPaymentStatus()).isEqualTo(amount.compareTo(new BigDecimal("100.0000")) == 0
            ? SupplierPaymentStatus.PAID : SupplierPaymentStatus.PARTIALLY_PAID);
    }

    private String withRawAmount(Object request, String rawAmount) throws Exception {
        String json = objectMapper.writeValueAsString(request);
        assertThat(json).contains("\"amount\":12.00");
        return json.replace("\"amount\":12.00", "\"amount\":" + rawAmount);
    }

    private Map<String, Long> paymentBusinessFacts() {
        Map<String, Long> facts = new LinkedHashMap<>();
        for (String table : List.of("goods_receipts", "goods_receipt_items", "supplier_payments", "stock_movements", "cash_movements")) {
            facts.put(table, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        }
        return facts;
    }

    @Test
    void derivesDebtStatusAndSupplierBalanceFromValidPaymentsOnly() {
        Supplier supplier = supplier();
        GoodsReceiptResponse receipt = receipt(supplier, null);

        SupplierPaymentResponse first = supplierPaymentService.createPayment(
            receipt.getCode(), key("bank"), payment("40.0000", SupplierPaymentMethod.BANK_TRANSFER));
        GoodsReceiptResponse partial = goodsReceiptService.getGoodsReceiptDetails(receipt.getCode());
        assertThat(partial.getPaidAmount()).isEqualByComparingTo("40.0000");
        assertThat(partial.getOutstandingAmount()).isEqualByComparingTo("60.0000");
        assertThat(partial.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.PARTIALLY_PAID);

        supplierPaymentService.createPayment(
            receipt.getCode(), key("qris"), payment("60.0000", SupplierPaymentMethod.QRIS));
        GoodsReceiptResponse paid = goodsReceiptService.getGoodsReceiptDetails(receipt.getCode());
        assertThat(paid.getPaidAmount()).isEqualByComparingTo("100.0000");
        assertThat(paid.getOutstandingAmount()).isEqualByComparingTo("0.0000");
        assertThat(paid.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.PAID);

        assertThatThrownBy(() -> supplierPaymentService.createPayment(
            receipt.getCode(), key("overpay"), payment("1", SupplierPaymentMethod.QRIS)))
            .isInstanceOf(SupplierPaymentConflictException.class)
            .hasMessageContaining("outstanding amount");

        var balance = supplierService.getOutstandingBalance(supplier.getCode());
        assertThat(balance.getTotalPostedAmount()).isEqualByComparingTo("100.0000");
        assertThat(balance.getPaidAmount()).isEqualByComparingTo("100.0000");
        assertThat(balance.getOutstandingAmount()).isEqualByComparingTo("0.0000");

        supplierPaymentService.voidPayment(first.getId(), voidRequest("Bank correction"));
        GoodsReceiptResponse afterVoid = goodsReceiptService.getGoodsReceiptDetails(receipt.getCode());
        assertThat(afterVoid.getPaidAmount()).isEqualByComparingTo("60.0000");
        assertThat(afterVoid.getOutstandingAmount()).isEqualByComparingTo("40.0000");
        assertThat(afterVoid.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.PARTIALLY_PAID);
        assertThat(supplierPaymentService.getReceiptPaymentHistory(
            receipt.getCode(), PageRequest.of(0, 10)).getContent())
            .hasSize(2)
            .anySatisfy(history -> {
                assertThat(history.getId()).isEqualTo(first.getId());
                assertThat(history.isVoided()).isTrue();
                assertThat(history.getVoidReason()).isEqualTo("Bank correction");
            });
    }

    @Test
    void optionalInitialPaymentUsesTheSameLedgerAndIsIdempotentWithReceiptPosting() {
        Supplier supplier = supplier();
        CreateSupplierPaymentRequest initial = payment(
            "25.0000", SupplierPaymentMethod.BANK_TRANSFER);
        String receiptKey = key("receipt-initial");
        CreateGoodsReceiptRequest request = receiptRequest(supplier, initial);

        GoodsReceiptResponse created = goodsReceiptService.createGoodsReceipt(
            receiptKey, request);
        GoodsReceiptResponse replay = goodsReceiptService.createGoodsReceipt(
            receiptKey, request);

        assertThat(created.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.PARTIALLY_PAID);
        assertThat(created.getPaidAmount()).isEqualByComparingTo("25.0000");
        assertThat(created.getOutstandingAmount()).isEqualByComparingTo("75.0000");
        assertThat(replay.getId()).isEqualTo(created.getId());
        assertThat(created.getInitialPayment()).isNotNull();
        assertThat(created.getInitialPayment().getPaymentReference())
            .isEqualTo("SUPPLIER-PAYMENT-" + created.getInitialPayment().getId());
        assertThat(replay.getInitialPayment().getId()).isEqualTo(created.getInitialPayment().getId());
        assertThat(replay.getInitialPayment().getReference()).isEqualTo("REF-BANK_TRANSFER");
        var resolved = goodsReceiptService.getGoodsReceiptSubmission(receiptKey);
        assertThat(resolved.getId()).isEqualTo(created.getId());
        assertThat(resolved.getInitialPayment().getId()).isEqualTo(created.getInitialPayment().getId());
        assertThat(resolved.getInitialPayment().getPaymentReference())
            .isEqualTo(created.getInitialPayment().getPaymentReference());
        assertThat(supplierPaymentService.getReceiptPaymentHistory(
            created.getCode(), PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(SupplierPaymentMethod.class)
    void initialPaymentWithCustomSlashCodeUsesExistingDrawerAndAuditRules(SupplierPaymentMethod method) {
        var session = cashSessionService.openSession(OpenCashSessionRequest.builder()
            .openingCash(new BigDecimal("1000.0000")).build());
        Supplier supplier = supplier();
        var request = receiptRequest(supplier, payment("25.00", method));
        request.setCode("Payment/" + method + "/" + UUID.randomUUID());
        String requestKey = key("custom-initial");
        GoodsReceiptResponse created = goodsReceiptService.createGoodsReceipt(requestKey, request);
        GoodsReceiptResponse replay = goodsReceiptService.createGoodsReceipt(requestKey, request);

        assertThat(created.getTotalAmount()).isEqualByComparingTo("100.0000");
        assertThat(created.getPaidAmount()).isEqualByComparingTo("25.00");
        assertThat(created.getOutstandingAmount()).isEqualByComparingTo("75");
        assertThat(created.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.PARTIALLY_PAID);
        var initial = created.getInitialPayment();
        assertThat(initial.getReceiptCode()).isEqualTo(request.getCode());
        assertThat(initial.getPaymentMethod()).isEqualTo(method);
        assertThat(initial.getActor()).isEqualTo("admin");
        assertThat(initial.getPaymentReference()).isEqualTo("SUPPLIER-PAYMENT-" + initial.getId());
        assertThat(replay.getInitialPayment().getId()).isEqualTo(initial.getId());
        assertThat(supplierPaymentService.getReceiptPaymentHistory(created.getCode(), PageRequest.of(0, 10)))
            .hasSize(1).allSatisfy(payment -> {
                assertThat(payment.getPaymentReference()).isEqualTo(initial.getPaymentReference());
                assertThat(payment.getReceiptCode()).isEqualTo(request.getCode());
            });
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount())
            .isEqualByComparingTo("75");
        assertThat(cashSessionService.calculateExpectedCash(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo(method == SupplierPaymentMethod.CASH ? "975" : "1000.0000");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM cash_movements WHERE source_id = ? AND movement_type = 'SUPPLIER_PAYMENT'",
            Long.class, initial.getId())).isEqualTo(method == SupplierPaymentMethod.CASH ? 1L : 0L);
    }

    @ParameterizedTest
    @EnumSource(value = SupplierPaymentMethod.class, names = {"QRIS", "BANK_TRANSFER"})
    void fullInitialNoncashPaymentDoesNotRequireAnOpenDrawer(SupplierPaymentMethod method) {
        assertThat(cashSessionService.getCurrentSession()).isEmpty();
        GoodsReceiptResponse created = receipt(supplier(), payment("100.0000", method));
        assertThat(created.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.PAID);
        assertThat(created.getOutstandingAmount()).isZero();
        assertThat(created.getInitialPayment().getCashSessionId()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-0.0001", "1.00001", "1000000000000000"})
    void invalidInitialAmountsLeaveNoReceiptStockOrPayment(String amount) {
        Supplier supplier = supplier();
        String key = key("invalid-initial-amount");
        var request = receiptRequest(supplier, payment(amount, SupplierPaymentMethod.BANK_TRANSFER));
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(key, request))
            .isInstanceOf(IllegalArgumentException.class);
        assertPostingRolledBack(key, request.getItems().getFirst().getItemSku());
        assertThat(supplierService.getOutstandingBalance(supplier.getCode()).getOutstandingAmount()).isZero();
    }

    @Test
    void initialCashPaymentPredatingSessionRollsBackBusinessFactsAndDrawer() {
        var session = cashSessionService.openSession(OpenCashSessionRequest.builder()
            .openingCash(new BigDecimal("1000.0000")).build());
        var request = receiptRequest(supplier(), payment("10.0000", SupplierPaymentMethod.CASH));
        request.getInitialPayment().setPaidAt(Instant.now().minusSeconds(60));
        String key = key("predated-initial");
        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(key, request))
            .isInstanceOf(CashSessionConflictException.class);
        assertPostingRolledBack(key, request.getItems().getFirst().getItemSku());
        assertThat(cashSessionService.calculateExpectedCash(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("1000.0000");
    }

    @Test
    void concurrentCustomCodeSubmissionsCreateOneReceiptAndOneStockEffect() throws Exception {
        Supplier supplier = supplier();
        var request = receiptRequest(supplier, null);
        request.setCode("Concurrent/" + UUID.randomUUID());
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Object> first = executor.submit(() -> runConcurrentOperation(ready, start,
                () -> goodsReceiptService.createGoodsReceipt(key("custom-first"), request)));
            Future<Object> second = executor.submit(() -> runConcurrentOperation(ready, start,
                () -> goodsReceiptService.createGoodsReceipt(key("custom-second"), request)));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Object> results = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            assertThat(results).filteredOn(GoodsReceiptResponse.class::isInstance).hasSize(1);
            assertThat(results).filteredOn(BusinessException.class::isInstance).hasSize(1)
                .allSatisfy(result -> assertThat(((BusinessException) result).getErrorCode())
                    .isEqualTo(ErrorCode.GOODS_RECEIPT_CODE_ALREADY_EXISTS));
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM goods_receipts WHERE code = ?",
                Long.class, request.getCode())).isEqualTo(1L);
            assertThat(itemRepository.findItemBySku(request.getItems().getFirst().getItemSku()).orElseThrow().getStockStore())
                .isEqualByComparingTo("1.0000");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void simultaneousCreateReplaysReturnOnePersistedInitialPayment() throws Exception {
        var request = receiptRequest(supplier(), payment("25.0000", SupplierPaymentMethod.QRIS));
        request.setCode("Replay/" + UUID.randomUUID());
        String creationKey = key("initial-replay");
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Object> first = executor.submit(() -> runConcurrentOperation(ready, start,
                () -> goodsReceiptService.createGoodsReceipt(creationKey, request)));
            Future<Object> second = executor.submit(() -> runConcurrentOperation(ready, start,
                () -> goodsReceiptService.createGoodsReceipt(creationKey, request)));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            Object firstResult = first.get(20, TimeUnit.SECONDS);
            Object secondResult = second.get(20, TimeUnit.SECONDS);
            assertThat(firstResult).isInstanceOf(GoodsReceiptResponse.class);
            assertThat(secondResult).isInstanceOf(GoodsReceiptResponse.class);
            var firstReceipt = (GoodsReceiptResponse) firstResult;
            var secondReceipt = (GoodsReceiptResponse) secondResult;
            assertThat(secondReceipt.getId()).isEqualTo(firstReceipt.getId());
            assertThat(secondReceipt.getInitialPayment().getId()).isEqualTo(firstReceipt.getInitialPayment().getId());
            assertThat(supplierPaymentService.getReceiptPaymentHistory(firstReceipt.getCode(), PageRequest.of(0, 10)))
                .hasSize(1);
            assertThat(itemRepository.findItemBySku(request.getItems().getFirst().getItemSku()).orElseThrow().getStockStore())
                .isEqualByComparingTo("1.0000");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void enforcesPaymentIdempotencyOpenDrawerRuleAndDatabaseNoDeleteGuard() {
        Supplier supplier = supplier();
        GoodsReceiptResponse receipt = receipt(supplier, null);
        String paymentKey = key("idempotent-payment");
        CreateSupplierPaymentRequest request = payment(
            "10.0000", SupplierPaymentMethod.BANK_TRANSFER);

        SupplierPaymentResponse first = supplierPaymentService.createPayment(
            receipt.getCode(), paymentKey, request);
        SupplierPaymentResponse replay = supplierPaymentService.createPayment(
            receipt.getCode(), paymentKey, request);
        assertThat(replay.getId()).isEqualTo(first.getId());
        assertThatThrownBy(() -> supplierPaymentService.createPayment(
            receipt.getCode(), paymentKey,
            payment("11.0000", SupplierPaymentMethod.BANK_TRANSFER)))
            .isInstanceOf(SupplierPaymentIdempotencyConflictException.class);

        assertThatThrownBy(() -> supplierPaymentService.createPayment(
            receipt.getCode(), key("cash-without-session"),
            payment("10.0000", SupplierPaymentMethod.CASH)))
            .isInstanceOf(CashSessionConflictException.class)
            .hasMessageContaining("open cash session");

        assertThatThrownBy(() -> jdbcTemplate.update(
            "DELETE FROM supplier_payments WHERE id = ?", first.getId()))
            .isInstanceOf(DataAccessException.class)
            .hasMessageContaining("supplier payments are immutable");
        assertThat(supplierPaymentRepository.findById(first.getId())).isPresent();
        assertThat(supplierPaymentService.getReceiptPaymentHistory(
            receipt.getCode(), PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
    }

    @Test
    void concurrentPaymentsSerializeOnReceiptAndCannotCreateSupplierCredit() throws Exception {
        Supplier supplier = supplier();
        GoodsReceiptResponse receipt = receipt(supplier, null);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<Future<Object>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 2; i++) {
                String paymentKey = key("concurrent-" + i);
                futures.add(executor.submit(() -> {
                    setAuthentication();
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        return supplierPaymentService.createPayment(
                            receipt.getCode(), paymentKey,
                            payment("60.0000", SupplierPaymentMethod.BANK_TRANSFER));
                    } catch (RuntimeException exception) {
                        return exception;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Object> results = List.of(
                futures.get(0).get(20, TimeUnit.SECONDS),
                futures.get(1).get(20, TimeUnit.SECONDS));
            assertThat(results).filteredOn(SupplierPaymentResponse.class::isInstance).hasSize(1);
            assertThat(results).filteredOn(SupplierPaymentConflictException.class::isInstance)
                .hasSize(1);
        } finally {
            executor.shutdownNow();
        }

        assertThat(supplierPaymentRepository.sumValidAmountByReceiptId(receipt.getId()))
            .isEqualByComparingTo("60.0000");
        assertThat(supplierPaymentService.getReceiptPaymentHistory(
            receipt.getCode(), PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
        GoodsReceiptResponse afterRace = goodsReceiptService
            .getGoodsReceiptDetails(receipt.getCode());
        assertThat(afterRace.getOutstandingAmount()).isEqualByComparingTo("40.0000");
    }

    @Test
    void reconcilesOnlyCashAndCompensatesCashVoidExactlyOnce() {
        Supplier supplier = supplier();
        GoodsReceiptResponse receipt = receipt(supplier, null);
        var session = cashSessionService.openSession(OpenCashSessionRequest.builder()
            .openingCash(new BigDecimal("100.0000"))
            .build());

        SupplierPaymentResponse cash = supplierPaymentService.createPayment(
            receipt.getCode(), key("cash"), payment("30.0000", SupplierPaymentMethod.CASH));
        SupplierPaymentResponse bank = supplierPaymentService.createPayment(
            receipt.getCode(), key("bank"), payment("20.0000", SupplierPaymentMethod.BANK_TRANSFER));
        SupplierPaymentResponse qris = supplierPaymentService.createPayment(
            receipt.getCode(), key("qris"), payment("10.0000", SupplierPaymentMethod.QRIS));

        assertThat(cash.getCashSessionId()).isEqualTo(session.getId());
        assertThat(bank.getCashSessionId()).isNull();
        assertThat(qris.getCashSessionId()).isNull();
        assertThat(cashSessionService.calculateExpectedCash(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("70.0000");
        assertThat(cashSessionService.getSessionDetails(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("70.0000");
        assertThat(goodsReceiptService.getGoodsReceiptDetails(receipt.getCode()).getOutstandingAmount())
            .isEqualByComparingTo("40");
        var originalCash = supplierPaymentService.getReceiptPaymentHistory(receipt.getCode(), PageRequest.of(0, 20))
            .stream().filter(row -> row.getId().equals(cash.getId())).findFirst().orElseThrow();

        var voidedCash = supplierPaymentService.voidPayment(cash.getId(), voidRequest("  Duplicate cash payment  "));
        assertThat(voidedCash.isVoided()).isTrue();
        assertThat(voidedCash.getVoidReason()).isEqualTo("Duplicate cash payment");
        assertThat(voidedCash.getVoidedAt()).isNotNull();
        assertThat(voidedCash.getVoidedBy()).isEqualTo(cash.getActor());
        assertThat(voidedCash).usingRecursiveComparison()
            .ignoringFields("voided", "voidReason", "voidedAt", "voidedBy").isEqualTo(originalCash);
        assertThat(goodsReceiptService.getGoodsReceiptDetails(receipt.getCode()).getOutstandingAmount())
            .isEqualByComparingTo("70");
        assertThat(cashSessionService.getSessionDetails(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("100");

        assertThat(supplierPaymentService.voidPayment(cash.getId(), voidRequest("Retry is read-only")))
            .isEqualTo(voidedCash);
        assertThat(goodsReceiptService.getGoodsReceiptDetails(receipt.getCode()).getOutstandingAmount())
            .isEqualByComparingTo("70");
        assertThat(cashSessionService.getSessionDetails(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("100");

        supplierPaymentService.voidPayment(bank.getId(), voidRequest("Bank correction"));
        assertThat(goodsReceiptService.getGoodsReceiptDetails(receipt.getCode()).getOutstandingAmount())
            .isEqualByComparingTo("90");
        assertThat(cashSessionService.getSessionDetails(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("100");

        supplierPaymentService.voidPayment(qris.getId(), voidRequest("QRIS correction"));
        assertThat(goodsReceiptService.getGoodsReceiptDetails(receipt.getCode()).getOutstandingAmount())
            .isEqualByComparingTo("100");
        assertThat(supplierPaymentService.getReceiptPaymentHistory(receipt.getCode(), PageRequest.of(0, 20)))
            .hasSize(3)
            .contains(voidedCash)
            .allMatch(SupplierPaymentResponse::isVoided);

        var reconciliation = cashSessionService.calculateExpectedCash(session.getId());
        assertThat(reconciliation.getTotalCashIn()).isEqualByComparingTo("30.0000");
        assertThat(reconciliation.getTotalCashOut()).isEqualByComparingTo("30.0000");
        assertThat(reconciliation.getExpectedClosingCash()).isEqualByComparingTo("100.0000");
        assertThat(cashSessionService.getSessionDetails(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("100.0000");
        var movements = cashSessionService.getSessionMovements(
            session.getId(), PageRequest.of(0, 20)).getContent();
        assertThat(movements)
            .allSatisfy(row -> {
                assertThat(row.getSessionId()).isEqualTo(session.getId());
                assertThat(row.getSourceType()).isEqualTo(CashMovementSourceType.SUPPLIER_PAYMENT);
                assertThat(row.getSourceId()).isEqualTo(cash.getId());
                assertThat(row.getPaymentId()).isEqualTo(cash.getId());
                assertThat(row.getPaymentReference()).isEqualTo(cash.getPaymentReference());
                assertThat(row.getSourceStatus()).isEqualTo(CashMovementSourceStatus.AVAILABLE);
                assertThat(row.getReceiptId()).isEqualTo(receipt.getId());
                assertThat(row.getReceiptCode()).contains("/").isEqualTo(receipt.getCode());
                assertThat(row.getSourceUrl()).isEqualTo(
                    "/api/goods-receipts/payments?code=" + receipt.getCode().replace("/", "%2F"));
                assertThat(row.getAmount()).isEqualByComparingTo("30.0000");
            })
            .extracting(CashMovementResponse::getMovementType)
            .containsExactly(CashMovementType.SUPPLIER_PAYMENT_REVERSAL,
                CashMovementType.SUPPLIER_PAYMENT);
        assertThat(movements.getFirst().getDirection()).isEqualTo(CashMovementDirection.IN);
        assertThat(movements.getFirst().getReferenceNo()).isEqualTo(cash.getPaymentReference() + "-VOID");
        assertThat(movements.getFirst().getOriginalMovementId()).isEqualTo(movements.getLast().getId());
        assertThat(movements.getLast().getDirection()).isEqualTo(CashMovementDirection.OUT);
        assertThat(movements.getLast().getReferenceNo()).isEqualTo(cash.getPaymentReference());
        assertThat(movements.getLast().getOriginalMovementId()).isNull();
    }

    @Test
    void historicalMovementExposesPersistedPaymentAndReceiptThroughTheHttpContract() throws Exception {
        Supplier supplier = supplier();
        CreateGoodsReceiptRequest request = receiptRequest(supplier, null);
        String receiptCode = "Historical/Cash/" + UUID.randomUUID();
        request.setCode(receiptCode);
        GoodsReceiptResponse receipt = goodsReceiptService.createGoodsReceipt(key("receipt"), request);
        Long sessionId = cashSessionService.openSession(
            OpenCashSessionRequest.builder().openingCash(new BigDecimal("100")).build()).getId();
        Long paymentId = jdbcTemplate.queryForObject("""
            INSERT INTO supplier_payments (
                goods_receipt_id, supplier_id, cash_session_id, amount, payment_method, paid_at,
                reference, actor, is_voided, idempotency_key, request_hash, created_at, version
            ) VALUES (?, ?, ?, 30, 'CASH', clock_timestamp(), 'Supplier reference', 'admin',
                FALSE, ?, REPEAT('a', 64), clock_timestamp(), 0)
            RETURNING id
            """, Long.class, receipt.getId(), supplier.getId(), sessionId, key("historical-pay"));
        String referenceNo = "Old drawer reference";
        Long movementId = jdbcTemplate.queryForObject("""
            INSERT INTO cash_movements (
                cash_session_id, movement_type, source_type, source_id, reference_no,
                amount, direction, recorded_at, actor, idempotency_key
            ) VALUES (?, 'SUPPLIER_PAYMENT', 'SUPPLIER_PAYMENT', ?, ?, 30, 'OUT',
                clock_timestamp(), 'admin', ?)
            RETURNING id
            """, Long.class, sessionId, paymentId, referenceNo, key("historical-movement"));
        cashSessionService.closeSession(sessionId,
            CloseCashSessionRequest.builder().actualClosingCash(new BigDecimal("70")).build());

        String paymentReference = "SUPPLIER-PAYMENT-" + paymentId;
        String encodedCode = receiptCode.replace("/", "%2F");
        String historyUrl = "/api/goods-receipts/payments?code=" + encodedCode;
        MockMvc navigationMvc = navigationMockMvc();
        var response = navigationMvc.perform(get("/api/cash-sessions/{id}/movements", sessionId)
                .param("page", "1").param("size", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalElements").value(1))
            .andExpect(jsonPath("$.data.number").value(0))
            .andExpect(jsonPath("$.data.content[0].id").value(equalTo(movementId), Long.class))
            .andExpect(jsonPath("$.data.content[0].sessionId").value(equalTo(sessionId), Long.class))
            .andExpect(jsonPath("$.data.content[0].movementType").value("SUPPLIER_PAYMENT"))
            .andExpect(jsonPath("$.data.content[0].sourceType").value("SUPPLIER_PAYMENT"))
            .andExpect(jsonPath("$.data.content[0].sourceId").value(equalTo(paymentId), Long.class))
            .andExpect(jsonPath("$.data.content[0].referenceNo").value(referenceNo))
            .andExpect(jsonPath("$.data.content[0].sourceStatus").value("AVAILABLE"))
            .andExpect(jsonPath("$.data.content[0].paymentId").value(equalTo(paymentId), Long.class))
            .andExpect(jsonPath("$.data.content[0].paymentReference").value(paymentReference))
            .andExpect(jsonPath("$.data.content[0].receiptId").value(equalTo(receipt.getId()), Long.class))
            .andExpect(jsonPath("$.data.content[0].receiptCode").value(receiptCode))
            .andExpect(jsonPath("$.data.content[0].sourceUrl").value(historyUrl))
            .andReturn().getResponse();
        String returnedUrl = objectMapper.readTree(response.getContentAsString())
            .at("/data/content/0/sourceUrl").asText();
        navigationMvc.perform(get(URI.create("/api/goods-receipts/details?code=" + encodedCode)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(equalTo(receipt.getId()), Long.class))
            .andExpect(jsonPath("$.data.code").value(receiptCode));
        navigationMvc.perform(get(URI.create(returnedUrl)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content[0].id").value(equalTo(paymentId), Long.class))
            .andExpect(jsonPath("$.data.content[0].paymentReference").value(paymentReference))
            .andExpect(jsonPath("$.data.content[0].receiptId").value(equalTo(receipt.getId()), Long.class))
            .andExpect(jsonPath("$.data.content[0].cashSessionId").value(equalTo(sessionId), Long.class));
        assertThat(cashSessionService.calculateExpectedCash(sessionId).getExpectedClosingCash())
            .isEqualByComparingTo("70");

        Long otherSessionId = cashSessionService.openSession(
            OpenCashSessionRequest.builder().openingCash(new BigDecimal("50")).build()).getId();
        cashMovementService.recordMovement(new RecordCashMovementCommand(otherSessionId,
            CashMovementType.SUPPLIER_PAYMENT_REVERSAL, paymentId, "Unlinked reversal",
            new BigDecimal("30")));
        assertUnavailablePaymentSource(navigationMvc, otherSessionId, paymentId);
    }

    @Test
    void movementWithMissingPaymentRetainsLedgerFactsAndReturnsUnavailable() throws Exception {
        Long sessionId = cashSessionService.openSession(
            OpenCashSessionRequest.builder().openingCash(new BigDecimal("100")).build()).getId();
        Long missingPaymentId = Long.MAX_VALUE;
        cashMovementService.recordMovement(new RecordCashMovementCommand(sessionId,
            CashMovementType.SUPPLIER_PAYMENT, missingPaymentId, "Missing payment fixture",
            new BigDecimal("10")));

        assertUnavailablePaymentSource(navigationMockMvc(), sessionId, missingPaymentId);
        assertThat(cashSessionService.calculateExpectedCash(sessionId).getExpectedClosingCash())
            .isEqualByComparingTo("90");
    }

    private MockMvc navigationMockMvc() {
        return MockMvcBuilders.standaloneSetup(new CashSessionController(cashSessionService),
                new GoodsReceiptController(goodsReceiptService),
                new SupplierPaymentController(supplierPaymentService))
            .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
            .build();
    }

    private void assertUnavailablePaymentSource(MockMvc mvc, Long sessionId, Long sourceId) throws Exception {
        mvc.perform(get("/api/cash-sessions/{id}/movements", sessionId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalElements").value(1))
            .andExpect(jsonPath("$.data.content[0].sourceId").value(equalTo(sourceId), Long.class))
            .andExpect(jsonPath("$.data.content[0].sourceStatus").value("UNAVAILABLE"))
            .andExpect(jsonPath("$.data.content[0].paymentId").value(nullValue()))
            .andExpect(jsonPath("$.data.content[0].paymentReference").value(nullValue()))
            .andExpect(jsonPath("$.data.content[0].receiptId").value(nullValue()))
            .andExpect(jsonPath("$.data.content[0].receiptCode").value(nullValue()))
            .andExpect(jsonPath("$.data.content[0].sourceUrl").value(nullValue()))
            .andExpect(jsonPath("$.data.content[0].originalMovementId").value(nullValue()));
    }

    @Test
    void cancelledReceiptHasNoOutstandingPayable() {
        Supplier supplier = supplier();
        GoodsReceiptResponse receipt = receipt(supplier, null);

        GoodsReceiptResponse cancelled = goodsReceiptService.cancelGoodsReceipt(
            receipt.getCode(),
            CancelGoodsReceiptRequest.builder().reason("Posting correction").build()
        );

        assertThat(cancelled.getStatus()).isEqualTo(GoodsReceiptStatus.CANCELLED);
        assertThat(cancelled.getPaidAmount()).isEqualByComparingTo("0.0000");
        assertThat(cancelled.getOutstandingAmount()).isEqualByComparingTo("0.0000");
        assertThat(cancelled.getPaymentStatus()).isEqualTo(SupplierPaymentStatus.UNPAID);
        var supplierBalance = supplierService.getOutstandingBalance(supplier.getCode());
        assertThat(supplierBalance.getTotalPostedAmount()).isEqualByComparingTo("0.0000");
        assertThat(supplierBalance.getPaidAmount()).isEqualByComparingTo("0.0000");
        assertThat(supplierBalance.getOutstandingAmount()).isEqualByComparingTo("0.0000");
    }

    @Test
    void concurrentIdenticalIdempotencyRequestsReturnOnePayment() throws Exception {
        GoodsReceiptResponse receipt = receipt(supplier(), null);
        String paymentKey = key("same-key-same-request");
        CreateSupplierPaymentRequest request = payment(
            "40.0000", SupplierPaymentMethod.BANK_TRANSFER);

        List<Object> results = runConcurrentPayments(
            receipt.getCode(), paymentKey, List.of(request, request));

        assertThat(results).allMatch(SupplierPaymentResponse.class::isInstance);
        Long paymentId = ((SupplierPaymentResponse) results.get(0)).getId();
        assertThat(results)
            .extracting(result -> ((SupplierPaymentResponse) result).getId())
            .containsOnly(paymentId);
        assertThat(supplierPaymentService.getReceiptPaymentHistory(
            receipt.getCode(), PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
    }

    @Test
    void concurrentDifferentRequestsWithSameKeyProduceOneConflict() throws Exception {
        GoodsReceiptResponse receipt = receipt(supplier(), null);
        String paymentKey = key("same-key-different-request");

        List<Object> results = runConcurrentPayments(
            receipt.getCode(),
            paymentKey,
            List.of(
                payment("40.0000", SupplierPaymentMethod.BANK_TRANSFER),
                payment("50.0000", SupplierPaymentMethod.BANK_TRANSFER)
            )
        );

        assertThat(results).filteredOn(SupplierPaymentResponse.class::isInstance).hasSize(1);
        assertThat(results)
            .filteredOn(SupplierPaymentIdempotencyConflictException.class::isInstance)
            .hasSize(1);
        assertThat(supplierPaymentService.getReceiptPaymentHistory(
            receipt.getCode(), PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
    }

    @Test
    void failedInitialPaymentRollsBackReceiptStockAndPayment() {
        Supplier supplier = supplier();
        String noSessionKey = key("initial-cash-no-session");
        CreateGoodsReceiptRequest noSessionRequest = receiptRequest(
            supplier, payment("10.0000", SupplierPaymentMethod.CASH));

        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(
            noSessionKey, noSessionRequest))
            .isInstanceOf(CashSessionConflictException.class);
        assertPostingRolledBack(noSessionKey, noSessionRequest.getItems().get(0).getItemSku());

        String overpaymentKey = key("initial-overpayment");
        CreateGoodsReceiptRequest overpaymentRequest = receiptRequest(
            supplier, payment("101", SupplierPaymentMethod.BANK_TRANSFER));

        assertThatThrownBy(() -> goodsReceiptService.createGoodsReceipt(
            overpaymentKey, overpaymentRequest))
            .isInstanceOf(SupplierPaymentConflictException.class);
        assertPostingRolledBack(
            overpaymentKey, overpaymentRequest.getItems().get(0).getItemSku());
    }

    @Test
    void closedSessionRejectsCashVoidAndPreservesOriginalLedger() {
        GoodsReceiptResponse receipt = receipt(supplier(), null);
        var session = cashSessionService.openSession(OpenCashSessionRequest.builder()
            .openingCash(new BigDecimal("100.0000"))
            .build());
        SupplierPaymentResponse cash = supplierPaymentService.createPayment(
            receipt.getCode(), key("closed-session-cash"),
            payment("30.0000", SupplierPaymentMethod.CASH));
        cashSessionService.closeSession(session.getId(), CloseCashSessionRequest.builder()
            .actualClosingCash(new BigDecimal("70.0000"))
            .build());

        assertThatThrownBy(() -> supplierPaymentService.voidPayment(
            cash.getId(), voidRequest("Post-close correction attempt")))
            .isInstanceOf(CashSessionConflictException.class)
            .hasMessageContaining("original cash session is closed");

        SupplierPaymentResponse unchanged = supplierPaymentService.getReceiptPaymentHistory(
            receipt.getCode(), PageRequest.of(0, 10)).getContent().get(0);
        assertThat(unchanged.isVoided()).isFalse();
        assertThat(cashMovementRepository.findBySessionId(
            session.getId(), PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
    }

    @Test
    void cashPaymentTimeMustBelongToTheOpenSession() {
        GoodsReceiptResponse receipt = receipt(supplier(), null);
        var session = cashSessionService.openSession(OpenCashSessionRequest.builder()
            .openingCash(new BigDecimal("100.0000"))
            .build());
        CreateSupplierPaymentRequest request = payment(
            "10.0000", SupplierPaymentMethod.CASH);
        request.setPaidAt(session.getOpenedAt().minusSeconds(1));

        assertThatThrownBy(() -> supplierPaymentService.createPayment(
            receipt.getCode(), key("predates-session"), request))
            .isInstanceOf(CashSessionConflictException.class)
            .hasMessageContaining("cannot predate");
        assertThat(supplierPaymentService.getReceiptPaymentHistory(
            receipt.getCode(), PageRequest.of(0, 10)).getTotalElements()).isZero();
        assertThat(cashMovementRepository.findBySessionId(
            session.getId(), PageRequest.of(0, 10)).getTotalElements()).isZero();
    }

    @Test
    void paymentHistoryRetainsReceiptSupplierNameSnapshot() {
        Supplier supplier = supplier();
        String originalName = supplier.getName();
        GoodsReceiptResponse receipt = receipt(supplier, null);
        supplierPaymentService.createPayment(
            receipt.getCode(), key("supplier-rename"),
            payment("10.0000", SupplierPaymentMethod.BANK_TRANSFER));

        supplierService.updateSupplier(supplier.getCode(), UpdateSupplierRequest.builder()
            .name("Renamed supplier")
            .build());

        SupplierPaymentResponse history = supplierPaymentService.getReceiptPaymentHistory(
            receipt.getCode(), PageRequest.of(0, 10)).getContent().get(0);
        assertThat(history.getSupplierName()).isEqualTo(originalName);
    }

    @Test
    void databaseTriggersRejectInvalidPaymentFactsAndPartialVoid() {
        Supplier supplier = supplier();
        Supplier otherSupplier = supplier();
        GoodsReceiptResponse receipt = receipt(supplier, null);
        SupplierPaymentResponse payment = supplierPaymentService.createPayment(
            receipt.getCode(), key("trigger-base"),
            payment("10.0000", SupplierPaymentMethod.BANK_TRANSFER));

        assertThatThrownBy(() -> insertDirectPayment(
            receipt.getId(), otherSupplier.getId(), "1.0000", key("wrong-supplier")))
            .isInstanceOf(DataAccessException.class)
            .hasMessageContaining("supplier payment supplier does not match");
        assertThatThrownBy(() -> insertDirectPayment(
            receipt.getId(), supplier.getId(), "91", key("direct-overpay")))
            .isInstanceOf(DataAccessException.class)
            .hasMessageContaining("would overpay");
        assertThatThrownBy(() -> insertDirectFuturePayment(
            receipt.getId(),
            supplier.getId(),
            "1.0000",
            key("future-paid-at")))
            .isInstanceOf(DataAccessException.class)
            .hasMessageContaining("paid_at cannot be in the future");
        assertThatThrownBy(() -> jdbcTemplate.update(
            "UPDATE supplier_payments SET reference = ? WHERE id = ?",
            "edited", payment.getId()))
            .isInstanceOf(DataAccessException.class)
            .hasMessageContaining("facts are immutable");
        assertThatThrownBy(() -> jdbcTemplate.update(
            "UPDATE supplier_payments SET is_voided = TRUE WHERE id = ?", payment.getId()))
            .isInstanceOf(DataAccessException.class)
            .hasMessageContaining("complete first-time void");
        supplierPaymentService.voidPayment(payment.getId(),
            VoidSupplierPaymentRequest.builder().reason("Duplicate transfer").build());
        assertThatThrownBy(() -> jdbcTemplate.update(
            """
            UPDATE goods_receipts
            SET status = 'CANCELLED', cancelled_at = ?, cancelled_by = 'admin',
                cancellation_reason = 'Direct cancellation'
            WHERE id = ?
            """,
            Timestamp.from(Instant.now()),
            receipt.getId()))
            .isInstanceOf(DataAccessException.class)
            .hasMessageContaining("recorded supplier payments");

        GoodsReceiptResponse cancelled = receipt(supplier, null);
        goodsReceiptService.cancelGoodsReceipt(cancelled.getCode(),
            CancelGoodsReceiptRequest.builder().reason("Cancel for trigger test").build());
        assertThatThrownBy(() -> insertDirectPayment(
            cancelled.getId(), supplier.getId(), "1.0000", key("cancelled-receipt")))
            .isInstanceOf(DataAccessException.class)
            .hasMessageContaining("is not posted");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void paymentAndCancellationCannotBothSucceedAgainstTheSameReceipt(boolean cancellationFirst) throws Exception {
        GoodsReceiptResponse receipt = receipt(supplier(), null);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement statement = blocker.prepareStatement(
                    "SELECT id FROM goods_receipts WHERE id = ? FOR UPDATE")) {
                statement.setLong(1, receipt.getId());
                statement.executeQuery().close();
            }

            Callable<Object> cancelOperation = () -> runOperation(() ->
                goodsReceiptService.cancelGoodsReceipt(receipt.getCode(),
                    CancelGoodsReceiptRequest.builder().reason("Concurrent cancellation").build()));
            Callable<Object> paymentOperation = () -> runOperation(() ->
                supplierPaymentService.createPayment(receipt.getCode(), key("cancel-race"),
                    payment("25.0000", SupplierPaymentMethod.BANK_TRANSFER)));
            Future<Object> first = executor.submit(cancellationFirst ? cancelOperation : paymentOperation);
            assertThat(waitForLockWaiters(1)).isTrue();
            Future<Object> second = executor.submit(cancellationFirst ? paymentOperation : cancelOperation);
            assertThat(waitForLockWaiters(2)).isTrue();
            blocker.rollback();

            Object firstResult = first.get(20, TimeUnit.SECONDS);
            Object secondResult = second.get(20, TimeUnit.SECONDS);
            Object cancellationResult = cancellationFirst ? firstResult : secondResult;
            Object paymentResult = cancellationFirst ? secondResult : firstResult;
            assertThat(cancellationFirst ? cancellationResult : paymentResult)
                .isInstanceOf(cancellationFirst ? GoodsReceiptResponse.class : SupplierPaymentResponse.class);
            GoodsReceiptResponse persisted = goodsReceiptService.getGoodsReceiptDetails(receipt.getCode());
            if (cancellationResult instanceof GoodsReceiptResponse cancelled) {
                assertThat(cancelled.getStatus()).isEqualTo(GoodsReceiptStatus.CANCELLED);
                assertThat(paymentResult).isInstanceOf(SupplierPaymentConflictException.class);
                assertThat(persisted.getStatus()).isEqualTo(GoodsReceiptStatus.CANCELLED);
                assertThat(persisted.getPaidAmount()).isZero();
            } else {
                assertThat(paymentResult).isInstanceOf(SupplierPaymentResponse.class);
                assertThat(cancellationResult).isInstanceOfSatisfying(BusinessException.class, error ->
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GOODS_RECEIPT_HAS_PAYMENTS));
                assertThat(persisted.getStatus()).isEqualTo(GoodsReceiptStatus.POSTED);
                assertThat(persisted.getPaidAmount()).isEqualByComparingTo("25.0000");
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void cashSaleAndInitialCashReceiptUseCompatibleLockOrder() throws Exception {
        Supplier supplier = supplier();
        Item sharedItem = item();
        jdbcTemplate.update(
            "UPDATE items SET stock_store = 5.0000 WHERE id = ?", sharedItem.getId());
        var session = cashSessionService.openSession(OpenCashSessionRequest.builder()
            .openingCash(new BigDecimal("1000.0000"))
            .build());
        CreateGoodsReceiptRequest receiptRequest = CreateGoodsReceiptRequest.builder()
            .receivedDate(Instant.now())
            .supplierCode(supplier.getCode())
            .initialPayment(payment("100.0000", SupplierPaymentMethod.CASH))
            .items(List.of(CreateGoodsReceiptItemRequest.builder()
                .itemSku(sharedItem.getSku())
                .quantity(new BigDecimal("1.0000"))
                .purchasePrice(new BigDecimal("100.0000"))
                .stockLocation(StockLocation.STORE)
                .build()))
            .build();
        CreateSaleRequest saleRequest = CreateSaleRequest.builder()
            .discountAmount(BigDecimal.ZERO.setScale(4))
            .paidAmount(new BigDecimal("100.0000"))
            .paymentType(PaymentType.CASH)
            .saleItemList(List.of(CreateSaleItemRequest.builder()
                .itemSku(sharedItem.getSku())
                .quantity(new BigDecimal("1.0000"))
                .stockLocation(StockLocation.STORE)
                .build()))
            .build();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Object> receiptFuture = executor.submit(() -> runConcurrentOperation(
                ready, start, () -> goodsReceiptService.createGoodsReceipt(
                    key("cash-lock-receipt"), receiptRequest)));
            Future<Object> saleFuture = executor.submit(() -> runConcurrentOperation(
                ready, start, () -> saleService.createSale(key("cash-lock-sale"), saleRequest)));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            assertThat(receiptFuture.get(20, TimeUnit.SECONDS))
                .isInstanceOf(GoodsReceiptResponse.class);
            assertThat(saleFuture.get(20, TimeUnit.SECONDS)).isInstanceOf(SaleResponse.class);
        } finally {
            executor.shutdownNow();
        }
        assertThat(cashSessionService.calculateExpectedCash(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("1000.0000");
    }

    @Test
    void initialAndStandaloneCashPaymentsUseCompatibleIdempotencyLockOrder() throws Exception {
        Supplier supplier = supplier();
        GoodsReceiptResponse standaloneReceipt = receipt(supplier, null);
        Item blockedItem = item();
        var session = cashSessionService.openSession(OpenCashSessionRequest.builder()
            .openingCash(new BigDecimal("1000.0000"))
            .build());
        String receiptKey = key("initial-advisory-order");
        String sharedPaymentKey = initialPaymentIdempotencyKey(receiptKey);
        CreateGoodsReceiptRequest initialReceipt = CreateGoodsReceiptRequest.builder()
            .receivedDate(Instant.now())
            .supplierCode(supplier.getCode())
            .initialPayment(payment("100.0000", SupplierPaymentMethod.CASH))
            .items(List.of(CreateGoodsReceiptItemRequest.builder()
                .itemSku(blockedItem.getSku())
                .quantity(new BigDecimal("1.0000"))
                .purchasePrice(new BigDecimal("100.0000"))
                .stockLocation(StockLocation.STORE)
                .build()))
            .build();
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement statement = blocker.prepareStatement(
                    "SELECT id FROM items WHERE id = ? FOR UPDATE")) {
                statement.setLong(1, blockedItem.getId());
                statement.executeQuery().close();
            }

            Future<Object> receiptFuture = executor.submit(() -> runOperation(() ->
                goodsReceiptService.createGoodsReceipt(receiptKey, initialReceipt)));
            assertThat(waitForLockWaiters(1)).isTrue();

            Future<Object> paymentFuture = executor.submit(() -> runOperation(() ->
                supplierPaymentService.createPayment(
                    standaloneReceipt.getCode(),
                    sharedPaymentKey,
                    payment("10.0000", SupplierPaymentMethod.CASH))));
            assertThat(waitForLockWaiters(2)).isTrue();

            blocker.rollback();
            assertThat(receiptFuture.get(20, TimeUnit.SECONDS))
                .isInstanceOf(GoodsReceiptResponse.class);
            assertThat(paymentFuture.get(20, TimeUnit.SECONDS))
                .isInstanceOf(SupplierPaymentIdempotencyConflictException.class);
        } finally {
            executor.shutdownNow();
        }

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM supplier_payments WHERE idempotency_key = ?",
            Long.class,
            sharedPaymentKey)).isEqualTo(1L);
        assertThat(cashSessionService.calculateExpectedCash(session.getId()).getExpectedClosingCash())
            .isEqualByComparingTo("900.0000");
    }

    private List<Object> runConcurrentPayments(
            String receiptCode,
            String idempotencyKey,
            List<CreateSupplierPaymentRequest> requests) throws Exception {
        CountDownLatch ready = new CountDownLatch(requests.size());
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(requests.size());
        List<Future<Object>> futures = new ArrayList<>();
        try {
            for (CreateSupplierPaymentRequest request : requests) {
                futures.add(executor.submit(() -> runConcurrentOperation(
                    ready,
                    start,
                    () -> supplierPaymentService.createPayment(
                        receiptCode, idempotencyKey, request)
                )));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private Object runConcurrentOperation(
            CountDownLatch ready, CountDownLatch start, Callable<Object> operation) {
        setAuthentication();
        ready.countDown();
        try {
            start.await(10, TimeUnit.SECONDS);
            return operation.call();
        } catch (Exception exception) {
            return exception;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private Object runOperation(Callable<Object> operation) {
        setAuthentication();
        try {
            return operation.call();
        } catch (Exception exception) {
            return exception;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private boolean waitForLockWaiters(int expectedWaiters) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Long waiters = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM pg_stat_activity
                WHERE datname = current_database()
                  AND pid <> pg_backend_pid()
                  AND wait_event_type = 'Lock'
                """,
                Long.class);
            if (waiters != null && waiters >= expectedWaiters) {
                return true;
            }
            Thread.sleep(10);
        }
        return false;
    }

    private void assertPostingRolledBack(String receiptKey, String itemSku) {
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM goods_receipts WHERE create_idempotency_key = ?",
            Long.class,
            receiptKey)).isZero();
        assertThat(jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*)
            FROM stock_movements movement
            JOIN items item ON item.id = movement.product_id
            WHERE item.sku = ?
            """,
            Long.class,
            itemSku)).isZero();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT stock_store FROM items WHERE sku = ?",
            BigDecimal.class,
            itemSku)).isEqualByComparingTo("0.0000");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT stock_warehouse FROM items WHERE sku = ?", BigDecimal.class, itemSku)).isZero();
    }

    private void insertDirectPayment(
            Long receiptId, Long supplierId, String amount, String idempotencyKey) {
        insertDirectPaymentWithDatabaseTime(
            receiptId, supplierId, amount, idempotencyKey, false);
    }

    private void insertDirectFuturePayment(
            Long receiptId,
            Long supplierId,
            String amount,
            String idempotencyKey) {
        insertDirectPaymentWithDatabaseTime(
            receiptId, supplierId, amount, idempotencyKey, true);
    }

    private void insertDirectPaymentWithDatabaseTime(
            Long receiptId,
            Long supplierId,
            String amount,
            String idempotencyKey,
            boolean futurePaidAt) {
        String paidAtExpression = futurePaidAt
            ? "clock_timestamp()::timestamp + INTERVAL '1 hour'"
            : "clock_timestamp()::timestamp";
        jdbcTemplate.update(
            """
            INSERT INTO supplier_payments (
                goods_receipt_id, supplier_id, cash_session_id, amount,
                payment_method, paid_at, reference, note, actor, is_voided,
                idempotency_key, request_hash, created_at, version
            ) VALUES (?, ?, NULL, ?, 'BANK_TRANSFER', %s, NULL, NULL, 'admin', FALSE,
                      ?, REPEAT('a', 64), clock_timestamp()::timestamp, 0)
            """.formatted(paidAtExpression),
            receiptId,
            supplierId,
            new BigDecimal(amount),
            idempotencyKey
        );
    }

    private GoodsReceiptResponse receipt(
            Supplier supplier, CreateSupplierPaymentRequest initialPayment) {
        return goodsReceiptService.createGoodsReceipt(
            key("receipt"), receiptRequest(supplier, initialPayment));
    }

    private CreateGoodsReceiptRequest receiptRequest(
            Supplier supplier, CreateSupplierPaymentRequest initialPayment) {
        Item item = item();
        return CreateGoodsReceiptRequest.builder()
            .receivedDate(Instant.parse("2026-08-27T07:00:00Z"))
            .supplierCode(supplier.getCode())
            .description("Supplier payment integration receipt")
            .initialPayment(initialPayment)
            .items(List.of(CreateGoodsReceiptItemRequest.builder()
                .itemSku(item.getSku())
                .quantity(new BigDecimal("1.0000"))
                .purchasePrice(new BigDecimal("100.0000"))
                .stockLocation(StockLocation.STORE)
                .build()))
            .build();
    }

    private Supplier supplier() {
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        return supplierRepository.saveAndFlush(Supplier.builder()
            .code("PAY-SUP-" + suffix)
            .name("Payment Supplier " + suffix)
            .active(true)
            .build());
    }

    private Item item() {
        String suffix = UUID.randomUUID().toString();
        ItemCategory category = itemCategoryRepository.saveAndFlush(ItemCategory.builder()
            .code("PAY-CAT-" + suffix)
            .name("Supplier payment category " + suffix)
            .active(true)
            .build());
        Long id = jdbcTemplate.queryForObject(
            """
            INSERT INTO items (
                name, sku, price, stock_store, stock_warehouse,
                base_unit_of_measure, fractional_quantity_allowed, active,
                item_category_id, version
            ) VALUES (?, ?, 100.0000, 0.0000, 0.0000,
                      'PIECE', FALSE, TRUE, ?, 0)
            RETURNING id
            """,
            Long.class,
            "Supplier payment item " + suffix,
            "PAY-ITEM-" + suffix,
            category.getId());
        return itemRepository.findById(id).orElseThrow();
    }

    private CreateSupplierPaymentRequest payment(
            String amount, SupplierPaymentMethod method) {
        return CreateSupplierPaymentRequest.builder()
            .amount(new BigDecimal(amount))
            .paymentMethod(method)
            .paidAt(Instant.now())
            .reference("REF-" + method)
            .note("Integration payment")
            .build();
    }

    private VoidSupplierPaymentRequest voidRequest(String reason) {
        return VoidSupplierPaymentRequest.builder().reason(reason).build();
    }

    private String key(String purpose) {
        return purpose + "-" + UUID.randomUUID();
    }

    private String initialPaymentIdempotencyKey(String receiptIdempotencyKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(
                receiptIdempotencyKey.getBytes(StandardCharsets.UTF_8));
            return "RECEIPT-INITIAL:" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static void setAuthentication() {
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
