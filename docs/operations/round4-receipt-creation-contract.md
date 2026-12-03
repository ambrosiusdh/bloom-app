# Round 4 receipt creation: initial payment and custom code

## Submission contract

`POST /api/goods-receipts` remains one authenticated, atomic operation. It posts the receipt,
stock movements, and optional initial supplier payment in the same transaction. Payment failure
rolls back the receipt, its stock effects, supplier payable, payment audit record, and drawer
effects. There is no partial-success response. The existing document counter uses a separate
transaction, so a failed submission can leave a gap in automatic numbering.

Required header: `Idempotency-Key`, nonblank and at most 100 characters. Generate it once per
logical submission and retain the exact submitted body until the outcome is resolved.

```http
POST /api/goods-receipts
Content-Type: application/json
Idempotency-Key: <one stable client-generated key>
```

```json
{
  "code": "Vendor/2026/001",
  "supplierCode": "SUP-001",
  "receivedDate": "2026-11-18T03:00:00Z",
  "description": "Fabric delivery",
  "items": [
    {
      "itemSku": "FABRIC-001",
      "quantity": "1.2500",
      "purchasePrice": 10,
      "stockLocation": "STORE"
    }
  ],
  "initialPayment": {
    "amount": "4.1234",
    "paymentMethod": "BANK_TRANSFER",
    "paidAt": "2026-11-18T04:00:00Z",
    "reference": "BANK-REFERENCE",
    "note": "Recorded manually"
  }
}
```

Omit `code` or send null to generate it. Omit `initialPayment` or send null to create an unpaid
receipt. Do not send a zero-valued payment to represent no payment. Both options work independently.
JSON decimal numbers and decimal strings bind to the existing `BigDecimal` DTO fields. Continue
using the frontend's existing decimal helpers; server financial totals are authoritative.

The response is HTTP 201 and the existing `ApiResponse<GoodsReceiptResponse>`. Relevant `data`:

```json
{
  "id": 42,
  "code": "Vendor/2026/001",
  "status": "POSTED",
  "totalAmount": 12.5000,
  "paidAmount": 4.1234,
  "outstandingAmount": 8.3766,
  "paymentStatus": "PARTIALLY_PAID",
  "canCancel": false,
  "initialPayment": {
    "id": 83,
    "receiptId": 42,
    "receiptCode": "Vendor/2026/001",
    "amount": 4.1234,
    "paymentMethod": "BANK_TRANSFER",
    "paidAt": "2026-11-18T04:00:00Z",
    "paymentReference": "SUPPLIER-PAYMENT-83",
    "reference": "BANK-REFERENCE",
    "actor": "cashier",
    "cashSessionId": null,
    "voided": false
  }
}
```

The embedded payment is the existing `SupplierPaymentResponse` with its normal audit fields.
`paymentReference` is a new stable server reference derived from its persisted payment ID, using
the same format as the drawer ledger. `reference` remains the optional user-entered external
reference. Both are returned by the subsequent payment-history API too. Embedded `initialPayment`
is expanded for create, create replay, and submission lookup; detail/list clients use the existing payment-history
endpoint. Without an initial payment, create returns `initialPayment: null`, `paidAmount: 0`,
`paymentStatus: UNPAID`, and outstanding equal to total. A full initial payment returns `PAID` and
zero outstanding. It does not change the receipt's `POSTED` status.

## Existing supplier-payment rules

- Supported recorded methods are exactly `CASH`, `QRIS`, and `BANK_TRANSFER`. No payment provider
  or bank/QR service is called.
- The amount must be positive, fit `NUMERIC(15,0)`, and be at most the server-calculated receipt
  total. Values such as `12500.00` are accepted as whole rupiah. A nonzero fraction is rejected.
- `paidAt` is required and must not be in the future. `reference` and `note` are optional, each
  at most 255 supplied characters; their existing trimming and blank-to-null rules apply.
- CASH requires an open cash session. Its effective payment time must not predate that session.
  It records the existing supplier-payment drawer outflow and reduces expected drawer cash.
- QRIS and BANK_TRANSFER do not require a cash session and have no physical drawer effect.
- The payment retains its actor and audit timestamps, and follows existing payment history and
  void rules. A receipt with any recorded payment history cannot use unpaid receipt cancellation.

## Persisted retry protection and ambiguous outcomes

Receipt creation already persists `create_idempotency_key` and a canonical request hash. Initial
payments use the existing deterministic `RECEIPT-INITIAL:<SHA-256 of receipt key>` payment key,
which is persisted with the payment. Creation and payment advisory locks serialize concurrent
replays. The custom code is now part of the request hash when supplied. The old hash protocol is
unchanged when code is omitted/null, preserving replay of pre-feature automatic-code submissions.

