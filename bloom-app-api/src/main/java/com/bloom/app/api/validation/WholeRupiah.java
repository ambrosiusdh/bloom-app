package com.bloom.app.api.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = WholeRupiahValidator.class)
public @interface WholeRupiah {
    String message() default "Amount must be whole rupiah with at most 15 integer digits";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
