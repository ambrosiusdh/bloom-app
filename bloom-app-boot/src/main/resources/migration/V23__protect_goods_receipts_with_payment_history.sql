-- Protect future cancellations, including receipts whose recorded payments were voided.
-- Existing receipts, payment records, and stock movements are not modified.
CREATE OR REPLACE FUNCTION reject_goods_receipt_cancellation_with_active_payments()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF OLD.status = 'POSTED'
        AND NEW.status = 'CANCELLED'
        AND EXISTS (
            SELECT 1
            FROM supplier_payments payment
            WHERE payment.goods_receipt_id = OLD.id
        ) THEN
        RAISE EXCEPTION
            'goods receipt % cannot be cancelled while it has recorded supplier payments', OLD.id;
    END IF;
    RETURN NEW;
END;
$$;
