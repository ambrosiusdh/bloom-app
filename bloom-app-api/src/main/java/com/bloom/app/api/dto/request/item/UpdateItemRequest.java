package com.bloom.app.api.dto.request.item;

import com.bloom.app.api.validation.WholeRupiah;
import io.swagger.v3.oas.annotations.media.Schema;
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
public class UpdateItemRequest {
    private String name;
    private String sku;
    private String description;
    @PositiveOrZero
    @WholeRupiah
    @Schema(description = "Whole rupiah, up to 15 digits", maximum = "999999999999999",
        multipleOf = 1, example = "12500")
    private BigDecimal price;
    private UnitOfMeasure baseUnitOfMeasure;
    private Boolean fractionalQuantityAllowed;
}
