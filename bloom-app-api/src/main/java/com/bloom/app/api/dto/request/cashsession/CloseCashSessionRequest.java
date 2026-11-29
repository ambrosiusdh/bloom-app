package com.bloom.app.api.dto.request.cashsession;

import com.bloom.app.api.validation.WholeRupiah;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CloseCashSessionRequest {
    @NotNull(message = "Actual closing cash is required")
    @DecimalMin(value = "0", message = "Actual closing cash must not be negative")
    @WholeRupiah
    @Schema(description = "Whole rupiah, up to 15 digits", maximum = "999999999999999",
        multipleOf = 1, example = "12500")
    private BigDecimal actualClosingCash;
}
