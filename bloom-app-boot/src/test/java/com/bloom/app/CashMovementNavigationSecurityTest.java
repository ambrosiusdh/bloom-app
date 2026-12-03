package com.bloom.app;

import com.bloom.app.api.dto.UserSessionData;
import com.bloom.app.api.dto.response.cashsession.CashMovementResponse;
import com.bloom.app.api.dto.response.cashsession.CashMovementSourceStatus;
import com.bloom.app.api.dto.response.sale.SaleResponse;
import com.bloom.app.config.SecurityConfig;
import com.bloom.app.domain.enums.CashMovementSourceType;
import com.bloom.app.domain.enums.CashMovementType;
import com.bloom.app.domain.exception.UserNotFoundException;
import com.bloom.app.domain.model.User;
import com.bloom.app.domain.properties.CorsProperties;
import com.bloom.app.service.CashSessionService;
import com.bloom.app.service.ExpenseService;
import com.bloom.app.service.SaleService;
import com.bloom.app.service.SupplierPaymentService;
import com.bloom.app.service.UserService;
import com.bloom.app.web.controller.CashSessionController;
import com.bloom.app.web.controller.ExpenseController;
import com.bloom.app.web.controller.SaleController;
import com.bloom.app.web.controller.SupplierPaymentController;
import com.bloom.app.web.security.AuthenticatedSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URI;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({CashSessionController.class, SaleController.class, ExpenseController.class,
    SupplierPaymentController.class})
@Import({SecurityConfig.class, AuthenticatedSessionService.class})
@EnableConfigurationProperties(CorsProperties.class)
class CashMovementNavigationSecurityTest {
    private static final String MOVEMENTS = "/api/cash-sessions/7/movements";
    private static final String SALE_CODE = "SALE/IX-2026/0004";
    private static final URI SALE_DETAILS = URI.create("/api/sales/details?code=SALE%2FIX-2026%2F0004");
    private static final String RECEIPT_CODE = "GR/XI-2026/0042";
    private static final URI PAYMENT_HISTORY =
        URI.create("/api/goods-receipts/payments?code=GR%2FXI-2026%2F0042");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CashSessionService cashSessionService;

    @MockitoBean
    private SaleService saleService;

    @MockitoBean
    private ExpenseService expenseService;

    @MockitoBean
    private SupplierPaymentService supplierPaymentService;

    @MockitoBean
    private UserService userService;

    @Test
    void anonymousRequestsCannotReadMovementsOrFollowSourceLinks() throws Exception {
        mockMvc.perform(get(MOVEMENTS)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(SALE_DETAILS)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(PAYMENT_HISTORY)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/expenses/6")).andExpect(status().isUnauthorized());
        verifyNoInteractions(cashSessionService, saleService, expenseService, supplierPaymentService);
    }

    @Test
    @WithMockUser(username = "cashier")
    void deletedAccountCannotReadMovementMetadata() throws Exception {
        when(userService.findUserById(41L)).thenThrow(new UserNotFoundException("41"));

        mockMvc.perform(get(MOVEMENTS).session(cashierSession()))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(cashSessionService);
    }

    @Test
    @WithMockUser(username = "cashier")
    void authenticatedCashierCanReadNavigationAndOpenSlashContainingCodes() throws Exception {
        when(userService.findUserById(41L)).thenReturn(User.builder()
            .id(41L).username("cashier").name("Test cashier").role("CASHIER").build());
        when(cashSessionService.getSessionMovements(eq(7L), any())).thenReturn(new PageImpl<>(List.of(
            CashMovementResponse.builder()
                .movementType(CashMovementType.SUPPLIER_PAYMENT_REVERSAL)
                .sourceType(CashMovementSourceType.SUPPLIER_PAYMENT)
                .sourceId(5L).referenceNo("SUPPLIER-PAYMENT-5-VOID")
                .sourceStatus(CashMovementSourceStatus.AVAILABLE)
                .sourceUrl(PAYMENT_HISTORY.toString()).receiptId(42L).receiptCode(RECEIPT_CODE)
                .originalMovementId(19L)
                .build(),
            CashMovementResponse.builder()
                .sourceType(CashMovementSourceType.EXPENSE).sourceId(6L).referenceNo("EXPENSE-6")
                .sourceStatus(CashMovementSourceStatus.UNAVAILABLE)
                .build())));
        when(saleService.getSaleDetails(SALE_CODE))
            .thenReturn(SaleResponse.builder().code(SALE_CODE).build());
        when(supplierPaymentService.getReceiptPaymentHistory(eq(RECEIPT_CODE), any()))
            .thenReturn(Page.empty());
        MockHttpSession session = cashierSession();

        mockMvc.perform(get(MOVEMENTS).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content[0].sourceUrl").value(PAYMENT_HISTORY.toString()))
            .andExpect(jsonPath("$.data.content[0].receiptId").value(42))
            .andExpect(jsonPath("$.data.content[0].receiptCode").value(RECEIPT_CODE))
            .andExpect(jsonPath("$.data.content[0].originalMovementId").value(19))
            .andExpect(jsonPath("$.data.content[1].sourceStatus").value("UNAVAILABLE"))
            .andExpect(jsonPath("$.data.content[1].sourceUrl").value(org.hamcrest.Matchers.nullValue()));
        mockMvc.perform(get(SALE_DETAILS).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.code").value(SALE_CODE));
        mockMvc.perform(get(PAYMENT_HISTORY).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.content").isEmpty());
    }

    private MockHttpSession cashierSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("currentUser", UserSessionData.builder()
            .accountId("41").username("cashier").name("Test cashier").role("CASHIER").build());
        return session;
    }
}
