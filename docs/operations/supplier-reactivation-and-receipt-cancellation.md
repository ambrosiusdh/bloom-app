# Supplier reactivation and unpaid goods receipt cancellation

## Agreed API contract

The backend and frontend agent agreed on these routes, payloads, responses, and errors before
implementation. Both actions use the existing policy requiring a valid authenticated Bloom session.

| Action | Request | Success |
| --- | --- | --- |
| Reactivate existing supplier | `PATCH /api/suppliers/{code}/activation`, `{"active":true}` | 200, existing `SupplierResponse` with `active: true` |
| Cancel unpaid receipt | `POST /api/goods-receipts/cancel?code=<encoded reference>`, `{"reason":"Duplicate entry"}` | 200, `GoodsReceiptResponse` with `status: CANCELLED` and audit metadata |

Supplier code normalization, reservation, contact details, ID, and history are preserved. Active
search remains the default; `active=false` finds suppliers that can be reactivated. Reactivation
makes the existing supplier selectable for new receipts.

`canCancel` is authoritative for receipt lifecycle eligibility: the receipt is `POSTED` and has no
recorded payments, including voided payments. It does not promise that stock is still sufficient;
the command checks that under item locks. The reason must be nonblank and is trimmed. There is no
new reason-length limit or cancellation idempotency header. The legacy path cancellation route
remains available for path-safe references. Use query parameters for generated codes containing `/`.

Cancellation errors use the existing error envelope:

| HTTP | `code` | Meaning |
| --- | --- | --- |
| 400 | Existing validation response | Missing/invalid code or missing/blank reason |
| 404 | `goods_receipt_not_found` | Receipt not found |
| 409 | `goods_receipt_has_payments` | At least one payment has been recorded |
| 409 | `goods_receipt_insufficient_stock` | An original stock location cannot cover its reversal |

Supplier reactivation retains `supplier_not_found` for missing suppliers. Existing anonymous
requests return 401. No new role model is introduced.

## Transaction and audit behavior

Cancellation preserves the original receipt ID, code, lines, unit-price snapshots, and totals.
It records `cancellationReason`, `cancelledBy`, and `cancelledAt`, and returns `canCancel: false`.
Outstanding payables become zero while the derived `paymentStatus` remains `UNPAID`.

Payment creation and cancellation lock the same receipt row before evaluating current state.
Payment creation checks existence without hydrating a receipt before its lock, avoiding stale
state after a concurrent cancellation. Cancellation then locks items in ID order and reverses the
original decimal quantities at their original locations through `StockMovementService`. Repeated
lines for an item/location are summed exactly. Linked movements retain the receipt ID/reference
with source type `GOODS_RECEIPT_CANCELLATION`. Any shortage rolls back every reversal and leaves
the receipt and payable posted. A repeated cancellation returns the original audit metadata and
creates no additional movement.

## Validation

Verified on 2026-11-18 with the repository's Maven, MockMvc, and PostgreSQL integration tooling.
Tests ran against a temporary PostgreSQL 15 cluster with separate receipt, payment, and migration
databases. No application or QA database was used.

| Suite | Passed |
| --- | ---: |
| `GoodsReceiptFilterValidationTest` | 3 |
| `StockMovementServiceImplTest` | 15 |
| `SupplierServiceImplTest` | 9 |
| `GoodsReceiptControllerTest` | 11 |
| `SupplierControllerTest` | 7 |
| `SupplierPaymentControllerTest` | 4 |
| `GoodsReceiptPostgreSqlIntegrationTest` | 11 |
| `SupplierPaymentPostgreSqlIntegrationTest` | 17 |
| `PostgreSqlMigrationAndContextTest` | 18 |
| `SupplierReceiptLifecycleSecurityTest` | 2 |
| Total | 97 |

Coverage includes reactivation with the same ID, reserved inactive code, preserved contact details
and receipt history, active search and new receipt selection, eligible cancellation, paid/voided
payment rejection, full rollback on insufficient stock, retries, exact fractional quantities across
STORE and WAREHOUSE, slash-containing references, and both payment/cancellation lock orders.

For a disposable external test database, the existing integration suites accept:

```powershell
mvn -B -o -pl bloom-app-boot -am `
  '-Dtest=GoodsReceiptPostgreSqlIntegrationTest,SupplierReceiptLifecycleSecurityTest' `
  '-Dsurefire.failIfNoSpecifiedTests=false' `
  '-Dbloom.test.database.url=jdbc:postgresql://127.0.0.1:55491/bloom_receipt_test' test
```

Otherwise the suites use their existing Testcontainers PostgreSQL setup. Use separate disposable
databases for the payment and migration suites, as their fixtures expect a fresh migration state.

## Rollout

Deploy the backend with Flyway **V23** before the frontend. V23 replaces the existing cancellation
guard function so even voided payment history blocks a future cancellation. It does not rewrite
historical records, change prior migration checksums, or require a backfill. Existing cancelled
records remain readable and their cancellation retries remain idempotent.

The frontend relies on the additive `canCancel` response field and the canonical query route.
Supplier reactivation uses the existing activation endpoint and needs no supplier schema migration.

Optional product expansion was excluded from the original cancellation change. The later
[Round 4 receipt creation contract](round4-receipt-creation-contract.md) adds custom codes and the
initial-payment response/handoff. Generation remains the default. Initial payment behavior remains atomic with receipt posting and
reuses the payment ledger rules: payment failure rolls back receipt/stock/payment, overpayment is
rejected, CASH requires an open session and affects its drawer, and BANK_TRANSFER/QRIS have no
drawer effect. The existing payment regression suite verifies these behaviors.

The protected Round 6 records were not accessed or changed: `GR/XI-2026/0001`, supplier
`QA1117-G4-BUY`, and receipt items `QA1117-G4-W/F`.
