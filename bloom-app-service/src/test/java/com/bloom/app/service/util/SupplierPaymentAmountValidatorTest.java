package com.bloom.app.service.util;

import com.bloom.app.domain.exception.SupplierPaymentAmountValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SupplierPaymentAmountValidatorTest {
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"-1", "0", "-0.0001", "1.00001", "1.01", "1000000000000000"})
    void rejectsInvalidWholeRupiahAmountsAndMarksTheirField(String raw) {
        BigDecimal amount = raw == null ? null : new BigDecimal(raw);
        assertThatThrownBy(() -> CashMoneyUtil.requirePositive(amount, "Supplier payment amount"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SupplierPaymentAmountValidator.requirePositive(amount))
            .isInstanceOf(SupplierPaymentAmountValidationException.class)
            .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "1.00000", "25.00", "100", "999999999999999.00"})
    void normalizesWholeRupiahWithoutChangingTheValue(String raw) {
        BigDecimal amount = new BigDecimal(raw);
        assertThat(SupplierPaymentAmountValidator.requirePositive(amount)).isEqualTo(amount.setScale(0));
        assertThat(SupplierPaymentAmountValidator.requirePositive(amount))
            .isEqualTo(CashMoneyUtil.requirePositive(amount, "Supplier payment amount"));
    }

    @Test
    void doesNotInferAnEarlierNegativeInputFromReceivedPositiveOne() {
        assertThat(SupplierPaymentAmountValidator.requirePositive(new BigDecimal("1")))
            .isEqualTo(BigDecimal.ONE);
    }
}
