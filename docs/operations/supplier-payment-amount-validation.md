# Supplier payment amount validation and frontend field errors

## Finding and scope

`CreateSupplierPaymentRequest.amount` requires a non-null, strictly positive whole-rupiah amount.
The service layer independently calls `CashMoneyUtil.requirePositive`, and the payment service compares the exact
amount against authoritative outstanding under the receipt lock. Combined creation already joins
receipt, payment, stock, and drawer work in one transaction.

The targeted change is error association. DTO validation already listed the amount field, but
malformed amount deserialization and overpayment responses did not reliably identify it. They now
carry additive `field` and `validationCode` metadata. Service amount failures are marked with typed
exceptions and reuse the same whole-rupiah validation at the service boundary.
Overpayment remains a supplier-payment conflict and includes the authoritative `maximumAmount`.
Existing HTTP statuses, numeric `code` fields, `errorType` names, and message shapes are preserved.

The browser defect that converts entered `-1` to positive `1` must be fixed in the frontend.
Received positive `1` is a valid partial payment. The backend cannot infer its prior input history
and deliberately does not reject it.

## Amount contract

When `initialPayment` is supplied to `POST /api/goods-receipts`, its `amount` is required. Omit
the whole payment object for unpaid creation; do not use zero to represent no payment.

- The amount must be strictly greater than zero.
- It must fit `NUMERIC(15,0)`. Amounts such as `12500.00` are accepted and normalized to `12500`.
- Values with nonzero fractional digits, such as `12500.01`, are rejected. Validation preserves
  the sign and rejects negative values.
- Valid JSON decimal numbers and numeric decimal strings are deserialized as `BigDecimal`.
  Null, nonnumeric strings, comma-formatted strings, booleans, and objects cannot be used as amounts.
- The amount cannot exceed the authoritative outstanding. For an initial payment this is the
  server-calculated receipt total. For subsequent payments it subtracts valid recorded payments.
- These rules apply to CASH, QRIS, and BANK_TRANSFER and to both canonical and legacy payment routes.
- CASH still requires an open session and a valid effective payment time and records a drawer
  outflow. Noncash still requires no session and has no drawer effect. No real payment service is called.

## Exact error contract

All responses below have `success: false`. The new metadata is **additive**. `validationCode`
is a distinct machine-readable property; it does not replace the existing numeric `code`.

| Entry point | Amount field path |
| --- | --- |
| `POST /api/goods-receipts` | `initialPayment.amount` |
| `POST /api/goods-receipts/payments?code=<encoded reference>` | `amount` |
| Legacy `POST /api/goods-receipts/{path-safe-code}/payments` | `amount` |

| Rejection | HTTP | `validationCode` | Existing response shape |
| --- | --- | --- | --- |
| Null, negative, zero, fractional value, or numeric overflow | 400 | `supplier_payment_amount_invalid` | `errorType: ValidationFailed`; `message` is a list of field/message pairs |
| Malformed amount identifiable from its JSON property path | 400 | `supplier_payment_amount_invalid` | `code: 400`, `errorType: HttpMessageNotReadableException`; string `message` |
| Service-layer invalid amount | 400 | `supplier_payment_amount_invalid` | `code: 400`, `errorType: IllegalArgumentException`; string `message` |
| Exceeds authoritative outstanding | 409 | `supplier_payment_amount_exceeds_outstanding` | `code: 409`, `errorType: SupplierPaymentConflictException`; string `message`, numeric whole-rupiah `maximumAmount` |

For example, a negative initial payment rejected by bean validation returns:

```json
{
  "success": false,
  "errorType": "ValidationFailed",
  "field": "initialPayment.amount",
  "validationCode": "supplier_payment_amount_invalid",
  "message": [
    {"field": "initialPayment.amount", "message": "Payment amount must be positive"}
  ]
}
```

A malformed initial amount string returns:

```json
{
  "success": false,
  "code": 400,
  "errorType": "HttpMessageNotReadableException",
  "field": "initialPayment.amount",
  "validationCode": "supplier_payment_amount_invalid",
  "message": "Payment amount must be a valid decimal number"
}
```

