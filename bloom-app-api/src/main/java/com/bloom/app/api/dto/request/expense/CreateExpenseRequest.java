package com.bloom.app.api.dto.request.expense;

import com.bloom.app.api.validation.WholeRupiah;
import io.swagger.v3.oas.annotations.media.Schema;
import com.bloom.app.domain.enums.ExpenseCategory;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateExpenseRequest {
    @NotNull(message = "Expected cash session ID is required")
    @Positive(message = "Expected cash session ID must be positive")
    private Long expectedCashSessionId;

    @NotNull(message = "Expense amount is required")
    @DecimalMin(value = "0", inclusive = false, message = "Expense amount must be positive")
    @WholeRupiah
    @Schema(description = "Whole rupiah, up to 15 digits", maximum = "999999999999999",
        multipleOf = 1, example = "12500")
    private BigDecimal amount;

    @NotNull(message = "Expense category is required")
    private ExpenseCategory category;

    @Size(max = 255, message = "Expense description must not exceed 255 characters")
    private String description;
}
