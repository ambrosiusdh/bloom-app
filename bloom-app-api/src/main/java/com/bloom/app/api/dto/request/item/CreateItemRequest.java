package com.bloom.app.api.dto.request.item;

import com.bloom.app.api.validation.WholeRupiah;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import com.bloom.app.domain.model.UnitOfMeasure;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class CreateItemRequest {
    @NotBlank
    private String name;
    @NotBlank
    private String categoryCode;

    private String sku;
    private String description;

    @NotNull
    @PositiveOrZero
    @WholeRupiah
    @Schema(description = "Whole rupiah, up to 15 digits", maximum = "999999999999999",
        multipleOf = 1, example = "12500")
    private BigDecimal price;

    @NotNull
    private UnitOfMeasure baseUnitOfMeasure;

    @NotNull
    @Builder.Default
    private Boolean fractionalQuantityAllowed = false;

    @PositiveOrZero
    @Builder.Default
    private BigDecimal stockStore = BigDecimal.ZERO;

    @PositiveOrZero
    @Builder.Default
    private BigDecimal stockWarehouse = BigDecimal.ZERO;
}
