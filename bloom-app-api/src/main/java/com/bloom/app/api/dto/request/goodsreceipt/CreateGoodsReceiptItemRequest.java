package com.bloom.app.api.dto.request.goodsreceipt;

import com.bloom.app.api.validation.WholeRupiah;
import io.swagger.v3.oas.annotations.media.Schema;
import com.bloom.app.domain.enums.StockLocation;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateGoodsReceiptItemRequest {

    @NotBlank(message = "Item SKU is required")
    private String itemSku;

    @NotNull(message = "Quantity is required")
    @Positive(message = "Quantity must be positive")
    private BigDecimal quantity;

    @NotNull(message = "Purchase price is required")
    @Positive(message = "Purchase price must be positive")
    @WholeRupiah
    @Schema(description = "Whole rupiah, up to 15 digits", maximum = "999999999999999",
        multipleOf = 1, example = "12500")
    private BigDecimal purchasePrice;

    @NotNull(message = "Stock location is required")
    private StockLocation stockLocation;
}
