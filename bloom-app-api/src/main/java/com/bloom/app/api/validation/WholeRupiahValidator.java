package com.bloom.app.api.validation;

import com.bloom.app.domain.validation.RupiahAmount;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.math.BigDecimal;

public class WholeRupiahValidator implements ConstraintValidator<WholeRupiah, BigDecimal> {
    @Override
    public boolean isValid(BigDecimal value, ConstraintValidatorContext context) {
        return value == null || (RupiahAmount.isInRange(value) && RupiahAmount.isWhole(value));
    }
}
