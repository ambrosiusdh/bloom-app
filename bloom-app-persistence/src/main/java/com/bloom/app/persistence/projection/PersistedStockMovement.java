package com.bloom.app.persistence.projection;

import com.bloom.app.domain.model.StockMovement;
import java.time.Instant;

/** Scalar timestamp bypasses the persistence context's unrounded creation time. */
public interface PersistedStockMovement {
    StockMovement getMovement();
    Instant getCreatedAt();
}
