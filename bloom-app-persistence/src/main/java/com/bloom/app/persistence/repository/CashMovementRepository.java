package com.bloom.app.persistence.repository;

import com.bloom.app.domain.model.CashMovement;
import com.bloom.app.persistence.projection.CashMovementSourceRow;
import com.bloom.app.persistence.projection.CashMovementTotals;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface CashMovementRepository extends JpaRepository<CashMovement, Long> {
    Page<CashMovement> findBySessionId(Long sessionId, Pageable pageable);

    @Query(
        value = """
            SELECT new com.bloom.app.persistence.projection.CashMovementSourceRow(
                movement, sale.code, expense.id, payment.id, receipt.id, receipt.code, original.id)
            FROM CashMovement movement
            LEFT JOIN Sale sale ON movement.sourceType = SALE
                AND sale.id = movement.sourceId AND sale.cashSession.id = movement.session.id
            LEFT JOIN Expense expense ON movement.sourceType = EXPENSE
                AND expense.id = movement.sourceId AND expense.cashSession.id = movement.session.id
            LEFT JOIN SupplierPayment payment ON movement.sourceType = SUPPLIER_PAYMENT
                AND payment.id = movement.sourceId AND payment.cashSession.id = movement.session.id
            LEFT JOIN payment.receipt receipt
            LEFT JOIN CashMovement original ON original.session.id = movement.session.id
                AND original.sourceType = movement.sourceType AND original.sourceId = movement.sourceId
                AND ((movement.movementType = EXPENSE_REVERSAL AND original.movementType = EXPENSE)
                  OR (movement.movementType = SUPPLIER_PAYMENT_REVERSAL
                      AND original.movementType = SUPPLIER_PAYMENT))
            WHERE movement.session.id = :sessionId
            """,
        countQuery = "SELECT COUNT(movement) FROM CashMovement movement WHERE movement.session.id = :sessionId"
    )
    Page<CashMovementSourceRow> findHistoryBySessionId(@Param("sessionId") Long sessionId, Pageable pageable);

    Optional<CashMovement> findByIdempotencyKey(String idempotencyKey);

    @Query("""
        SELECT new com.bloom.app.persistence.projection.CashMovementTotals(
            COALESCE(SUM(CASE
                WHEN movement.direction = com.bloom.app.domain.enums.CashMovementDirection.IN
                THEN movement.amount ELSE 0 END), 0),
            COALESCE(SUM(CASE
                WHEN movement.direction = com.bloom.app.domain.enums.CashMovementDirection.OUT
                THEN movement.amount ELSE 0 END), 0)
        )
        FROM CashMovement movement
        WHERE movement.session.id = :sessionId
        """)
    CashMovementTotals sumAmountsBySession(@Param("sessionId") Long sessionId);

    @Query(
        value = "SELECT pg_advisory_xact_lock(hashtextextended(CAST(:key AS text), 0))",
        nativeQuery = true
    )
    void lockIdempotencyKey(@Param("key") String key);
}
