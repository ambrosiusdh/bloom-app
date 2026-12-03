package com.bloom.app.service.util;

import com.bloom.app.domain.validation.RupiahAmount;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class CashMoneyUtil {
    private CashMoneyUtil() {
    }

    public static BigDecimal requireNonNegative(BigDecimal value, String fieldName) {
        BigDecimal normalized = requireAmount(value, fieldName);
        if (value.signum() < 0) {
            throw new IllegalArgumentException(fieldName + " must not be negative");
        }
        return normalized;
    }

    public static BigDecimal requirePositive(BigDecimal value, String fieldName) {
        BigDecimal normalized = requireAmount(value, fieldName);
        if (value.signum() <= 0) {
            throw new IllegalArgumentException(fieldName + " must be positive");
        }
        return normalized;
    }

    public static BigDecimal lineAmount(BigDecimal quantity, BigDecimal unitPrice) {
        return quantity.multiply(unitPrice).setScale(RupiahAmount.SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal exactRupiah(BigDecimal value) {
        return value.setScale(RupiahAmount.SCALE, RoundingMode.UNNECESSARY);
    }

    public static BigDecimal requireAmount(BigDecimal value, String fieldName) {
        if (value == null) {
            throw new IllegalArgumentException(fieldName + " is required");
        }
        if (!RupiahAmount.isInRange(value)) {
            throw new IllegalArgumentException(fieldName + " exceeds NUMERIC(15,0)");
        }
        if (!RupiahAmount.isWhole(value)) {
            throw new IllegalArgumentException(fieldName + " must be whole rupiah");
        }
        return exactRupiah(value);
    }
}
