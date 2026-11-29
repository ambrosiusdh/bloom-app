package com.bloom.app.domain.validation;

import java.math.BigDecimal;

public final class RupiahAmount {
    public static final int SCALE = 0;
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999999");

    private RupiahAmount() {
    }

    public static boolean isWhole(BigDecimal value) {
        return value.stripTrailingZeros().scale() <= SCALE;
    }

    public static boolean isInRange(BigDecimal value) {
        return value.abs().compareTo(MAX_AMOUNT) <= 0;
    }
}
