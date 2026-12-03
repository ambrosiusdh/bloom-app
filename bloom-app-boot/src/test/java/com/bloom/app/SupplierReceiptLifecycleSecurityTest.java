package com.bloom.app;

import com.bloom.app.api.dto.UserSessionData;
import com.bloom.app.api.dto.response.goodsreceipt.GoodsReceiptResponse;
import com.bloom.app.api.dto.response.supplier.SupplierResponse;
import com.bloom.app.config.SecurityConfig;
import com.bloom.app.domain.enums.GoodsReceiptStatus;
import com.bloom.app.domain.model.User;
import com.bloom.app.domain.properties.CorsProperties;
import com.bloom.app.service.GoodsReceiptService;
import com.bloom.app.service.SupplierService;
import com.bloom.app.service.UserService;
import com.bloom.app.web.controller.GoodsReceiptController;
import com.bloom.app.web.controller.SupplierController;
import com.bloom.app.web.security.AuthenticatedSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({SupplierController.class, GoodsReceiptController.class})
@Import({SecurityConfig.class, AuthenticatedSessionService.class})
@EnableConfigurationProperties(CorsProperties.class)
class SupplierReceiptLifecycleSecurityTest {
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SupplierService supplierService;

    @MockitoBean
    private GoodsReceiptService goodsReceiptService;

    @MockitoBean
    private UserService userService;

    @Test
    void anonymousRequestsCannotReactivateOrCancel() throws Exception {
        mockMvc.perform(patch("/api/suppliers/SUP-1/activation")
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/goods-receipts/cancel").queryParam("code", "GR/XI-2026/0042")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Duplicate\"}"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/goods-receipts/submission").header("Idempotency-Key", "original-key"))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(supplierService, goodsReceiptService);
    }

    @Test
    @WithMockUser(username = "cashier", roles = "USER")
    void validAuthenticatedSessionCanReactivateAndCancel() throws Exception {
        when(userService.findUserById(41L)).thenReturn(User.builder()
            .id(41L).username("cashier").name("Test cashier").role("CASHIER").build());
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("currentUser", UserSessionData.builder()
            .accountId("41").username("cashier").name("Test cashier").role("CASHIER").build());
        when(supplierService.setSupplierActive("SUP-1", true))
            .thenReturn(SupplierResponse.builder().code("SUP-1").active(true).build());
        when(goodsReceiptService.cancelGoodsReceipt(eq("GR/XI-2026/0042"), any()))
            .thenReturn(GoodsReceiptResponse.builder().status(GoodsReceiptStatus.CANCELLED).build());

        mockMvc.perform(patch("/api/suppliers/SUP-1/activation").session(session)
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.active").value(true));
        mockMvc.perform(post("/api/goods-receipts/cancel").queryParam("code", "GR/XI-2026/0042")
                .session(session).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Duplicate\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCELLED"));
    }
}