On timeout, lost connection, or an otherwise unknown response:

1. Keep the submitted body and its original Idempotency-Key, including the original `paidAt`.
2. Show that the outcome is unknown. Disable accidental duplicate submissions.
3. Resolve with `GET /api/goods-receipts/submission` and the original `Idempotency-Key` header.
   This is a read-only lookup; it never creates a receipt or payment. Do not repost the receipt,
   invent a new key, regenerate `paidAt`, or issue a separate initial payment after an unknown result.
4. A 200 response contains the committed receipt, current financial state, and recorded initial
   payment identity. It may show a subsequently cancelled receipt or voided payment.
5. A 404 with `code: goods_receipt_submission_not_found` means no committed receipt is visible
   for that key. It is **not** proof the original request failed: that request may not yet have
   acquired its submission lock. Keep the outcome unresolved, retain the key/body, and repeat
   the read-only check or obtain a definite outcome before allowing a new logical submission.

The lookup waits behind creation if creation already holds the same transaction advisory lock.
There is no persisted failed/pending-submission ledger, so absence cannot distinguish a request
that was never accepted from one still in transit. The frontend must not automatically repost to
resolve that case. Server-side idempotent POST replay remains protected by the persisted key/hash
and is regression-tested; the frontend recovery workflow uses the read-only endpoint.

Reusing the key for a different code, payment, or receipt payload returns 409 with
`errorType: GoodsReceiptIdempotencyConflictException`. A definite validation/business rejection
has rolled back business facts; corrected data may be submitted as a new logical submission only
after that definite outcome. Never infer rollback from a transport failure or generic 5xx.

## Custom-code normalization and uniqueness

- The request field is `code`, not `reference` or `receiptCode`.
- Null/omitted means automatic generation. An explicitly empty or blank string is invalid.
- Supplied input must be at most 100 Java UTF-16 code units, including surrounding whitespace.
  Leading/trailing whitespace recognized by Java `String.strip()` is removed. Internal whitespace,
  Unicode space characters, and ISO control characters are rejected.
- Case is preserved. Equality and uniqueness are exact and case-sensitive; `Vendor/A` and
  `vendor/A` are distinct. `/` and other non-whitespace printable characters are allowed.
- The existing database unique constraint reserves the code across every receipt status. Cancelling
  never frees a code. Code-specific transaction advisory locks also protect concurrent API requests.
- Automatic allocation skips codes already reserved by custom receipts, including cancelled ones.
  Historical codes are not normalized or rewritten.

## Lookup, history, payable and movement links

Always use the canonical code returned by the server. Encode the complete code as a query value,
once, with `URLSearchParams` or an equivalent query builder. For example:

```javascript
const query = new URLSearchParams({ code: receipt.code }).toString();
const detailUrl = `/api/goods-receipts/details?${query}`;
```

Do not put codes containing `/` in the legacy API path routes, and do not pre-encode a value
before passing it to `URLSearchParams`. This also preserves `+`, `%`, `?`, and `#` correctly.

| Read/command | Contract |
| --- | --- |
| Exact detail / payable receipt | `GET /api/goods-receipts/details?code=<encoded code>` |
| Resolve a lost create response | `GET /api/goods-receipts/submission`, original `Idempotency-Key` header |
| Exact receipt history / payable drill-down | `GET /api/goods-receipts?exactCode=<encoded code>`; composes with supplier/date/page filters |
| Supplier payable | Existing `GET /api/suppliers/{supplierCode}/outstanding-balance`, derived from the same posted receipt |
| Payment history | `GET /api/goods-receipts/payments?code=<encoded code>` |
| Additional payment | Existing `POST /api/goods-receipts/payments?code=<encoded code>` with its own Idempotency-Key and payment body |
| Cancellation | `POST /api/goods-receipts/cancel?code=<encoded code>`, `{"reason":"Duplicate entry"}` |
| Stock ledger | Existing `GET /api/stock-movements?reference=<encoded code>` retains literal contains search; each returned `referenceNo` carries the complete code for the exact detail link |

`exactCode` is a new optional exact, case-sensitive history filter. It follows the custom-code
length/whitespace validation above; omit it for no exact filter. The old `code` history filter
retains its existing contains-search behavior. Movement source IDs and full reference strings
are preserved for original and reversal movements.

## Errors and frontend behavior

