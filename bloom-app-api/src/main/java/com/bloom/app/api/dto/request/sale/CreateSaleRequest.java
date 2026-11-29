package com.bloom.app.api.dto.request.sale;

import com.bloom.app.api.validation.WholeRupiah;
import io.swagger.v3.oas.annotations.media.Schema;
import com.bloom.app.api.dto.request.saleitem.CreateSaleItemRequest;
import com.bloom.app.domain.enums.PaymentType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class CreateSaleRequest {
    @NotNull
    @WholeRupiah
    @Schema(description = "Whole rupiah, up to 15 digits", maximum = "999999999999999",
        multipleOf = 1, example = "12500")
    private BigDecimal discountAmount;

    @NotNull
    @WholeRupiah
    @Schema(description = "Whole rupiah, up to 15 digits", maximum = "999999999999999",
        multipleOf = 1, example = "12500")
    private BigDecimal paidAmount;

    private String description = "";
    @NotEmpty
    @Valid
    private List<CreateSaleItemRequest> saleItemList;

    @NotNull
    private PaymentType paymentType;
}
