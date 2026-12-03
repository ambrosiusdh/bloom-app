-- Prevent writes between the preflight and the type changes in this Flyway transaction.
LOCK TABLE items, sales, sale_items, goods_receipts, goods_receipt_items,
    supplier_payments, expenses, cash_sessions, cash_movements IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE
    field RECORD;
    affected_rows BIGINT;
    diagnostics TEXT[] := ARRAY[]::TEXT[];
BEGIN
    FOR field IN
        SELECT * FROM (VALUES
            ('items', 'price'),
            ('sales', 'subtotal_amount'),
            ('sales', 'discount_amount'),
            ('sales', 'total_amount'),
            ('sales', 'paid_amount'),
            ('sales', 'change_amount'),
            ('sale_items', 'unit_price'),
            ('sale_items', 'subtotal'),
            ('goods_receipts', 'total_amount'),
            ('goods_receipt_items', 'purchase_price'),
            ('goods_receipt_items', 'line_total'),
            ('supplier_payments', 'amount'),
            ('expenses', 'amount'),
            ('cash_sessions', 'opening_cash'),
            ('cash_sessions', 'expected_closing_cash'),
            ('cash_sessions', 'actual_closing_cash'),
            ('cash_sessions', 'difference'),
            ('cash_movements', 'amount')
        ) AS columns(table_name, column_name)
    LOOP
        EXECUTE format(
            'SELECT COUNT(*) FROM %1$I WHERE %2$I <> trunc(%2$I) OR %2$I = ''NaN''::numeric',
            field.table_name, field.column_name
        ) INTO affected_rows;
        IF affected_rows > 0 THEN
            diagnostics := array_append(diagnostics, format('%I.%I (%s rows)',
                field.table_name, field.column_name, affected_rows));
        END IF;
    END LOOP;

    IF cardinality(diagnostics) > 0 THEN
        RAISE EXCEPTION 'Whole-rupiah migration blocked by fractional or non-finite monetary values'
            USING DETAIL = array_to_string(diagnostics, ', ');
    END IF;
END;
$$;

ALTER TABLE items ALTER COLUMN price TYPE NUMERIC(15,0);

ALTER TABLE sales
    ALTER COLUMN subtotal_amount TYPE NUMERIC(15,0),
    ALTER COLUMN discount_amount TYPE NUMERIC(15,0),
    ALTER COLUMN total_amount TYPE NUMERIC(15,0),
    ALTER COLUMN paid_amount TYPE NUMERIC(15,0),
    ALTER COLUMN change_amount TYPE NUMERIC(15,0);

ALTER TABLE sale_items DROP CONSTRAINT chk_sale_items_money;
ALTER TABLE sale_items
    ALTER COLUMN unit_price TYPE NUMERIC(15,0),
    ALTER COLUMN subtotal TYPE NUMERIC(15,0),
    ADD CONSTRAINT chk_sale_items_money CHECK (
        unit_price >= 0 AND subtotal >= 0 AND subtotal = ROUND(quantity * unit_price, 0)
    );

ALTER TABLE goods_receipts ALTER COLUMN total_amount TYPE NUMERIC(15,0);

ALTER TABLE goods_receipt_items DROP CONSTRAINT chk_goods_receipt_items_line_total_calculation;
ALTER TABLE goods_receipt_items
    ALTER COLUMN purchase_price TYPE NUMERIC(15,0),
    ALTER COLUMN line_total TYPE NUMERIC(15,0),
    ADD CONSTRAINT chk_goods_receipt_items_line_total_calculation
        CHECK (line_total = ROUND(quantity * purchase_price, 0));

ALTER TABLE supplier_payments ALTER COLUMN amount TYPE NUMERIC(15,0);
ALTER TABLE expenses ALTER COLUMN amount TYPE NUMERIC(15,0);

ALTER TABLE cash_sessions
    ALTER COLUMN opening_cash TYPE NUMERIC(15,0),
    ALTER COLUMN expected_closing_cash TYPE NUMERIC(15,0),
    ALTER COLUMN actual_closing_cash TYPE NUMERIC(15,0),
    ALTER COLUMN difference TYPE NUMERIC(15,0);

ALTER TABLE cash_movements ALTER COLUMN amount TYPE NUMERIC(15,0);

COMMENT ON COLUMN goods_receipt_items.line_total IS
    'Whole rupiah calculated with ROUND(quantity * purchase_price, 0)';
COMMENT ON COLUMN expenses.amount IS
    'Unexpected cash paid from the store drawer in positive whole rupiah';
