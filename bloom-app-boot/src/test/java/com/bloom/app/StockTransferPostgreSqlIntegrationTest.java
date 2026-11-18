package com.bloom.app;

import com.bloom.app.api.dto.request.stocktransfer.CreateStockTransferRequest;
import com.bloom.app.api.dto.request.stocktransfer.StockTransferLineRequest;
import com.bloom.app.domain.enums.StockLocation;
import com.bloom.app.domain.model.UnitOfMeasure;
import com.bloom.app.service.StockTransferService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"bloom.backup.enabled=false", "spring.jpa.show-sql=false",
    "logging.level.org.hibernate=ERROR", "logging.level.org.springframework.web=INFO"})
@AutoConfigureMockMvc(addFilters = false)
class StockTransferPostgreSqlIntegrationTest {
    private static final String EXTERNAL_DATABASE_URL = System.getProperty("bloom.test.database.url");
    private static final PostgreSQLContainer<?> POSTGRES = startPostgresWhenRequired();

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StockTransferService transfers;

    private String firstSku;
    private String secondSku;
    private long firstId;
    private long secondId;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES == null
            ? EXTERNAL_DATABASE_URL : POSTGRES.getJdbcUrl());
        registry.add("spring.datasource.username", () -> POSTGRES == null
            ? System.getProperty("bloom.test.database.username", "postgres") : POSTGRES.getUsername());
        registry.add("spring.datasource.password", () -> POSTGRES == null
            ? System.getProperty("bloom.test.database.password", "postgres") : POSTGRES.getPassword());
    }

    @BeforeEach
    void createOwnItems() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("transfer-regression", "ignored", List.of()));
        firstSku = "TRANSFER-QA-A-" + UUID.randomUUID();
        secondSku = "TRANSFER-QA-B-" + UUID.randomUUID();
        firstId = insertItem(firstSku, false);
        secondId = insertItem(secondSku, true);
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @AfterAll
    static void stopPostgres() {
        if (POSTGRES != null) POSTGRES.stop();
    }

    @Test
    void transfersWholeAndFractionalLinesWithOneParentAndPersistedMovementDetail() throws Exception {
        var result = submit(batch()).andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.lines.length()").value(2))
            .andExpect(jsonPath("$.data.movements.length()").value(4))
            .andExpect(jsonPath("$.data.createdBy").value("transfer-regression"))
            .andReturn();
        var data = mapper.readTree(result.getResponse().getContentAsString()).path("data");
        long parentId = data.path("id").asLong();
        String code = data.path("code").asText();
        assertThat(data.path("createdAt").asText()).isNotBlank();
        assertThat(balance(firstId)).containsEntry("stock_store", new BigDecimal("8.0000"))
            .containsEntry("stock_warehouse", new BigDecimal("4.0000"));
        assertThat(balance(secondId)).containsEntry("stock_store", new BigDecimal("9.8750"))
            .containsEntry("stock_warehouse", new BigDecimal("2.1250"));
        for (long itemId : List.of(firstId, secondId)) {
            assertThat(jdbc.queryForObject("SELECT stock_store + stock_warehouse FROM items WHERE id=?",
                BigDecimal.class, itemId)).isEqualByComparingTo("12");
            var movements = jdbc.queryForList("SELECT * FROM stock_movements WHERE source_type='TRANSFER' "
                + "AND source_id=? AND product_id=? ORDER BY id", parentId, itemId);
            assertThat(movements).hasSize(2);
            assertThat(movements.get(0)).containsEntry("movement_type", "OUT")
                .containsEntry("stock_location", "STORE").containsEntry("reference_no", code);
            assertThat(movements.get(1)).containsEntry("movement_type", "IN")
                .containsEntry("stock_location", "WAREHOUSE").containsEntry("reference_no", code);
            assertThat(movements.get(0).get("quantity")).isEqualTo(movements.get(1).get("quantity"));
        }
        mockMvc.perform(get("/api/stock-transfers/details").param("code", code))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.description").value("Regression note"))
            .andExpect(jsonPath("$.data.movements[0].sourceId").value(parentId))
            .andExpect(jsonPath("$.data.movements[0].referenceNo").value(code));
        mockMvc.perform(get("/api/stock-transfers").param("code", code).param("page", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content[0].lineCount").value(2));
    }

    @Test
    void rejectsUnknownSecondItemWithoutPersistingTheValidFirstLine() throws Exception {
        var request = batch();
        request.getLines().get(1).setItemSku("MISSING-" + UUID.randomUUID());
        assertRejected(request, "lines[1].itemSku", "ITEM_NOT_FOUND");
    }

    @Test
    void rejectsInactiveSecondItemWithoutPersistingTheValidFirstLine() throws Exception {
        jdbc.update("UPDATE items SET active=false WHERE id=?", secondId);
        assertRejected(batch(), "lines[1].itemSku", "ITEM_INACTIVE");
    }

    @Test
    void rejectsInsufficientStockOnSecondLine() throws Exception {
        var request = batch();
        request.getLines().get(1).setQuantity(new BigDecimal("10.0001"));
        assertRejected(request, "lines[1].quantity", "INSUFFICIENT_STOCK");
    }

    @Test
    void rejectsDuplicateTrimmedSkuOnSecondLine() throws Exception {
        var request = batch();
        request.getLines().get(1).setItemSku(" " + firstSku + " ");
        assertRejected(request, "lines[1].itemSku", "DUPLICATE_ITEM");
    }

    @Test
    void rejectsSameLocationAtTheBackend() throws Exception {
        var request = batch();
        request.setDestinationLocation(StockLocation.STORE);
        assertRejected(request, "destinationLocation", "SAME_LOCATION");
    }

    @Test
    void rejectsFractionalWholeUnitAndMismatchedUnit() throws Exception {
        var request = batch();
        request.getLines().get(0).setQuantity(new BigDecimal("0.5"));
        assertRejected(request, "lines[0].quantity", "INVALID_QUANTITY");
        request = batch();
        request.getLines().get(1).setUnitOfMeasure(UnitOfMeasure.PIECE);
        assertRejected(request, "lines[1].unitOfMeasure", "UNIT_MISMATCH");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "-1", "0.00001", "1.00000", "1000000000000000", "1E+20"})
    void rejectsInvalidQuantityAndPrecisionWithoutAnyWrites(String value) throws Exception {
        var request = batch();
        request.getLines().get(1).setQuantity(value == null ? null : new BigDecimal(value));
        var before = snapshot();
        var response = submit(request).andExpect(status().isBadRequest()).andReturn();
        var body = mapper.readTree(response.getResponse().getContentAsString());
        var errors = body.has("errors") ? body.path("errors") : body.path("message");
        assertThat(errors.get(0).path("field").asText()).isEqualTo("lines[1].quantity");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void rejectsDestinationNumericOverflowBeforeAnyWrite() throws Exception {
        jdbc.update("UPDATE items SET stock_warehouse=999999999999999.9999 WHERE id=?", secondId);
        assertRejected(batch(), "lines[1].quantity", "DESTINATION_STOCK_OVERFLOW");
    }

    @Test
    void rollsBackAllBalancesParentLinesAndMovementsWhenLaterMovementInsertFails() throws Exception {
        var before = snapshot();
        // This constraint affects only this test's own item in the isolated test database.
        String constraint = "qa_transfer_failure_" + secondId;
        jdbc.execute("ALTER TABLE stock_movements ADD CONSTRAINT " + constraint
            + " CHECK (NOT (product_id=" + secondId + " AND source_type='TRANSFER' AND movement_type='IN'))");
        try {
            assertThatThrownBy(() -> transfers.createStockTransfer(UUID.randomUUID().toString(), batch()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        } finally {
            jdbc.execute("ALTER TABLE stock_movements DROP CONSTRAINT " + constraint);
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void retrievesHistoricalSingleLineSnapshotsAfterItemRenameAndDeactivation() throws Exception {
        String code = "HISTORICAL-" + UUID.randomUUID();
        long parent = jdbc.queryForObject("INSERT INTO stock_transfers(code,request_key,request_hash,"
            + "source_location,destination_location,description,created_by,created_at) "
            + "VALUES(?,?,?,'STORE','WAREHOUSE','Old note','old-user','2026-01-02 03:04:05') RETURNING id",
            Long.class, code, UUID.randomUUID().toString(), "0".repeat(64));
        jdbc.update("INSERT INTO stock_transfer_lines(stock_transfer_id,item_id,item_sku,item_name,"
            + "unit_of_measure,quantity) VALUES(?,?,?,?, 'PIECE',2)", parent, firstId, firstSku, "Original item");
        jdbc.update("UPDATE items SET sku=?, name='Renamed', active=false WHERE id=?",
            "RENAMED-" + UUID.randomUUID(), firstId);
        mockMvc.perform(get("/api/stock-transfers/details").param("code", code))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.lines.length()").value(1))
            .andExpect(jsonPath("$.data.lines[0].itemSku").value(firstSku))
            .andExpect(jsonPath("$.data.lines[0].itemName").value("Original item"))
            .andExpect(jsonPath("$.data.createdBy").value("old-user"))
            .andExpect(jsonPath("$.data.movements").isEmpty());
    }

    private void assertRejected(CreateStockTransferRequest request, String field, String code) throws Exception {
        var before = snapshot();
        submit(request).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value(field))
            .andExpect(jsonPath("$.errors[0].code").value(code));
        assertThat(snapshot()).isEqualTo(before);
    }

    private ResultActions submit(CreateStockTransferRequest request) throws Exception {
        return mockMvc.perform(post("/api/stock-transfers").header("Idempotency-Key", UUID.randomUUID())
            .contentType("application/json").content(mapper.writeValueAsString(request)));
    }

    private List<?> snapshot() {
        return List.of(jdbc.queryForList("SELECT * FROM items WHERE id IN (?,?) ORDER BY id", firstId, secondId),
            jdbc.queryForList("SELECT * FROM stock_transfers ORDER BY id"),
            jdbc.queryForList("SELECT * FROM stock_transfer_lines ORDER BY id"),
            jdbc.queryForList("SELECT * FROM stock_movements ORDER BY id"));
    }

    private Map<String, Object> balance(long itemId) {
        return jdbc.queryForMap("SELECT stock_store,stock_warehouse FROM items WHERE id=?", itemId);
    }

    private long insertItem(String sku, boolean fractional) {
        return jdbc.queryForObject("INSERT INTO items(name,sku,price,stock_store,stock_warehouse,"
            + "base_unit_of_measure,fractional_quantity_allowed,active,item_category_id,version) "
            + "VALUES(?,?,10,10,2,?,?,true,1,0) RETURNING id", Long.class,
            "Regression " + sku, sku, fractional ? "METER" : "PIECE", fractional);
    }

    private CreateStockTransferRequest batch() {
        return CreateStockTransferRequest.builder().sourceLocation(StockLocation.STORE)
            .destinationLocation(StockLocation.WAREHOUSE).description(" Regression note ")
            .lines(List.of(StockTransferLineRequest.builder().itemSku(firstSku).quantity(new BigDecimal("2"))
                    .unitOfMeasure(UnitOfMeasure.PIECE).build(),
                StockTransferLineRequest.builder().itemSku(secondSku).quantity(new BigDecimal("0.1250"))
                    .unitOfMeasure(UnitOfMeasure.METER).build())).build();
    }

    private static PostgreSQLContainer<?> startPostgresWhenRequired() {
        if (EXTERNAL_DATABASE_URL != null) return null;
        var postgres = new PostgreSQLContainer<>("postgres:15-alpine");
        postgres.start();
        return postgres;
    }
}