The later [supplier-payment amount validation contract](supplier-payment-amount-validation.md)
adds `field`, `validationCode`, and overpayment `maximumAmount` metadata while preserving the
statuses and legacy message/error types below. It also documents the frontend sign-conversion
defect and the distinction between received values and the user's earlier input.

| HTTP | Existing envelope fields | Frontend action |
| --- | --- | --- |
| 400 | `code: goods_receipt_code_invalid`, actionable string `message` | Correct blank/whitespace code or omit it |
| 400 | `errorType: ValidationFailed`, `message` array of field/message pairs | Show nested payment or length validation on the relevant input |
| 400 | `errorType: HttpMessageNotReadableException` | Unsupported method or malformed JSON; correct input |
| 400 | `errorType: IllegalArgumentException`, numeric `code: 400` | Show existing service validation message |
| 409 | `code: goods_receipt_code_already_exists` | Choose another code or use automatic generation; cancelled codes remain reserved |
| 409 | `errorType: SupplierPaymentConflictException`, numeric `code: 409` | Overpayment; reconcile against authoritative total |
| 409 | `errorType: CashSessionConflictException`, numeric `code: 409` | Open-session / payment-time requirement not met |
| 409 | `errorType: GoodsReceiptIdempotencyConflictException`, numeric `code: 409` | Key/payload mismatch; do not silently retry with a new key |
| 404 | `code: goods_receipt_submission_not_found` | No committed result visible; keep original outcome unresolved and do not repost |

Successful responses always use the existing envelope's `data`. Existing auth, supplier/item
errors and cancellation errors remain unchanged. Preserve both numeric legacy error codes and
new string business codes in frontend normalization.

## Frontend handoff

Add an optional custom code input with an automatic-generation hint. Omit the field when that
input is unused. Add optional initial-payment inputs using existing supplier-payment decimal,
method, reference, and effective-time conventions. Keep unpaid creation intact. Display that
the single submission records the receipt and optional payment together, then show the returned
total, paid, outstanding, payment status, and payment reference. Retain the exact submission body
and key through unknown outcomes and resolve them with the read-only submission lookup. Do not
repost the receipt or issue a second initial-payment request after create.

Use `exactCode` for receipt/payable drill-downs, query-encoded `code` for the other APIs, and the
existing receipt detail link from movement references. Keep cancellation reason/audit UI and
`canCancel` handling unchanged. Do not add repeated-cancellation UI controls for the regression.

Frontend controls are a separate handoff; this backend change does not modify the UI checkout.
Enable them only with the updated backend after an authorized rollout. The current running
services have not been rebuilt, restarted, or redeployed as part of this implementation.

## Validation and rollout

All checks used new temporary PostgreSQL databases, not the running application's database.
The relevant regression set passed **98 tests**:

| Suite | Passed |
| --- | ---: |
| GoodsReceiptFilterValidationTest | 4 |
| GoodsReceiptSpecificationTest | 3 |
| GoodsReceiptControllerTest | 18 |
| SupplierPaymentControllerTest | 4 |
| GoodsReceiptPostgreSqlIntegrationTest | 20 |
| SupplierPaymentPostgreSqlIntegrationTest | 29 |
| PostgreSqlMigrationAndContextTest | 18 |
| SupplierReceiptLifecycleSecurityTest | 2 |

Coverage includes unpaid automatic creation; nested payment validation; all three initial methods;
partial/full payment; decimal precision/range; failed-payment rollback; cash session timing and
drawer effects; noncash with no drawer; concurrent same-key initial-payment replay; concurrent
custom-code collisions; reserved generated-code collisions; case-sensitive and URL-special code
round trips; cancelled code reservation; a golden pre-feature request hash; repeated cancellation
with no additional reversal, stock effect, or payable change; read-only submission resolution;
and existing migration/security gates.

No new migration, backfill, or data normalization is required by this change. The existing code
column length, unique constraint, idempotency columns, and supplier payment ledger are reused.
The prior cancellation change's V23 remains required if deploying that pending change together.
No historical receipt, payment, stock, or cash data is rewritten.

The protected `GR/XI-2026/0001` remains untouched (expected POSTED, unpaid, total/outstanding
11851.7156), as do supplier `QA1117-G4-BUY` and items `QA1117-G4-W` / `QA1117-G4-F`. They were not
used as test fixtures or queried for live QA. No application database reset or migration was run.

Unsupported: real payment processing, supplier credit/overpayment, payment allocation across
multiple receipts, custom-code editing after posting, initial-payment expansion in receipt
detail/list responses (use payment history), a new exact-only stock movement filter, and automatic
resolution of a missing submission lookup without a definite original outcome.