An initial payment above a receipt total of 100 returns:

```json
{
  "success": false,
  "code": 409,
  "errorType": "SupplierPaymentConflictException",
  "field": "initialPayment.amount",
  "validationCode": "supplier_payment_amount_exceeds_outstanding",
  "maximumAmount": 100,
  "message": "Supplier payment exceeds receipt outstanding amount of 100"
}
```

Standalone routes use the same metadata with `field: amount`. Message text can vary by failed
constraint; route field errors using `field`/`validationCode`, retaining the existing message-list
handling for DTO validation. Multiple DTO violations remain in that list.

Generic malformed JSON that has no identifiable property path, unsupported methods, and failures
of other fields are **not** labelled as amount failures. Their existing generic validation/error
responses remain applicable. CASH session errors are also distinct from amount errors.

## Frontend handoff

Reject negative user input before any formatting or sanitization that can discard its sign. Do
not call an absolute-value conversion or strip `-` and then validate the resulting positive number.
The review value and submitted value must preserve the validated exact amount. The backend only
validates what it receives; a valid positive `1` cannot reveal an earlier entered `-1`.

Use `field` to attach backend amount errors to the initial or standalone amount input. Use
`validationCode` for machine-readable classification. Keep numeric HTTP-style `code`, legacy
`errorType`, and message-list support. Show `maximumAmount` on overpayment without silently changing
the payment. Do not reinterpret an amount error as a CASH-session error.

A definite combined amount rejection rolls back business facts. A timeout or otherwise unknown
submission outcome is different: retain the original key/body and use the existing read-only
`GET /api/goods-receipts/submission` with its `Idempotency-Key` header. Do not repost the receipt to
resolve an ambiguous response. The [receipt creation contract](round4-receipt-creation-contract.md)
continues to define submission and lookup semantics.

## Verification before Flyway V24

Verified on 2026-11-19 with fresh temporary PostgreSQL 15 databases and the existing Maven tooling.
The HTTP integration checks use standalone MockMvc controllers with real transactional services,
repositories, and PostgreSQL. They do not call a live application's HTTP server or a payment provider.

**134 relevant tests passed:**

| Suite | Passed |
| --- | ---: |
| SupplierPaymentAmountValidatorTest | 13 |
| SupplierPaymentAmountErrorContractTest | 3 |
| GoodsReceiptControllerTest | 18 |
| SupplierPaymentControllerTest | 4 |
| SupplierPaymentPostgreSqlIntegrationTest | 74 |
| GoodsReceiptPostgreSqlIntegrationTest | 20 |
| SupplierReceiptLifecycleSecurityTest | 2 |

The new integration matrix covers each supported method and all three creation/payment entry
points. Rejected values include `-1`, zero, null, a nonnumeric string, a comma-formatted string,
a boolean, an object, fifth-decimal precision, fifth trailing-zero precision, numeric overflow,
and overpayment. Valid cases are 0.0001, positive 1, 25.1234, and full payment of 100.0000.

For rejected combined requests, the tests compare persisted receipt, receipt-line, payment,
stock-movement, and cash-movement counts before/after; verify both stock locations remain unchanged;
and verify supplier payable and expected drawer cash remain unchanged. Standalone rejections leave
their original posted receipt and outstanding intact. Valid cases verify exact persisted decimal
amounts, paid/outstanding values, status, and drawer reconciliation. Existing CASH session/time,
noncash, concurrency, cancellation, receipt, and access checks remain passing.

These are backend guarantees for the tested submitted payloads. This work does not prove that
the browser's sign-conversion defect is fixed, that a running deployment contains these source
changes, or that every possible malformed JSON document can be assigned to a specific field.

No migration, backfill, database reset, live financial mutation, service restart, or real payment
call was performed. The running database, protected receipt `GR/XI-2026/0001`, and cash session
`#18` were not accessed or used as fixtures. Only the disposable test cluster was started/stopped.
