# Bloom POS Release 1 Domain Contract

**Status:** Approved Release 1 decisions, with implementation recommendations and unresolved decisions called out separately  
**Scope:** Bloom POS backend and its existing React web client  
**Repository reviewed:** the Maven modules `bloom-app-api`, `bloom-app-boot`, `bloom-app-domain`, `bloom-app-persistence`, `bloom-app-service`, `bloom-app-validation`, and `bloom-app-web`

## Purpose

This document is the Release 1 contract for schema ownership, numeric precision, inventory, supplier accounts payable, cash sessions, sales, expenses, and client scope.

The words **must**, **must not**, **only**, and **cannot** in a **Confirmed decision** or **Required consequence** are normative.

- **Confirmed decision** means an approved Release 1 decision.
- **Required consequence** means behavior necessary to make the confirmed decisions internally consistent. It does not introduce a new product feature.
- **Recommendation** means implementation guidance that is not itself an approved product decision.
- **Unresolved** means implementation must not assume an answer without a follow-up decision.

Repository names are used where they already exist: `Item`, `Sale`, `SaleItem`, `GoodsReceipt`, `GoodsReceiptItem`, `Supplier`, `StockMovement`, `StockMovementService`, `CashSession`, `Expense`, `PaymentType`, `StockLocation`, `MovementType`, `MovementSourceType`, and `ExpenseCategory`.

## Confirmed Release 1 decision register

| ID | Confirmed decision |
|---|---|
| R1-01 | PostgreSQL schema is managed exclusively by Flyway. |
| R1-02 | After schema alignment, Hibernate uses `ddl-auto=validate`. Hibernate must never generate DDL. |
| R1-03 | Money and inventory quantities use Java `BigDecimal`. PostgreSQL stores whole rupiah as `NUMERIC(15,0)` and inventory quantities as `NUMERIC(19,4)`. |
| R1-04 | Quantity input may have at most four decimal places and must not be silently rounded. |
| R1-05 | Sale and goods receipt line amounts round to whole rupiah using `RoundingMode.HALF_UP`. |
| R1-06 | `Item` has `baseUnitOfMeasure`, `fractionalQuantityAllowed`, `stockStore`, and `stockWarehouse`. |
| R1-07 | Package conversion, including ROLL-to-METER conversion, is outside Release 1. |
| R1-08 | An item's `baseUnitOfMeasure` and `fractionalQuantityAllowed` cannot change after that item has any stock movement. |
| R1-09 | Every stock mutation goes through `StockMovementService`. |
| R1-10 | Opening inventory creates `OPENING_BALANCE` stock movements. |
| R1-11 | Stock cannot become negative. |
| R1-12 | `StockLocation` contains only `STORE` and `WAREHOUSE` in Release 1. |
| R1-13 | Supplier debt is accounts payable only. It is not customer credit or accounts receivable. |
| R1-14 | Supplier payments support only `CASH`, `BANK_TRANSFER`, and `QRIS`. |
| R1-15 | Only `CASH` supplier payments affect physical drawer cash. |
| R1-16 | At most one `CashSession` may be globally `OPEN`. |
| R1-17 | Every cashier `Sale`, including a non-cash sale, belongs to the globally open `CashSession`. |
| R1-18 | `CASH` sales increase drawer cash; `QRIS` sales do not affect drawer cash. |
| R1-19 | An unexpected `Expense` uses store drawer money and therefore requires an open `CashSession`. |
| R1-20 | A `CLOSED` cash session rejects new cash expenses and every other new operation that would change that session's drawer cash. |
| R1-21 | Expense mistakes are voided or reversed and retained for audit; they are never deleted. |
| R1-22 | Release 1 targets the existing React web app. React Native is future scope. |
| R1-23 | Every successfully committed Release 1 sale is `COMPLETED` and `PAID`; customer credit, unpaid sales, and partially paid sales are unsupported. |
| R1-24 | Sale void, cancellation, refund, and item-return mutations are outside Release 1. The sale read model reports `correctionStatus: NONE`. |

## Authenticated account identity contract

`GET /api/auth/current` returns the authenticated account identity used to own durable frontend
transaction recovery. Its `data` object contains these fields:

| Field | JSON type | Meaning |
|---|---|---|
| `accountId` | string, non-null | Opaque decimal representation of the generated `users.id`. It identifies one account lifecycle and must be compared as an exact string. |
| `username` | string, non-null | Current sign-in name; it is display/sign-in data and is not a recovery owner. |
| `name` | string or `null` | Current display name. |
| `role` | string or `null` | Current account role. |

Example:

```json
{
  "success": true,
  "message": "Success",
  "code": 200,
  "data": {
    "accountId": "41",
    "username": "kasir",
    "name": "Kasir Satu",
    "role": "CASHIER"
  }
}
```

The database-generated ID is stable across profile changes and reauthentication. Generated user IDs
are treated as non-reusable account-lifecycle identifiers: operations must not reset their sequence
or manually reuse a historical ID. Recreating the same username normally generates a different
`accountId`. Login stores the proven identifier in the authenticated HTTP session.

Every authenticated request, except the public authentication, health, and API-documentation paths,
resolves the stored `accountId` by exact database ID before controller authorization/work proceeds.
It refreshes the session's display fields from that exact account and never looks up the stored
username to attach an identifier. `/api/auth/current` returns this request-validated session identity.

An already-existing session without `accountId`, an invalid identifier, or a session whose account
has been deleted is invalidated and receives HTTP 401 with `data: null`; the operator must sign in
again. A deleted account's session therefore cannot become a replacement same-username account's
session. Frontends must quarantine username-only or ownerless persisted financial recovery and must
not migrate it by matching `username`.

Rollout is intentionally fail-closed. Deploy the account-ID-aware backend to all nodes before
enabling frontend recovery ownership based on `accountId`. Sessions created by older nodes do not
contain the required identifier and must sign in again; a mixed-version deployment can therefore
produce safe but visible reauthentication until every backend node is upgraded.

## Schema ownership and runtime validation

### Confirmed decisions

Flyway is the only component allowed to create, alter, or drop PostgreSQL schema objects. Every implementation change to a mapped table, column, constraint, index, or data migration must be represented by an ordered Flyway migration.

Operators deploying the Release 1 cleanup must follow
[`docs/operations/v21-release-1-contract-cleanup.md`](../operations/v21-release-1-contract-cleanup.md)
before applying V21.

Once the schema and mappings are aligned, all environments must use:

```properties
spring.jpa.hibernate.ddl-auto=validate
```

Hibernate schema-generation modes such as `create`, `create-drop`, and `update` are prohibited. `ddl-auto=none` is not the Release 1 target because it does not detect mapping drift.

### Required consequence

Deployment must run Flyway migrations before Hibernate validation. A validation failure is a deployment failure; it must not be worked around by allowing Hibernate to modify the schema.

## Numeric contract

### Storage and Java types

Java uses `BigDecimal` for money and inventory quantities. PostgreSQL stores catalog and unit prices,
line amounts, document amounts, payments, expenses, cash movements, and cash session amounts as
`NUMERIC(15,0)`. It stores inventory quantities and stock balances as `NUMERIC(19,4)`.

Money is denominated in IDR. The API accepts whole values such as `12500` and `12500.00` and
rejects nonzero fractions such as `12500.01`. A stored monetary field has an absolute maximum of
`999999999999999` rupiah. Document and drawer amounts follow their existing sign rules. Report
aggregates can exceed the limit for one field. Monetary JSON fields remain numeric.

Flyway V24 checks existing monetary columns before converting them. If a column has fractional or
non-finite amounts, the migration fails and reports the affected columns and row counts. Resolve
the reported rows before rerunning Flyway, preserving the relationship between ledger entries and
balances. The migration converts values such as `12500.0000` exactly.

### Quantity validation

Quantity input must be validated before calculation or persistence:

1. It must be present where the operation requires a quantity.
2. It must be positive for a new movement request. Direction is represented by the operation or existing `MovementType`, not by accepting an arbitrary negative input.
3. Its input scale must be no greater than four. Even an additional trailing zero is a fifth decimal place and is rejected.
4. When `Item.fractionalQuantityAllowed` is `false`, the normalized quantity must be a whole number.
5. When `Item.fractionalQuantityAllowed` is `true`, a fractional quantity is permitted, but still at no more than four decimal places.
6. A value with more than four significant decimal places must be rejected. Calling `setScale(4, ...)` to make such a quantity fit is prohibited.

Examples:

| Input | Fractional allowed | Result |
|---|---:|---|
| `2`, `2.0`, or `2.0000` | false | Accept |
| `2.5000` | false | Reject |
| `2.5000` | true | Accept |
| `2.50000` | true | Reject; the input has five decimal places |
| `2.50001` | true | Reject; never silently round |

### Money calculation boundaries

Multiply the quantity by its unit price at full precision, then round to scale zero using `HALF_UP`
once per persisted sale or goods receipt line. Sales first combine request lines for the same item
and stock location. Two persisted lines of `0.5 × 10005` each round to `5003` and sum to `10006`.
Each goods receipt line and each final document total must be positive. A sale line may be zero.

Document totals sum the rounded lines and subtract the entered discount where applicable. Cash
change, supplier balances, expected drawer cash, and cash differences use exact arithmetic on these
whole amounts. Excel currency cells are numeric and display zero decimal places.

The web client should validate whole rupiah in catalog price editing, checkout discounts and
tendered amounts, goods receipt unit prices and initial payments, standalone supplier payments,
drawer expenses, and opening and closing cash forms. Checkout estimates should aggregate by item
and stock location before rounding each line. Goods receipt estimates should round each submitted
line. Use the server's recorded amounts for confirmations and reconciliation.

## Item and stock contract

### Item fields

`Item` has the following inventory fields:

| Field | Meaning |
|---|---|
| `baseUnitOfMeasure` | The one unit in which Release 1 stores, moves, sells, and receives this item's quantity. |
| `fractionalQuantityAllowed` | Whether this item accepts a non-whole quantity in its base UOM. It does not enable unit conversion. |
| `stockStore` | Current derived balance at `StockLocation.STORE`. |
| `stockWarehouse` | Current derived balance at `StockLocation.WAREHOUSE`. |

Release 1 does not convert between units. If an item's base UOM is METER, all quantities for that item are expressed directly in METER; a ROLL purchase cannot be converted to METER by Release 1.

The exact allowed UOM vocabulary and its Java/database representation remain unresolved. No conversion ratio, package definition, alternate UOM, or UOM hierarchy is implied by `baseUnitOfMeasure`.

### Item inventory read response

The public item list and detail responses expose the same inventory state: `active`, `baseUnitOfMeasure`, `fractionalQuantityAllowed`, `stockStore`, `stockWarehouse`, `hasStockMovements`, `baseUnitOfMeasureLocked`, and `fractionalQuantityAllowedLocked`.

`hasStockMovements` is true when at least one `StockMovement` exists for the item. Both lock fields are true exactly when `hasStockMovements` is true, because both measurement rules become immutable at the first movement. The separate lock fields are retained so clients consume explicit server policy rather than infer it from balances or assume both policies will always evolve together.

`stockStore` and `stockWarehouse` are independent quantities. Clients must not merge them. The legacy `stockQuantity` response field was temporary compatibility only and was removed in the Release 1 destructive-contract cleanup. Clients must use `stockStore` and `stockWarehouse`; no aggregate inventory response field is authoritative.

### Duplicate SKU response

`POST /api/items` and `PUT /api/items/{sku}` reject a SKU already assigned to
another item with HTTP **409 Conflict** and this JSON error envelope:

```json
{
  "success": false,
  "code": "item_sku_already_exists",
  "errorType": "ItemSkuAlreadyExistsException",
  "message": "Item SKU already exists: EXAMPLE-001",
  "field": "sku",
  "rejectedValue": "EXAMPLE-001"
}
```

Clients identify this condition by the stable `code`, associate it with `field`,
and may use `rejectedValue` in localized feedback. They must not infer a duplicate
SKU from every 409 response or parse the English `message`. A rejected submission
keeps the user on the form with entered values, including opening quantities,
and permits correction and resubmission without automatic retry.

Keeping an item's own SKU, or omitting `sku` from an update, remains valid.
SKU comparison retains the existing exact, case-sensitive database semantics;
inactive items also reserve their SKU. Both flows check availability before
mapping changes. PostgreSQL's existing `items_sku_key` unique constraint remains
the final authority if availability changes concurrently. Only SQLSTATE `23505`
for that named constraint is translated to this conflict; unrelated integrity
failures retain their existing error mapping.

Rejected creates and updates roll back the transaction and leave existing item
data, balances, and stock movements unchanged. Creation flushes the item before
recording any opening-balance movements.

### Stock authority

`StockMovement` is the authoritative stock ledger. `Item.stockStore` and `Item.stockWarehouse` are derived, transactionally maintained balance fields for their respective locations.

For an item and location:

```text
current stock
  = sum(IN movement quantities)
  - sum(OUT movement quantities)
```

An opening quantity is represented by an `IN` movement whose source semantics are `OPENING_BALANCE`. In the repository's current vocabulary, this means retaining `MovementType.IN` and introducing `OPENING_BALANCE` as the movement source value rather than treating it as a third direction.

### Stock invariants

1. All operations that alter stock call `StockMovementService`; controllers, mappers, repositories, item master-data updates, imports, and other services must not write `stockStore` or `stockWarehouse` directly.
2. Item creation with non-zero opening stock must create the item and corresponding `OPENING_BALANCE` movement or movements in one transaction.
3. Each movement addresses exactly one `Item` and one `StockLocation`.
4. Release 1 accepts only `STORE` and `WAREHOUSE`; an unknown or null stock location is rejected.
5. Movement quantity is positive and satisfies the item's fractional-quantity rule. `MovementType.IN` or `MovementType.OUT` supplies the direction.
6. The movement's before balance equals the applicable item-location balance immediately before mutation.
7. The movement's after balance equals before plus an `IN` quantity or before minus an `OUT` quantity.
8. The after balance must be greater than or equal to zero. The movement and balance update fail atomically if it would be negative.
9. The saved movement and the applicable `Item` balance must commit in the same transaction.
10. The two location balances are independent. Availability in `WAREHOUSE` cannot satisfy a `STORE` sale without a separately approved stock transfer operation.
11. After the first `StockMovement` exists for an item, both `baseUnitOfMeasure` and `fractionalQuantityAllowed` are immutable. A request that leaves either value unchanged remains valid.
12. Historical movements are retained. A stock correction is another movement through `StockMovementService`, not an edit to a prior movement or a direct overwrite of an item balance.

### Stock-adjustment API contract

The Release 1 web client posts a stock adjustment with a mandatory, nonblank `reason` and one or more unique item lines. Each line supplies an `itemSku`, `stockLocation` (`STORE` or `WAREHOUSE`), `actionType`, and `changeQuantity` with at most four decimal places. The persisted `reason` is trimmed. The database column is PostgreSQL `TEXT`, so this contract does not invent a DTO length limit.

- `ADD` treats `changeQuantity` as a strictly positive delta and records an `IN` movement.
- `REMOVE` treats `changeQuantity` as a strictly positive delta and records an `OUT` movement. It is rejected when the selected location would become negative.
- `CORRECTION` treats `changeQuantity` as the non-negative absolute target balance. The backend derives an `IN` or `OUT` movement and its positive magnitude from the authoritative before balance. A target equal to the current balance is rejected as a no-op so every successful adjustment line has a persisted movement.

All three actions enforce the authoritative item's `fractionalQuantityAllowed` policy. A stock adjustment, its lines, selected-location balance mutations, and stock movements are one transaction. An optimistic stock conflict returns HTTP 409; any rejected line or persistence failure rolls the entire posting back.

Only `POST /api/stock-adjustments` returns the posting result wrapper. List and detail endpoints continue to return `StockAdjustmentResponse`. Every adjustment line in create, list, and detail responses includes its authoritative `stockLocation`.

```json
{
  "success": true,
  "message": "Success",
  "code": 200,
  "data": {
    "adjustment": {
      "id": 42,
      "stockAdjustmentCode": "SA-000042",
      "reason": "Hasil hitung fisik",
      "createdBy": "admin",
      "createdAt": "2026-08-25T10:00:00Z",
      "items": [
        {
          "id": 81,
          "item": {
            "sku": "KAIN-001",
            "baseUnitOfMeasure": "METER",
            "fractionalQuantityAllowed": true
          },
          "actionType": "REMOVE",
          "stockLocation": "WAREHOUSE",
          "changeQuantity": 0.2500,
          "previousStock": 5.0000,
          "newStock": 4.7500
        }
      ]
    },
    "movements": [
      {
        "id": 151,
        "sourceType": "STOCK_ADJUSTMENT",
        "sourceId": 42,
        "movementType": "OUT",
        "adjustmentActionType": "REMOVE",
        "location": "WAREHOUSE",
        "quantity": 0.2500,
        "qtyBefore": 5.0000,
        "qtyAfter": 4.7500,
        "referenceNo": "SA-000042",
        "createdBy": "admin",
        "createdAt": "2026-08-25T10:00:00Z"
      }
    ]
  }
}
```

The concrete `StockMovementResponse` also retains its existing `item` field. No persisted idempotency key is approved for stock-adjustment POST in Release 1. A client must disable duplicate submission while a request is pending and must not automatically retry after an ambiguous timeout.

## Stock transfer API contract

`POST /api/stock-transfers` accepts a shared `sourceLocation` and `destinationLocation`
(`STORE` or `WAREHOUSE`), an optional `description` (note, maximum 255 characters), and
`lines: [{itemSku, quantity, unitOfMeasure}]`. A single-item transfer uses the same
one-element array as before. Quantities can be JSON decimal numbers or decimal strings.
`Idempotency-Key` remains required and is trimmed, nonblank, and at most 100 characters.

All lines are validated before generating a reference or writing balances, transfers,
lines, or movements. Locations must differ; trimmed SKUs must be distinct and identify
active items; the supplied UOM must equal the item's base UOM. Quantities must be
positive, have at most four decimal places, respect the item's fractional setting,
and fit `NUMERIC(19,4)` (maximum `999999999999999.9999`). Source stock must cover each
line, and resulting destination stock must fit the same numeric range. Item rows are
locked by ascending ID. Every line receives one source OUT and one destination IN
movement, with `sourceType=TRANSFER`, `sourceId=parent.id`, and
`referenceNo=parent.code`. All writes share one transaction, including rollback when
a movement write fails. Combined stock per item is preserved.

The 201 response is the existing `{success,message,code,data}` envelope. `data` contains
`id`, `code` (parent reference), `requestKey`, `sourceLocation`, `destinationLocation`,
`description`, `createdBy`, `createdAt`, `lines`, and the additive `movements` array.
Each line contains `id`, `itemId`, immutable `itemSku`, `itemName`, `unitOfMeasure`,
and `quantity` snapshots. Each movement uses `StockMovementResponse`: `id`, `item`,
`sourceType`, `sourceId`, `movementType`, `adjustmentActionType`, `location`, `quantity`,
`qtyBefore`, `qtyAfter`, `referenceNo`, `createdBy`, and `createdAt`, ordered by ID.
The nested movement `item` is current item metadata; use transfer-line snapshots for
historical display. Created lines are persisted in ascending item-ID order, so clients
must match results by item rather than assume request-array order. Old parents and
single-line transfers remain readable, including
when their items have since been renamed or deactivated. A parent with no associated
ledger rows returns `movements: []`; the API does not fabricate missing history.

`GET /api/stock-transfers/details?code=<URL-encoded reference>` returns that detail in
`data`, or 404 when absent. A transfer movement's `referenceNo` resolves through this
endpoint; `sourceId` is the same persisted parent ID. `GET /api/stock-transfers` returns
`data` as a Spring Page of summaries (`id`, `code`, locations, `description`, `lineCount`,
creator, timestamp). Supported filters: `code`, `itemId`, `sourceLocation`,
`destinationLocation`, `createdFrom`, `createdTo`; request `page` is one-based and
response `data.number` is zero-based. Ordering is `createdAt DESC, id DESC`.

Business validation returns HTTP 400, preserving a readable message and adding indexed
errors. Validation stops at the first business failure; correct it before resubmission:

```json
{
  "success": false,
  "code": 400,
  "errorType": "StockTransferValidationException",
  "message": "Insufficient stock for item CABLE at STORE: available 2.0000, requested 3",
  "errors": [{
    "field": "lines[1].quantity",
    "lineIndex": 1,
    "itemSku": "CABLE",
    "code": "INSUFFICIENT_STOCK",
    "message": "Insufficient stock for item CABLE at STORE: available 2.0000, requested 3"
  }]
}
```

`lineIndex` is zero-based and null for shared fields. Business codes include `REQUIRED`,
`TOO_LONG`, `SAME_LOCATION`, `DUPLICATE_ITEM`, `ITEM_NOT_FOUND`, `ITEM_INACTIVE`,
`UNIT_MISMATCH`, `INVALID_QUANTITY`, `QUANTITY_OUT_OF_RANGE`, `INSUFFICIENT_STOCK`,
and `DESTINATION_STOCK_OVERFLOW`. Duplicate SKUs reach service validation so the
affected line is identified. Existing Bean Validation retains HTTP 400 with
`errorType: "ValidationFailed"` and `message: [{field,message}]`; clients must handle
both formats. Unknown items now return indexed HTTP 400 rather than an unindexed 404.

The existing explicit request-key design is preserved: canonical SHA-256 of shared
locations, trimmed note, and SKU-sorted lines (trimmed SKU, normalized quantity, UOM),
an advisory transaction lock per key, and a persisted unique key/hash. An identical
key/payload resolves to the same parent; changed semantic payload returns HTTP 409
`IdempotencyConflictException`. Movement `item` metadata may change between reads.
This change adds no automatic retry behavior or broader retry guarantee. An ambiguous
network outcome is not a confirmed rejection; clients retain the original key/payload
for explicit recovery and must not automatically resubmit.

## Barcode PDF output contract

`GET /api/items/barcode/category/{categoryCode}` returns a raw `application/pdf` download containing
exactly one barcode label for every active item currently assigned to the identified category. Labels
are ordered by SKU ascending and use the same A4, three-column layout as the existing single-item and
bulk barcode PDF endpoints. The download is named `barcodes-category-{categoryCode}.pdf`.

Category barcode generation has a maximum of 100 labels. A missing category returns HTTP 404. An
inactive category, a category with no active items, or a category with more than 100 active items
returns HTTP 400; an over-limit category is never truncated or split into multiple downloads. Inactive
items historically linked to the category are not included.

Generating or downloading a barcode PDF is separate from acknowledging that labels were physically
printed. It performs no item, inventory, stock, price, payment, or other financial-state mutation.

## Supplier receipt, accounts-payable, and payment contract

### Domain boundary

The repository calls an inbound supplier receipt `GoodsReceipt` with `GoodsReceiptItem` lines and relates it to `Supplier`. Release 1 keeps that terminology.

Supplier debt means only the amount Bloom owes a supplier for recorded goods receipts. It must not be reused for customer balances, customer credit, store credit, or accounts receivable.

### Authoritative versus derived financial fields

| Context | Authoritative input or recorded fact | Derived field |
|---|---|---|
| Item master | `Item.price` | None in this contract |
| Sale line | quantity; the persisted unit-price snapshot selected by backend sale processing | `SaleItem.subtotal = quantity × unitPrice`, rounded at the line boundary |
| Sale | discount amount; payment method; linked `CashSession` | subtotal from line subtotals; total from subtotal less discount |
| Goods-receipt line | quantity; persisted purchase-price snapshot | line subtotal = quantity × purchase price, rounded at the line boundary |
| Goods receipt | supplier; received date; receipt lines | receipt total from line subtotals |
| Supplier payment | payment amount and one of `CASH`, `BANK_TRANSFER`, or `QRIS` | total paid and outstanding payable aggregated from recorded payments |
| Expense | recorded amount, category, description, session, and void metadata | drawer effect: amount when active, zero when voided |
| Cash session | opening cash; actual counted closing cash | cash sales, cash supplier payments, active expenses, expected closing cash, and variance |
| Item stock | `StockMovement` facts | `Item.stockStore` and `Item.stockWarehouse` balances |

Client-supplied sale subtotals/totals and goods-receipt subtotals/totals are not authoritative. If they are accepted for compatibility, the backend must recompute them and reject a mismatch rather than persist an inconsistent value. The frontend may collect sale lines, discounts, and payment inputs, but it cannot authoritatively calculate or persist the sale subtotal, total, or change.

For a `CASH` sale, `Sale.paidAmount` is the tendered cash received from the customer. It must be at least the backend-calculated `Sale.totalAmount`, and the backend alone calculates `Sale.changeAmount` as `paidAmount - totalAmount`. The drawer increases by `Sale.totalAmount`, never by the tendered `paidAmount`.

For a `QRIS` sale, `Sale.paidAmount` is the externally confirmed settlement input. It must exactly equal the backend-recalculated `Sale.totalAmount`, `Sale.changeAmount` is zero, and the sale has no physical drawer effect.

### Receipt and payment lifecycle

Goods receipts use `POSTED` and `CANCELLED`. Their lifecycle is:

1. Validate a `GoodsReceipt`, all `GoodsReceiptItem` lines, the supplier, money, quantities, and stock locations.
2. Persist the receipt and its lines, calculate its financial totals, and create its stock movements atomically.
3. Once recorded, the receipt increases supplier accounts payable by its derived total.
4. Record zero or more supplier payments against accounts payable using only `CASH`, `BANK_TRANSFER`, or `QRIS`.
5. Each active supplier payment reduces the outstanding payable by its applied amount. Voiding a payment restores its applied amount to the payable.
6. A receipt is financially settled when its outstanding amount is zero; this is a derived condition and does not require a stored status.
7. An authorized user may cancel a posted receipt with no recorded payment history through the audited reversal command below. A cancelled receipt contributes zero outstanding payable.

```text
goods receipt total
  = sum(rounded goods-receipt line subtotals)

supplier amount paid
  = sum(non-voided supplier payments applied to the receipt)

supplier amount outstanding
  = goods receipt total - supplier amount paid
```

Only a `CASH` supplier payment reduces drawer cash. It must belong to the currently open `CashSession` and must be rejected when no session is open. `BANK_TRANSFER` and `QRIS` supplier payments have no physical drawer effect.

Payments apply to one receipt and must not exceed its outstanding amount. Allocation across more
than one receipt and supplier credits remain outside scope.

The canonical supplier-payment routes carry the receipt code as a query parameter because receipt
codes may contain `/`:

```http
POST /api/goods-receipts/payments?code=GR%2FIX-2026%2F0001
GET  /api/goods-receipts/payments?code=GR%2FIX-2026%2F0001&page=0&size=20
```

The former `POST` and `GET /api/goods-receipts/{code}/payments` mappings remain as deprecated
compatibility routes for existing clients with path-safe receipt codes. New clients must use the
query-parameter routes. Omitting the required `code` query parameter returns the normal HTTP 400
request-validation response.

### Supplier-payment void (BE-14)

The Release 1 backend supports audited supplier-payment voids. The BE-14 supplier-payment ledger
was merged into Release 1 in PR #25 (`2387f16`), and the
[V18 runbook](../operations/v18-supplier-payment-ledger-migration.md#release-1-correction-boundary)
documents the original-session boundary. The FE-28 roadmap explicitly excludes a payment reversal
UI. Its absence in the Release 1 screens is a frontend scope gap. The backend endpoint is available
for the policy documented here.

An authenticated client sends `POST /api/supplier-payments/{paymentId}/void` with a positive payment
ID and JSON `{"reason":"Duplicate payment"}`. The API requires a nonblank reason of at most 255
characters and trims it before storing it. There is no `Idempotency-Key` or version precondition.

| Payment state | First void eligibility |
| --- | --- |
| Active `CASH` | The payment's original `cashSessionId` must still be `OPEN`. The command rechecks session state under lock. |
| Active `BANK_TRANSFER` or `QRIS` | Eligible independently of drawer sessions. |
| Already voided | A valid repeat returns the stored first-void result, including after the original CASH session closes. |

The response uses HTTP 200 and `ApiResponse<SupplierPaymentResponse>`. `data.voided` is `true`,
`data.voidReason` is the stored reason, `data.voidedAt` is the stored timestamp, and `data.voidedBy`
is the authenticated actor who performed the first void. The original payment identity, amount,
method, receipt, session link, and recording audit remain in the response and payment history.
An invalid reason returns HTTP 400. An unknown payment returns HTTP 404 with
`errorType: ResourceNotFoundException`. A first CASH void after the original session closes returns
HTTP 409 with `errorType: CashSessionConflictException`.

The history response exposes `voided`, `paymentMethod`, and `cashSessionId` for display. For an
active CASH payment, read `/api/cash-sessions/{cashSessionId}` for eligibility at display time.
The payment response has no `canVoid` field. A repeat with a different valid reason preserves the
first audit and creates no additional financial effects.

A first void removes the payment from paid totals and restores the corresponding outstanding
amount. For CASH, the same transaction records one `SUPPLIER_PAYMENT_REVERSAL` cash-in movement
in the original session. The original cash-out entry remains. BANK_TRANSFER and QRIS voids affect
only the payable and audit record. This endpoint records a correction in Bloom's ledger.

After success, use `GET /api/goods-receipts/payments?code={encodedReceiptCode}` for payment history,
`GET /api/goods-receipts/details?code={encodedReceiptCode}` for `data.paidAmount`,
`data.outstandingAmount`, and `data.paymentStatus`, and `GET /api/cash-sessions/{cashSessionId}`
for the original drawer's `data.expectedClosingCash` after a CASH void.

### Supplier reactivation and unpaid receipt cancellation

Both commands require an authenticated Bloom session, following the existing supplier and goods
receipt access policy. Reactivate with `PATCH /api/suppliers/{code}/activation` and `{"active":true}`.
The 200 response contains the same supplier with `data.active: true`; a missing supplier returns
404 with `code: supplier_not_found`. Deactivation preserves the ID, code, contact details, and
history. The code remains reserved while inactive. `GET /api/suppliers?active=false` finds inactive
suppliers; the default and `active=true` search find active suppliers for new receipts.

Cancel with `POST /api/goods-receipts/cancel?code=GR%2FIX-2026%2F0042` and
`{"reason":"Receiving entry was duplicated"}`. Use a URL-encoded query value so `/` survives
routing. No idempotency header is required. The old `POST /api/goods-receipts/{code}/cancel` remains
available for path-safe codes. The reason is required and trimmed.

`GoodsReceiptResponse.canCancel` is true for a `POSTED` receipt with no payment records. Even a
voided payment makes a receipt ineligible; `paymentStatus: UNPAID` by itself is insufficient.
Current stock is checked when the command runs. Rejections use the normal error response:

| HTTP | `code` | Meaning |
| --- | --- | --- |
| 400 | Standard validation response | Missing/invalid code or missing/blank reason |
| 404 | `goods_receipt_not_found` | The receipt does not exist |
| 409 | `goods_receipt_has_payments` | A supplier payment was recorded, even if voided |
| 409 | `goods_receipt_insufficient_stock` | Reversing the receipt would make an original location's stock negative |

The 200 response keeps the original receipt ID, reference, lines, and financial totals and adds
`status: CANCELLED`, `canCancel: false`, `cancellationReason`, `cancelledAt`, and `cancelledBy`.
The receipt stops contributing to supplier and dashboard outstanding payables. It reports zero
outstanding and retains its derived `paymentStatus: UNPAID`. Reversal movements use
`GOODS_RECEIPT_CANCELLATION` and link to the original receipt ID and reference. They reverse the
exact sum of the posted lines for each item and original location. A shortage rolls back every
change. Cancellation and payment creation serialize on the receipt row, and retrying cancellation
returns the original audit data without creating another reversal.

Deploy the backend with Flyway V23 before the frontend. V23 replaces the cancellation trigger's
function to include voided payments. It changes no existing records and requires no backfill.

### Goods-receipt calendar filter contract

The [Round 4 receipt creation contract](../operations/round4-receipt-creation-contract.md) defines
optional custom `code`, atomic optional `initialPayment`, expanded create/replay payment results,
persisted retry protection, and the exact `exactCode` history filter. Automatic generation and
unpaid creation remain defaults. That contract supersedes the earlier optional-feature exclusion
for these capabilities; no historical data or prior migration is rewritten.

`GET /api/goods-receipts` accepts optional `receivedDateFrom` and `receivedDateTo` as ISO calendar
dates (`YYYY-MM-DD`), not `Instant` strings. The backend interprets those dates using the canonical
IANA zone configured system-wide by `bloom.store-zone-id` or `BLOOM_STORE_ZONE_ID`; the default is
`Asia/Jakarta`. Invalid zone IDs fail application startup.

`receivedDateFrom` includes the configured store day's start. `receivedDateTo` includes the named
calendar day by using the start of the following store day as an exclusive Instant boundary. With
the default zone, the same-day filter `2026-09-12` through `2026-09-12` produces
`[2026-09-11T17:00:00Z, 2026-09-12T17:00:00Z)`. Start-only and end-only filters apply only their
respective bound. A start date after the end date is rejected. Month, year, leap-day, and any future
zone-offset transition are derived with `LocalDate.atStartOfDay(ZoneId)`, never from the server or
browser machine default timezone.

Clients preserve calendar dates in the URL and send them unchanged. They must not convert them with
device-local `Date` construction. The specification remains one paged backend query and compares
the persisted receipt `Instant` against the derived inclusive/exclusive boundaries.

### Goods-receipt supplier-code filter contract

`GET /api/goods-receipts` also accepts an optional `supplierCode` query parameter for supplier
detail and payables drill-downs:

```http
GET /api/goods-receipts?supplierCode=SUP-001&page=1&size=20
```

The backend strips leading and trailing Unicode whitespace and canonicalizes the value to uppercase
using the same locale-independent
supplier-code rule used by supplier create and lookup operations. A null, omitted, or blank value
does not add a supplier predicate. The raw query value must not exceed 255 characters; a longer
value returns the normal HTTP 400 validation response. A canonical code that does not exist returns
a successful empty page rather than a supplier-not-found error.

When present, `supplierCode` is an exact equality filter on the stable persisted `Supplier.code`
linked by `GoodsReceipt.supplier`. It is not a contains search and it never matches the mutable
supplier display name or the receipt's supplier-name snapshot. Inactive suppliers remain eligible,
so their historical receipts are readable. The filter composes with `code`, `supplierName`,
`receivedDateFrom`, and `receivedDateTo`, and preserves the endpoint's existing paging and requested
sorting behavior.

For goods-receipt history and the supplier-payables drill-down, the default newest-first order is
`createdAt DESC, id DESC`. `createdAt` is the persisted receipt creation timestamp. `receivedDate`
is the received timestamp used for calendar filtering. The unique receipt `id` places the higher
ID first when creation timestamps match. PostgreSQL applies this order to all matching receipts
before pagination, with or without filters. FE can omit `sort` or send `sort=createdAt,id,desc`
for the same order. Other explicit sorts retain their requested order and receive a final `id DESC`
tie-breaker when they omit `id`.

Each page continues to return the existing `GoodsReceiptResponse`. Receipt read models are loaded in
bulk for the selected page, and one bounded payment query distinguishes receipts with no payment
history from receipts whose payments were all voided. The backend remains authoritative for
`totalAmount`, `paidAmount`, `outstandingAmount`, `paymentStatus`, and `canCancel`; clients do not
aggregate payable balances from receipt rows.

## Cash-session, sale, and expense contract

### Cash session

`CashSessionStatus` remains `OPEN` or `CLOSED`.

1. There may be zero or one globally open cash session, never more than one.
2. The invariant is global, not one open session per user.
3. Opening a session records its cashier/user, `openingCash`, and `openedAt`.
4. Closing records the actual counted `closingCash`, `closedAt`, and changes status to `CLOSED`.
5. A closed session cannot accept a new operation whose effect would alter that session's drawer cash.

`GET /api/cash-sessions/current` represents this zero-or-one state. It returns HTTP 200 with the
existing successful `ApiResponse<CashSessionResponse>` and session fields when an `OPEN` session
exists. When none exists, it still returns HTTP 200 with `success: true`, `data: null`, and the
message `No cash session is currently open`; this normal state is not a resource-not-found error.
An unknown ID requested through `GET /api/cash-sessions/{sessionId}` remains HTTP 404.

#### Cash-session history read API (FE-17 backend gate)

`GET /api/cash-sessions` returns the read-only session history as
`ApiResponse<Page<CashSessionResponse>>`. It reads persisted cash-session snapshots directly; it
does not assemble history from the cash-movement ledger and it does not recalculate reconciliation
amounts while reading.

The supported query parameters are:

| Parameter | Required | Contract |
|---|---:|---|
| `page` | No | One-based requested page. The first page is the default; omitted values and values less than or equal to `1` normalize to the first page under the existing `PagingHelper` convention. |
| `size` | No | Requested page size. The existing Spring paging policy defaults missing or non-positive values to `20` and caps values above `2000` at `2000`. |
| `status` | No | Exact, case-sensitive `CashSessionStatus`: `OPEN` or `CLOSED`. Omission means all statuses. Any other value returns the normal HTTP 400 error response. |

Client-selected sorting is not supported for this endpoint. Results always use
`openedAt DESC, id DESC`; the descending ID tie-breaker makes paging deterministic when two
sessions have the same opening timestamp. Filtering is applied before paging. An empty match is a
successful HTTP 200 response with an empty page.

The `ApiResponse.data` value uses the existing serialized Spring `Page` shape. In particular,
`number` and `pageable.pageNumber` are zero-based response indices even though the request `page`
parameter is one-based:

```json
{
  "success": true,
  "message": "Success",
  "code": 200,
  "data": {
    "content": [],
    "pageable": {
      "pageNumber": 0,
      "pageSize": 20,
      "sort": { "empty": false, "sorted": true, "unsorted": false },
      "offset": 0,
      "paged": true,
      "unpaged": false
    },
    "last": true,
    "totalPages": 0,
    "totalElements": 0,
    "first": true,
    "size": 20,
    "number": 0,
    "sort": { "empty": false, "sorted": true, "unsorted": false },
    "numberOfElements": 0,
    "empty": true
  }
}
```

Every history item directly exposes the same authoritative reconciliation and audit fields as
`GET /api/cash-sessions/{sessionId}`:

| Field | Type and nullability | Meaning |
|---|---|---|
| `id` | integer, non-null | Stable cash-session identifier. |
| `openingCash` | decimal number, non-null | Recorded drawer cash at opening. It is emitted as a JSON number backed by `BigDecimal`, never as binary floating point or a formatted string. |
| `expectedClosingCash` | decimal number, non-null | Backend-maintained/persisted expected drawer cash. For a closed session this is the final reconciliation snapshot. |
| `actualClosingCash` | decimal number, nullable | Actual cash counted at close; `null` while the session is open. |
| `difference` | decimal number, nullable | Persisted variance: `actualClosingCash - expectedClosingCash`; `null` while the session is open. |
| `status` | `OPEN` or `CLOSED`, non-null | Current session lifecycle status. |
| `openedAt` | UTC instant, non-null | Backend-recorded opening timestamp. |
| `openedBy` | string, non-null | Username of the opening actor. |
| `closedAt` | UTC instant, nullable | Backend-recorded closing timestamp; `null` while open. |
| `closedBy` | string, nullable | Username of the closing actor; `null` while open. |

The reused `CashSessionResponse` also retains its existing `version` field. List and detail load
opening and closing actors with their session query, so actor mapping does not issue one query per
history row. Open sessions must not fabricate `actualClosingCash`, `difference`, `closedAt`, or
`closedBy`.

#### Cash movements in session detail

Use the selected session ID for these authenticated, read-only routes. Both support open and
closed sessions and return HTTP 404 for an unknown session ID.

- `GET /api/cash-sessions/{sessionId}/movements?page=1&size=20` returns
  `ApiResponse<Page<CashMovementResponse>>` with rows in `data.content`. It uses the one-based
  query and zero-based response paging convention above. Order is always
  `recordedAt DESC, id DESC`, even if the client sends a sort. An existing session with no
  movements returns HTTP 200 with an empty page.
- `GET /api/cash-sessions/{sessionId}/expected-cash` returns the full-session totals in
  `data`. The fields are `sessionId`, `openingCash`, `totalCashIn`, `totalCashOut`, and
  `expectedClosingCash`. The backend calculates
  `expectedClosingCash = openingCash + totalCashIn - totalCashOut` from the recorded opening
  cash and movement ledger. Reversals contribute to the gross totals in their own direction.
  Opening cash appears only in the summary. For opening cash of `100000` and an empty
  ledger, both movement totals are `0` and expected cash is `100000`.

Each movement includes `id` (row key), `sessionId`, `movementType`, `sourceType`, `sourceId`,
`referenceNo` (display reference), `amount` (positive whole-rupiah JSON number), `direction` (`IN` or `OUT`),
`recordedAt` (UTC ledger timestamp), and `actor` (recorded username).

| Movement type | Direction | Source |
|---|---|---|
| `SALE_PAYMENT` | `IN` | `SALE`, using net cash collected after change, equal to the sale total |
| `SUPPLIER_PAYMENT` | `OUT` | `SUPPLIER_PAYMENT`, including initial CASH payments on receipts |
| `SUPPLIER_PAYMENT_REVERSAL` | `IN` | The same supplier payment |
| `EXPENSE` | `OUT` | `EXPENSE`, including owner withdrawals recorded as expenses |
| `EXPENSE_REVERSAL` | `IN` | The same expense |

| Source navigation field | Type | Meaning |
|---|---|---|
| `id` | integer | Stable ledger row ID. |
| `sessionId` | integer | ID of the cash session that owns the movement. |
| `movementType` | string enum from the table above | Type of the ledger entry. |
| `sourceType` | `SALE`, `SUPPLIER_PAYMENT`, or `EXPENSE` | Type recorded in the ledger. |
| `sourceId` | integer | Stable ID of the sale, payment, or expense. A reversal shares the original's source ID. |
| `referenceNo` | string | Display reference recorded for this movement. A reversal can have a different display reference. |
| `sourceStatus` | `AVAILABLE` or `UNAVAILABLE` | Whether the source and its navigation destination could be resolved for this session. |
| `sourceUrl` | string or `null` | API-relative GET URL with any query value already encoded. It is `null` when the source is unavailable. |
| `paymentId` | integer or `null` | ID of the supplier payment resolved in this cash session. It equals `sourceId` for a resolved payment or its reversal. |
| `paymentReference` | string or `null` | Canonical `paymentReference` from supplier payment history, shared by the original and reversal. |
| `receiptId` | integer or `null` | Related receipt's stable ID for an available supplier payment or reversal. |
| `receiptCode` | string or `null` | Related receipt's raw code, including any slashes. Use this field for the receipt number in the UI. |
| `originalMovementId` | integer or `null` | Original ledger row's `id` for a supplier-payment or expense reversal when the original is in the same session. |

These fields are present on each movement-history row. IDs are JSON integers backed by Java
`Long`. Nullable values are serialized as JSON `null`. A resolved supplier payment has values
for `paymentId`, `paymentReference`, `receiptId`, `receiptCode`, and `sourceUrl`. The first four
fields are `null` for sale and expense movements. Both supplier-payment movement types use
`SUPPLIER_PAYMENT` for `sourceType`.

Show `referenceNo` as the label. For `AVAILABLE`, use `sourceUrl` as returned with the existing
authenticated API client. For `UNAVAILABLE`, show the label without a link. Keep the ledger row
visible in either case. The source endpoint can still return an error if the source changes or the
sign-in session expires after reading the ledger.

| Source type | GET destination |
|---|---|
| `SALE` | `/api/sales/details?code={encoded sale code}` |
| `EXPENSE` | `/api/expenses/{sourceId}` |
| `SUPPLIER_PAYMENT` | `/api/goods-receipts/payments?code={encoded receipt code}` |

The supplier-payment destination opens receipt payment history. Match the history row's `id` to
the movement's `paymentId` across history pages. To open receipt detail, pass the raw `receiptCode`
as the `code` query parameter to `GET /api/goods-receipts/details` using the API client's query encoder.
For a receipt code such as `Vendor/Cash/001`, the returned history URL is
`/api/goods-receipts/payments?code=Vendor%2FCash%2F001`.

The movement read resolves `sourceId` to the supplier payment in the same cash session, then
loads the receipt through `supplier_payments.goods_receipt_id`. This also applies to persisted
payments in closed sessions. A missing payment or a payment from another session returns
`UNAVAILABLE`, with `paymentId`, `paymentReference`, `receiptId`, `receiptCode`, and `sourceUrl`
set to `null`. The ledger still returns the recorded `sourceId` and `referenceNo`. If the raw
response omits `sourceStatus`, `sourceUrl`, and the payment and receipt keys, verify that the API
instance serving the UI is running a build with movement source metadata.

For example, a sale code of `SALE/IX-2026/0004` produces
`/api/sales/details?code=SALE%2FIX-2026%2F0004`.

Render reversals as separate rows and use `originalMovementId` to associate them with the
original movement, which can be on another page. This relationship can still be present when
the source itself is unavailable. The same authentication rules apply to the ledger and its
source endpoints. The ledger resolves source records and original movements within the selected
cash session.

QRIS sales, QRIS supplier payments, and BANK_TRANSFER supplier payments have no drawer entries.
Release 1 has no sale reversal or standalone drawer adjustment operation.

For browser integration, show the full-session totals beside the movement table. Decode the
JSON money tokens losslessly before formatting them. The wire format uses whole-rupiah JSON
numbers. Aggregated totals can exceed the JavaScript safe integer range.
On refresh after an open-session write, reload the totals and start the movement list at page 1.
Separate requests for pages and totals can observe different commits while the session is open.

The movement and totals routes read only persisted records. Older sessions can have an incomplete
ledger. Their calculated ledger totals can differ from the stored closing snapshot in session
detail. Keep that recorded snapshot visible for closed sessions, and label the calculation as
ledger totals. The read routes leave both records and balances intact.

### Sales

Every cashier sale belongs to the open `CashSession`. A sale must be rejected when there is no open session, including a `QRIS` sale.

- The backend loads authoritative items and their prices, calculates each line subtotal, calculates the sale subtotal, applies the discount, and calculates the total and change. A client does not submit authoritative subtotal, total, or change fields.
- A `CASH` request supplies tendered cash as `paidAmount`. It is rejected when `paidAmount < Sale.totalAmount`; otherwise `changeAmount = paidAmount - Sale.totalAmount`. Expected drawer cash increases by `Sale.totalAmount`, not by `paidAmount`.
- A `QRIS` request supplies the externally confirmed settlement as `paidAmount`. It is rejected unless that amount exactly equals `Sale.totalAmount`; `changeAmount` is zero and the sale has zero drawer effect.

This contract does not add `BANK_TRANSFER` as a sale payment method. The current sale `PaymentType` values `CASH` and `QRIS` remain the Release 1 sales scope.

#### Sale checkout idempotency and ambiguous-outcome recovery

`POST /api/sales` requires an `Idempotency-Key` header. The backend trims the key, rejects a missing or blank key, and rejects a normalized key longer than 100 characters. Repeating an identical canonical checkout with the same key returns the original committed sale without another stock deduction or cash movement. Reusing the key for changed canonical checkout content returns HTTP 409.

`GET /api/sales/checkout-status` accepts the original `Idempotency-Key` under the same normalization and validation rules and returns `ApiResponse<SaleCheckoutStatusResponse>`:

```json
{
  "success": true,
  "message": "Success",
  "code": 200,
  "data": {
    "status": "COMPLETED",
    "sale": {
      "code": "SALE-000123",
      "sessionId": 7,
      "saleStatus": "COMPLETED",
      "paymentStatus": "PAID",
      "correctionStatus": "NONE",
      "subtotalAmount": 20,
      "discountAmount": 0,
      "totalAmount": 20,
      "paidAmount": 25,
      "changeAmount": 5,
      "paymentType": "CASH",
      "description": "",
      "createdAt": "2026-08-29T01:02:03Z",
      "updatedAt": "2026-08-29T01:02:03Z",
      "createdBy": "admin",
      "updatedBy": "admin",
      "saleItems": []
    }
  }
}
```

- `COMPLETED` means a committed sale is visible for the key and `sale` contains the complete backend-confirmed `SaleResponse`, including its code, cash-session link, decimal lines and amounts, payment type, and audit fields.
- Within `SaleItemResponse`, the historical financial facts are `quantity`, `unitPrice`, and `subtotal`. The nested `item` remains the existing live item-master projection, so mutable item fields such as name, description, current price, and current stock can differ from the values visible when checkout originally completed. Clients must use the persisted sale-line and sale totals for historical financial display and reconciliation.
- `UNKNOWN` means no committed sale is visible for the key at lookup time and returns HTTP 200 with `sale: null`. It is not proof that the original POST failed.
- The frontend retains the original key and may poll this endpoint or explicitly retry the identical POST with that same key after an ambiguous outcome.
- The response explicitly sends `Cache-Control: no-store`; clients and intermediaries must not cache a financial recovery result whose identity is carried in the `Idempotency-Key` header.
- The lookup intentionally uses a non-read-only primary-database transaction and takes the same per-checkout-key advisory transaction lock before querying. It therefore waits for a same-key checkout already inside its transaction to commit or roll back.
- The lookup is read-only in domain behavior: it never creates a sale, reserves or mutates stock, changes a cash session, records stock/cash movements, or invokes checkout creation.
- A checkout that begins only after an `UNKNOWN` lookup is still protected by the same-key POST idempotency rules. Release 1 does not report `PENDING` because no reliable persisted state proves that outcome.
- Neither the stored idempotency key nor `checkoutRequestHash` is exposed in `SaleResponse`.

The sale checkout HTTP error contract is: malformed/invalid input is HTTP 400; an actually missing referenced item is HTTP 404; changed-content idempotency reuse, no/open-session races, and authoritative insufficient-stock conflicts are HTTP 409. Error responses retain the existing API error shape and expose a stable domain exception type or sale error code without returning raw SQL or persistence details.

#### Sales history and detail read contract (FE-22 backend prerequisite)

`GET /api/sales` and `GET /api/sales/details?code=...` return the same stable
`SaleResponse` representation. A successfully committed Release 1 sale is always represented by
the backend as `saleStatus: COMPLETED`, `paymentStatus: PAID`, and
`correctionStatus: NONE`. These are typed server fields derived from the current transaction
invariants; they are not database columns and clients must not infer payment or lifecycle status by
comparing `paidAmount` with `totalAmount`.

Release 1 does not support customer credit, unpaid sales, or partial payment. It also has no sale
void, cancellation, refund, or item-return mutation. `NONE` explicitly means no supported void or
return correction exists for the sale. A future correction status requires an implemented,
auditable domain operation; persisted audit facts; defined stock and payment reversal semantics;
and separately approved frontend mutation scope. This contract does not claim that such operations
exist. Migration V22 enforces that boundary at the database layer by rejecting updates and deletes
of recorded `sales` and `sale_items` rows.

The stable `SaleResponse` fields are `code`, `sessionId`, `saleStatus`, `paymentStatus`,
`correctionStatus`, `subtotalAmount`, `discountAmount`, `totalAmount`, `paidAmount`,
`changeAmount`, `paymentType`, `description`, `createdAt`, `updatedAt`, `createdBy`, `updatedBy`,
and `saleItems`. The financial meanings remain:

- `subtotalAmount` is the backend-calculated sum of persisted line subtotals.
- `discountAmount` is the recorded discount and `totalAmount` is the backend-calculated final total.
- `paidAmount` is tender received for `CASH` or externally confirmed settlement for `QRIS`.
- `changeAmount` is backend-calculated cash change and is zero for `QRIS`.
- `sessionId` identifies the owning cash session and `code` is the stable sale reference.

Each `SaleItemResponse` contains `item`, `stockLocation`, `quantity`, `unitPrice`, and `subtotal`.
The decimal `quantity`, `unitPrice`, and `subtotal`, plus `stockLocation`, come from the persisted
sale line. The nested, sale-specific item projection contains only SKU, name, and
`baseUnitOfMeasure`; it deliberately does not expose current price, stock, category, active state,
or other mutable item-master fields. The name is still live display data rather than a historical
snapshot, so historical financial display and reconciliation must use the persisted sale-line facts.

The list supports only `code`, `createdBy`, `startDate`, `endDate`, `page`, and `size`. `code` and
`createdBy` are trimmed, case-insensitive contains filters; `%` and `_` are treated as literal input,
not SQL wildcard syntax. `startDate` and `endDate` are inclusive, and a
range whose start is after its end is invalid. Filtering occurs before paging. Request page numbers
follow `PagingHelper` (page 1 is the first page, with omitted/zero also resolving to the first page),
while Spring `Page` response metadata is zero-based. Results are always ordered by `createdAt DESC`
then `id DESC`; client sorting is not part of this Release 1 endpoint contract. No matches return
HTTP 200 with an empty page. A missing detail code returns HTTP 404.

Paged reads first select the correctly filtered and ordered sale IDs, then fetch those sales with
their cash session, lines, and each line's item in one batched read-model query. Detail and checkout
recovery use the same relationship graph. This avoids per-row session or item enrichment and keeps
collection fetching compatible with database paging.

### Expenses

An `Expense` in Release 1 is an unexpected outflow of store drawer cash.

- It requires and belongs to the currently open `CashSession`.
- Creation requires an `Idempotency-Key`; retrying the same canonical request returns the original expense, while reusing the key for a changed request is rejected.
- Recording it decreases expected drawer cash by its amount.
- It must be rejected if no session is open or the target session is closed.
- A mistake is retained and voided/reversed, never hard-deleted.
- The existing `Expense.isVoided` and `voidedReason` vocabulary is the canonical minimum: a void requires a reason, leaves the original record present, and makes its net drawer effect zero.

A first void of an expense from a closed session is prohibited in Release 1 because the compensating movement would mutate reconciled drawer history. Replaying an already-committed void remains read-only and supported after close. A post-close correction workflow remains outside Release 1.

#### Expense creation and session confirmation (FE-29)

`POST /api/expenses` requires an `Idempotency-Key` header and this request body:

```json
{
  "expectedCashSessionId": 7,
  "amount": 13,
  "category": "FOOD_AND_DRINK",
  "description": "Team meal"
}
```

- `expectedCashSessionId` is a required positive integer (Java `Long`), captured from the
  backend-confirmed open session during frontend confirmation. Missing, null, zero, or negative
  values return HTTP 400. It is required on retries as well as first submissions.
- The existing content contract remains: positive decimal `amount` with at most 15 integer and
  four fractional digits; a supported `category`; optional `description` of at most 255 characters,
  trimmed by the backend, with blank normalized to absent. `OTHER` requires a nonblank description.
- The backend trims the idempotency key and requires a nonblank value of at most 100 characters.
  A transaction first acquires the existing per-key advisory lock and checks for a committed expense.
  Matching content and the same persisted cash-session ID return that expense, including after its
  session closes. Replays do not record another movement or require an open session.
- Changed canonical amount, category, description, or expected session for an existing key returns
  HTTP 409 with `errorType: ExpenseIdempotencyConflictException`, before checking session eligibility.
- For an unused key, the backend locks the specified cash-session row and requires `OPEN`.
  A closed or missing expected session returns HTTP 409 with
  `errorType: CashSessionConflictException`. It never substitutes another open session.
- The expense, its one `EXPENSE` cash movement, and the backend cash update commit in one transaction.
  Creation and close serialize on the same session row lock. If creation wins, closing includes the
  committed movement; if close wins, creation rejects without an expense or movement.
- A rolled-back attempt leaves no completed key. Retrying its original request after session A closes
  cannot post into session B. Concurrent same-key requests retain advisory-lock serialization, the
  expense-key uniqueness constraint, and the unique expense-posting movement constraint.
- Successful creation and replay retain HTTP 201 with `ApiResponse<ExpenseResponse>` and the actual
  persisted `cashSessionId`. The key and request hash are not response fields. Domain conflicts retain
  the existing `success: false`, `code: 409`, `message`, and `errorType` response shape.

**Persisted-key compatibility:** `expenses.create_request_hash` keeps its existing 64-character
lowercase SHA-256 format. Its inputs remain the canonical amount (`stripTrailingZeros().toPlainString()`),
category name, and trimmed description (absent becomes an empty string), in that order. Each UTF-8
field is prefixed with its four-byte big-endian byte length. Session identity is compared separately
against the immutable `expenses.cash_session_id`; it is not appended to the hash. This applies equally
to existing and newly created keys. No hash rewrite, schema migration, historical expected-session
backfill, or invented movement is needed. V15 already refuses unledgered historical expenses rather
than fabricating their keys or movements.

Previously committed keys remain replayable with their original content and actual recorded session
as `expectedCashSessionId`. Old bodies that omit the new field now fail validation; this requires a
coordinated frontend rollout. See [FE-29 frontend rollout](../operations/fe29-expense-session-rollout.md)
for confirmation, retry, and pre-upgrade recovery requirements. This change adds no expense mutation
or client-side financial calculation.

#### Expense void eligibility and reversal (FE-30 backend gate)

**Implemented contract:** every `ExpenseResponse` in list, detail, create/create replay, and
void/void replay includes these additive fields. No new endpoint, request field, or migration is
required:

| Field | JSON type | Meaning |
|---|---|---|
| `canVoid` | boolean, non-null | Whether this expense may receive a first void at the time the backend reads it. |
| `voidBlockReason` | string enum or explicit `null` | `ExpenseVoidBlockReason`: `ALREADY_VOIDED` or `CASH_SESSION_CLOSED`; `null` exactly when `canVoid` is `true`. |

| Authoritative expense/session state | `canVoid` | `voidBlockReason` |
|---|---|---|
| Active, original session `OPEN` | `true` | `null` |
| Active, original session `CLOSED` | `false` | `"CASH_SESSION_CLOSED"` |
| Already voided, original session `OPEN` or `CLOSED` | `false` | `"ALREADY_VOIDED"` |

Already-voided status takes precedence over session status. The API requires authentication and
currently imposes no additional expense owner or role restriction. The backend computes eligibility
from the expense and its original session; the frontend must display this decision rather than join
separate session data or call the void mutation to discover eligibility.

`GET /api/expenses` remains `ApiResponse<Page<ExpenseResponse>>`, with one-based request paging,
zero-based response page indices, all-session history, and fixed `createdAt DESC, id DESC` ordering.
`GET /api/expenses/{expenseId}` and successful voids return HTTP 200 with
`ApiResponse<ExpenseResponse>`. Reads fetch the associated cash session with the expense query,
including paged list reads, and do not write expenses, audit metadata, or movements. Reading history
does not require a currently open session.

Example eligible detail response (the same record shape appears under list `data.content`):

```json
{
  "success": true,
  "message": "Success",
  "code": 200,
  "data": {
    "id": 41,
    "cashSessionId": 7,
    "amount": 13,
    "category": "FOOD_AND_DRINK",
    "operationalExpense": true,
    "description": "Team meal",
    "voided": false,
    "canVoid": true,
    "voidBlockReason": null,
    "voidedReason": null,
    "voidedAt": null,
    "voidedBy": null,
    "createdAt": "2026-09-11T01:00:00Z",
    "createdBy": "cashier",
    "version": 0
  }
}
```

Example closed-session record (`data` value, same HTTP 200 wrapper):

```json
{
  "id": 41, "cashSessionId": 7, "amount": 13,
  "category": "FOOD_AND_DRINK", "operationalExpense": true, "description": "Team meal",
  "voided": false, "canVoid": false, "voidBlockReason": "CASH_SESSION_CLOSED",
  "voidedReason": null, "voidedAt": null, "voidedBy": null,
  "createdAt": "2026-09-11T01:00:00Z", "createdBy": "cashier", "version": 0
}
```

Example already-voided record (`data` value, whether its session is open or closed):

```json
{
  "id": 41, "cashSessionId": 7, "amount": 13,
  "category": "FOOD_AND_DRINK", "operationalExpense": true, "description": "Team meal",
  "voided": true, "canVoid": false, "voidBlockReason": "ALREADY_VOIDED",
  "voidedReason": "Duplicate", "voidedAt": "2026-09-11T02:00:00Z", "voidedBy": "admin",
  "createdAt": "2026-09-11T01:00:00Z", "createdBy": "cashier", "version": 1
}
```

`POST /api/expenses/{expenseId}/void` requires a JSON body such as `{"reason":"Duplicate"}`.
The reason must be present, non-null, nonblank, and at most 255 characters; the backend trims it
before storing it. Missing, blank, or overlong reasons return HTTP 400 with
`errorType: ValidationFailed` and field errors in `message`; a missing/malformed body returns
HTTP 400 with `errorType: HttpMessageNotReadableException`. Service-level validation also enforces
a nonblank normalized reason of at most 255 characters. These rules apply to retries too.

The mutation uses resource-level idempotency: it locks the expense and returns its stored result
when already voided, even if the retry supplies a different valid reason or the session has closed.
It preserves the first reason, actor, timestamp, and version and creates no second movement.
An already-voided success confirms stored state; it does **not** establish that the current caller
performed the reversal. There is no void `Idempotency-Key` requirement, client version precondition,
or already-voided conflict.

Eligibility is advisory in time. Another request may void the expense or close its session before
submission. The mutation rechecks authoritative state within its transaction and locks; no client
eligibility value is trusted. Void and close serialize through the original session row lock. If
close wins, no reversal or void metadata commits. If void wins, close includes its reversal exactly
once. An active expense whose session has closed returns HTTP 409, for example:

```json
{
  "success": false,
  "message": "Cash session 7 is closed and rejects expense voids that change reconciled cash",
  "code": 409,
  "errorType": "CashSessionConflictException"
}
```

Use HTTP status and `errorType` for recovery, not message parsing. Unknown expense IDs return
HTTP 404 with `errorType: ResourceNotFoundException`. Existing ledger identity conflicts use HTTP
409 with `errorType: CashMovementIdempotencyConflictException`; optimistic persistence conflicts
use HTTP 409 with the concrete exception class name, such as
`ObjectOptimisticLockingFailureException`. These are not eligibility enum values. Refresh the
expense after a conflict or ambiguous result and render its stored audit state.

The original amount, category, description, cash-session link, and creation audit remain immutable.
A first void atomically posts one `EXPENSE_REVERSAL` cash-in movement for the original amount and
session, with source ID equal to the expense ID and reference `EXPENSE-{id}-VOID`, then records the
void audit. The original `EXPENSE` cash-out movement remains. Their combined drawer effect is zero;
the backend maintains expected cash and reconciles the ledger at close.

Use the void response's `data` as the confirmed expense. `GET /api/expenses/{expenseId}` returns
the same stored audit fields as a successful void or replay. New voids use PostgreSQL's microsecond
precision in both the first response and later reads. For a result cached before the precision fix,
an earlier response may carry extra fractional-second digits. The GET returns the persisted audit.
A result refresh uses read-only requests.

After a void, refresh **`GET /api/cash-sessions/{cashSessionId}`**, using the expense response's
original session ID, for backend-confirmed `data.expectedClosingCash` and `data.status`.
`GET /api/cash-sessions/current` provides the same values while that session is current, and returns
HTTP 200 with `data: null` when no session is open.
`GET /api/cash-sessions/{cashSessionId}/expected-cash` calculates `data.expectedClosingCash` from
the ledger. `GET /api/cash-sessions/{cashSessionId}/movements` exposes the original and reversal
entries. Display the backend balance directly. No session reopening, retargeting, or post-close
correction is implemented by this contract.

### Allowed expense categories

Release 1 allows exactly these `ExpenseCategory` values:

| Value | Release 1 meaning |
|---|---|
| `STORE_OPERATIONAL` | Unexpected store-operational spending paid from the drawer. |
| `FOOD_AND_DRINK` | Food or drink paid from the drawer. |
| `CHARITY` | A charitable outflow paid from the drawer. |
| `EMERGENCY_PURCHASE` | An unplanned urgent purchase paid from the drawer. |
| `OWNER_WITHDRAWAL` | An owner draw retained separately from ordinary operational-expense reporting. |
| `OTHER` | Another unexpected drawer outflow; a nonblank description is mandatory. |

Adding a category is a domain and reporting change; it is not free-form input.

### Drawer reconciliation

For one cash session:

```text
cash sales
  = sum(Sale.totalAmount where Sale.paymentType = CASH)

active cash supplier payments
  = sum(non-voided supplier payment amount where payment method = CASH)

active cash expenses
  = sum(Expense.amount where Expense.isVoided = false)

expected closing cash
  = openingCash
  + cash sales
  - active cash supplier payments
  - active cash expenses

cash variance
  = actual counted closingCash
  - expected closing cash
```

All terms are restricted to records linked to that cash session. Expected closing cash and variance are exact whole-rupiah results.

`QRIS` sales, `QRIS` supplier payments, and `BANK_TRANSFER` supplier payments are excluded from drawer reconciliation. A voided expense contributes zero. Release 1 has no approved miscellaneous drawer adjustment type; a correction must use an approved auditable source and must not be hidden by editing `openingCash`, `closingCash`, a sale, a payment, or an expense amount.

## Release 1 operational dashboard read model (FE-31)

### Endpoint, authorization, and compatibility

`GET /api/dashboard/operational-overview` is the explicit Release 1 operational read model. It
returns `ApiResponse<OperationalDashboardResponse>` and performs no mutation or server-side cache
write. Under the current `SecurityConfig`, every authenticated Bloom user may read it; no dashboard
role distinction is introduced. Anonymous requests receive HTTP 401.

This endpoint is distinct from the legacy `GET /api/dashboard/overview`. The legacy endpoint and
its `DashboardResponse` remain available unchanged for FE-08 compatibility until the frontend
migrates. The operational response contains sales today, seven-day sales history, STORE stock
attention, current cash-session operations, and supplier payables. None of its values is profit,
profitability, margin, net income, loss, business health, revenue recognition, forecast, reorder
quantity, or a general accounting report.

### Response fields and nullability

`OperationalDashboardResponse` contains:

| Field | Type | Nullability |
|---|---|---|
| `asOf` | UTC `Instant` | non-null |
| `freshUntil` | UTC `Instant` | non-null and later than `asOf` |
| `businessDate` | `LocalDate` | non-null |
| `storeZoneId` | canonical zone-ID string | non-null |
| `salesToday` | `DashboardSalesTodayResponse` | non-null |
| `salesLast7Days` | `DashboardSalesLast7DaysResponse` | non-null |
| `stockAttention` | `DashboardStockAttentionResponse` | non-null |
| `currentCashSession` | `DashboardCurrentCashSessionResponse` | non-null |
| `supplierPayables` | `DashboardSupplierPayablesResponse` | non-null |

`salesLast7Days` and `stockAttention` are additive fields that existing clients may ignore, but a
successful response always includes both as non-null objects. `null` never represents an ordinary
empty state for either section.

`DashboardSalesTodayResponse` contains:

| Field | Type | Nullability |
|---|---|---|
| `salesAmount` | `BigDecimal` JSON number | non-null; zero when empty |
| `transactionCount` | integer | non-null and non-negative |
| `periodStart` | UTC `Instant` | non-null |
| `periodEndExclusive` | UTC `Instant` | non-null |
| `drillDown` | `DashboardDrillDownResponse` | non-null |

`DashboardSalesLast7DaysResponse` contains:

| Field | Type | Nullability and meaning |
|---|---|---|
| `periodStartDate` | `LocalDate` | non-null; `businessDate - 6 days` |
| `periodEndDate` | `LocalDate` | non-null; equal to outer `businessDate` |
| `totalSalesAmount` | `BigDecimal` JSON number | non-null and non-negative; database period total; zero when empty |
| `totalTransactionCount` | integer | non-null and non-negative; database period count; zero when empty |
| `days` | array of `DashboardSalesDayResponse` | non-null; exactly seven rows ordered oldest to newest |
| `drillDown` | `DashboardDrillDownResponse` | non-null |

Each `DashboardSalesDayResponse` contains non-null `LocalDate businessDate`, non-negative
`BigDecimal salesAmount`, non-negative integer `transactionCount`, UTC `Instant periodStart`, and
UTC `Instant periodEndExclusive`. The seven dates are consecutive store-zone calendar dates from
`periodStartDate` through `periodEndDate`, inclusive. A date without a sale is an explicit row with
numeric zero amount and count. Each row's half-open instant interval is the configured store-zone
start of that date through the configured store-zone start of its next date; a daylight-offset
transition may therefore produce a duration other than 24 hours.

`DashboardStockAttentionResponse` contains:

| Field | Type | Nullability and meaning |
|---|---|---|
| `outOfStockCount` | integer | non-null and non-negative; active STORE items with `stockStore <= 0` |
| `lowStockCount` | integer | non-null and non-negative; active STORE items with `stockStore > 0 && stockStore < threshold` |
| `threshold` | `BigDecimal` JSON number | non-null; exact configured `bloom.low-stock-threshold` |
| `location` | `StockLocation` | non-null and exactly `STORE` |
| `preview` | array of `DashboardStockAttentionItemResponse` | non-null; zero through three rows |
| `drillDown` | `DashboardDrillDownResponse` | non-null semantic item-list destination |

Each preview row contains non-null stable `Long itemId`, non-null `sku`, non-null `name`, non-null
`UnitOfMeasure baseUnitOfMeasure`, exact non-null `BigDecimal stockStore`, and non-null state
`OUT_OF_STOCK` or `LOW_STOCK`. Rows sort by state severity (`OUT_OF_STOCK` first), then exact
`stockStore` ascending, then stable `itemId` ascending. Inactive items are excluded. The preview is
empty when no active item matches. `stockWarehouse` is neither returned nor included in any count,
state, or sort; WAREHOUSE availability cannot hide a STORE shortage.

`DashboardCurrentCashSessionResponse` contains `state`, `sessionId`, `openedAt`, `openedBy`,
`openingCash`, `totalCashIn`, `totalCashOut`, `expectedClosingCash`, `activeExpenseAmount`,
`activeExpenseCount`, and `drillDowns`. `state` is non-null and exactly `OPEN` or `NONE`, and
`drillDowns` is always a non-null list. For `OPEN`, every other field is non-null and zero money or
counts are represented by numeric zero. For `NONE`, every session identity, timestamp, actor, money,
and count field is `null`; this is a successful HTTP 200 empty state, not a fabricated zero-valued
session or HTTP 404.

`DashboardSupplierPayablesResponse` contains non-null `BigDecimal outstandingAmount`, non-negative
integer `openReceiptCount`, and non-null `DashboardDrillDownResponse drillDown`.

`DashboardDrillDownResponse` contains non-null enum `destination` and nullable `reference`,
`startDate`, and `endDate` fields. The backend returns semantic destinations, never frontend URLs.

### Store day and freshness

Release 1 uses `Asia/Jakarta` as the default store zone. Goods-receipt calendar filters and the
operational dashboard consume the same `bloom.store-zone-id` configuration. The configured canonical
zone is returned as `storeZoneId`; it can be overridden with `bloom.store-zone-id` or
`BLOOM_STORE_ZONE_ID`. Invalid zone IDs fail application startup during configuration binding. The
freshness duration is `bloom.dashboard.freshness`, defaults to `PT5M`, and must be positive.

At the beginning of one read, the service captures exactly one `asOf` from its injected `Clock`.
It derives `businessDate` in the configured store zone, `periodStart` at the start of that date,
and `periodEndExclusive` at the start of the next date. It returns
`freshUntil = asOf + bloom.dashboard.freshness`. No use of the machine default time zone defines
this store day. The complete operational overview is read in one read-only PostgreSQL
`REPEATABLE READ` transaction, so its aggregate and preview queries observe one consistent database
snapshot even when sales, stock, payments, or cash-session data changes concurrently.

The Dashboard stock-attention threshold is explicitly `bloom.low-stock-threshold`, currently
configured as the `BigDecimal` value `10`. The threshold is exclusive: a positive STORE balance
exactly equal to the threshold is not low stock. Although Release 1 stock invariants
prevent negative balances, the Dashboard deliberately retains the defensive `stockStore <= 0`
out-of-stock definition.

`asOf` identifies the instant used for the date and interval. A client may retain a prior successful
response after a later request fails, and labels it stale when its clock is later than `freshUntil`.
The response deliberately has no `isStale` flag. A database/query failure uses the normal API error
behavior, does not silently return a server-cached response, and never returns a partially
authoritative Dashboard assembled from the queries that happened to succeed.

### Metric definitions

**Sales today.** `salesAmount` is the sum of persisted `sales.total_amount` for rows whose
`created_at` is in the half-open store-time interval `[periodStart, periodEndExclusive)`.
`transactionCount` counts exactly the same rows. Release 1 persists only completed, paid sales, so
this is a persisted sales total. It is not cash tendered, cash received, profit, revenue
recognition, or an accounting adjustment. Expenses, payables, discounts, cash change, and QRIS
values are not subtracted or otherwise applied again.

**Sales last seven days.** The period ends at the outer `businessDate` and starts six store-zone
calendar dates earlier. Daily amounts and counts are calculated by one bounded PostgreSQL query
that generates all seven calendar dates, joins persisted sales to each date's half-open store-zone
interval, and returns explicit zero rows. Authoritative period amount and count are calculated in
that same query set with database window aggregates; the frontend is never asked to add day rows,
and sale entities are not loaded. The totals use exact whole-rupiah arithmetic.

**Stock attention.** This is immediate cashier availability at `StockLocation.STORE`, not total
inventory. One bounded aggregate query returns the two counts and one bounded query returns at most
three projected preview rows. Both queries filter `items.active = true`, use only `stock_store`, and
do not load item graphs or perform per-row reads. No reorder recommendation, reorder quantity,
forecast, due date, health score, or item-level reorder configuration is implied.

**Current cash-session operations.** When the globally open session exists, `totalCashIn`,
`totalCashOut`, and live `expectedClosingCash` come from the existing
`CashReconciliationCalculator`; the read neither duplicates the formula nor trusts the open
session's stored expected value. `activeExpenseAmount` sums, and `activeExpenseCount` counts, all
non-voided expenses linked to that exact session. Every category is included, including
`OWNER_WITHDRAWAL`, so these values are active drawer expenses and not operational-expense or
profit deductions. Voided expenses are excluded. When no session is open, the `NONE` null semantics
above apply.

**Supplier payables.** For each `POSTED` receipt, receipt outstanding equals its persisted total
minus the sum of its non-voided supplier payments. `outstandingAmount` sums only positive
receipt-level outstanding amounts, never goes negative, and `openReceiptCount` counts only posted
receipts with positive calculated outstanding. Cancelled receipts, voided payments, supplier
master fields, supplier credit/prepayment concepts, customer sales/debt, and frontend estimates are
excluded. Payment totals are pre-aggregated by receipt before joining receipts, so multiple payment
rows cannot multiply a receipt total and the query has no per-receipt/N+1 reads.

### Drill-down combinations

Only these combinations are valid:

| Metric/state | `destination` | `reference` | `startDate` | `endDate` |
|---|---|---|---|---|
| Sales today | `SALES_HISTORY` | `null` | `businessDate` | `businessDate` |
| Sales last seven days | `SALES_HISTORY` | `null` | `periodStartDate` | `periodEndDate` |
| Stock attention | `ITEM_LIST` | `null` | `null` | `null` |
| Open session | `CASH_SESSION_DETAIL` | decimal `sessionId` string | `null` | `null` |
| Open-session expenses | `EXPENSE_HISTORY` | `null` | `null` | `null` |
| No open session | `CASH_SESSION_HISTORY` | `null` | `null` | `null` |
| Supplier payables | `PAYABLES` | `null` | `null` | `null` |

An `OPEN` session returns the detail and expense drill-downs. A `NONE` session returns a list
containing only the cash-session-history destination. `ITEM_LIST` maps to the already implemented
authenticated item list and supplies no unsupported stock-state filter or frontend URL.

### Populated example with an open session

```json
{
  "success": true,
  "message": "Success",
  "code": 200,
  "data": {
    "asOf": "2026-09-11T18:30:00Z",
    "freshUntil": "2026-09-11T18:35:00Z",
    "businessDate": "2026-09-12",
    "storeZoneId": "Asia/Jakarta",
    "salesToday": {
      "salesAmount": 250000,
      "transactionCount": 12,
      "periodStart": "2026-09-11T17:00:00Z",
      "periodEndExclusive": "2026-09-12T17:00:00Z",
      "drillDown": {
        "destination": "SALES_HISTORY",
        "reference": null,
        "startDate": "2026-09-12",
        "endDate": "2026-09-12"
      }
    },
    "salesLast7Days": {
      "periodStartDate": "2026-09-06",
      "periodEndDate": "2026-09-12",
      "totalSalesAmount": 450000,
      "totalTransactionCount": 20,
      "days": [
        {
          "businessDate": "2026-09-06",
          "salesAmount": 0,
          "transactionCount": 0,
          "periodStart": "2026-09-05T17:00:00Z",
          "periodEndExclusive": "2026-09-06T17:00:00Z"
        },
        {
          "businessDate": "2026-09-07",
          "salesAmount": 200000,
          "transactionCount": 8,
          "periodStart": "2026-09-06T17:00:00Z",
          "periodEndExclusive": "2026-09-07T17:00:00Z"
        },
        { "businessDate": "2026-09-08", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-07T17:00:00Z", "periodEndExclusive": "2026-09-08T17:00:00Z" },
        { "businessDate": "2026-09-09", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-08T17:00:00Z", "periodEndExclusive": "2026-09-09T17:00:00Z" },
        { "businessDate": "2026-09-10", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-09T17:00:00Z", "periodEndExclusive": "2026-09-10T17:00:00Z" },
        { "businessDate": "2026-09-11", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-10T17:00:00Z", "periodEndExclusive": "2026-09-11T17:00:00Z" },
        { "businessDate": "2026-09-12", "salesAmount": 250000, "transactionCount": 12, "periodStart": "2026-09-11T17:00:00Z", "periodEndExclusive": "2026-09-12T17:00:00Z" }
      ],
      "drillDown": { "destination": "SALES_HISTORY", "reference": null, "startDate": "2026-09-06", "endDate": "2026-09-12" }
    },
    "stockAttention": {
      "outOfStockCount": 1,
      "lowStockCount": 2,
      "threshold": 10.0000,
      "location": "STORE",
      "preview": [
        { "itemId": 41, "sku": "KAIN-001", "name": "Kain A", "baseUnitOfMeasure": "METER", "stockStore": 0.0000, "state": "OUT_OF_STOCK" },
        { "itemId": 52, "sku": "KAIN-002", "name": "Kain B", "baseUnitOfMeasure": "METER", "stockStore": 0.2500, "state": "LOW_STOCK" }
      ],
      "drillDown": { "destination": "ITEM_LIST", "reference": null, "startDate": null, "endDate": null }
    },
    "currentCashSession": {
      "state": "OPEN",
      "sessionId": 7,
      "openedAt": "2026-09-11T17:05:00Z",
      "openedBy": "cashier",
      "openingCash": 100000,
      "totalCashIn": 175000,
      "totalCashOut": 25000,
      "expectedClosingCash": 250000,
      "activeExpenseAmount": 5000,
      "activeExpenseCount": 2,
      "drillDowns": [
        {
          "destination": "CASH_SESSION_DETAIL",
          "reference": "7",
          "startDate": null,
          "endDate": null
        },
        {
          "destination": "EXPENSE_HISTORY",
          "reference": null,
          "startDate": null,
          "endDate": null
        }
      ]
    },
    "supplierPayables": {
      "outstandingAmount": 82500,
      "openReceiptCount": 3,
      "drillDown": {
        "destination": "PAYABLES",
        "reference": null,
        "startDate": null,
        "endDate": null
      }
    }
  }
}
```

### Zero metrics with no open session

```json
{
  "success": true,
  "message": "Success",
  "code": 200,
  "data": {
    "asOf": "2026-09-11T18:30:00Z",
    "freshUntil": "2026-09-11T18:35:00Z",
    "businessDate": "2026-09-12",
    "storeZoneId": "Asia/Jakarta",
    "salesToday": {
      "salesAmount": 0,
      "transactionCount": 0,
      "periodStart": "2026-09-11T17:00:00Z",
      "periodEndExclusive": "2026-09-12T17:00:00Z",
      "drillDown": {
        "destination": "SALES_HISTORY",
        "reference": null,
        "startDate": "2026-09-12",
        "endDate": "2026-09-12"
      }
    },
    "salesLast7Days": {
      "periodStartDate": "2026-09-06",
      "periodEndDate": "2026-09-12",
      "totalSalesAmount": 0,
      "totalTransactionCount": 0,
      "days": [
        { "businessDate": "2026-09-06", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-05T17:00:00Z", "periodEndExclusive": "2026-09-06T17:00:00Z" },
        { "businessDate": "2026-09-07", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-06T17:00:00Z", "periodEndExclusive": "2026-09-07T17:00:00Z" },
        { "businessDate": "2026-09-08", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-07T17:00:00Z", "periodEndExclusive": "2026-09-08T17:00:00Z" },
        { "businessDate": "2026-09-09", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-08T17:00:00Z", "periodEndExclusive": "2026-09-09T17:00:00Z" },
        { "businessDate": "2026-09-10", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-09T17:00:00Z", "periodEndExclusive": "2026-09-10T17:00:00Z" },
        { "businessDate": "2026-09-11", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-10T17:00:00Z", "periodEndExclusive": "2026-09-11T17:00:00Z" },
        { "businessDate": "2026-09-12", "salesAmount": 0, "transactionCount": 0, "periodStart": "2026-09-11T17:00:00Z", "periodEndExclusive": "2026-09-12T17:00:00Z" }
      ],
      "drillDown": { "destination": "SALES_HISTORY", "reference": null, "startDate": "2026-09-06", "endDate": "2026-09-12" }
    },
    "stockAttention": {
      "outOfStockCount": 0,
      "lowStockCount": 0,
      "threshold": 10.0000,
      "location": "STORE",
      "preview": [],
      "drillDown": { "destination": "ITEM_LIST", "reference": null, "startDate": null, "endDate": null }
    },
    "currentCashSession": {
      "state": "NONE",
      "sessionId": null,
      "openedAt": null,
      "openedBy": null,
      "openingCash": null,
      "totalCashIn": null,
      "totalCashOut": null,
      "expectedClosingCash": null,
      "activeExpenseAmount": null,
      "activeExpenseCount": null,
      "drillDowns": [
        {
          "destination": "CASH_SESSION_HISTORY",
          "reference": null,
          "startDate": null,
          "endDate": null
        }
      ]
    },
    "supplierPayables": {
      "outstandingAmount": 0,
      "openReceiptCount": 0,
      "drillDown": {
        "destination": "PAYABLES",
        "reference": null,
        "startDate": null,
        "endDate": null
      }
    }
  }
}
```

## Entity mutability matrix

This matrix defines only mutability needed by the approved contract. Fields not mentioned here are not implicitly approved as mutable.

| Entity or record | Allowed mutation | Immutable boundary | Correction path |
|---|---|---|---|
| `Item` | Ordinary master-data maintenance is outside this contract's mutability rules. `baseUnitOfMeasure` and `fractionalQuantityAllowed` may change only while the item has no movements. | Both measurement fields become immutable when the first `StockMovement` exists. `stockStore` and `stockWarehouse` are never directly maintained as master data. | Stock changes use `StockMovementService`. UOM or fractional-policy conversion is not a correction path in Release 1. |
| `StockMovement` | Created once as part of a stock transaction. | Item, location, direction, quantity, source, and before/after balances are immutable after recording. | Record a compensating/correction movement through `StockMovementService`; retain the original. |
| `Sale` / `SaleItem` | Created as one fully settled, `COMPLETED` sale transaction and linked to the open `CashSession`. | The session link, payment method, lines, quantities, unit-price snapshots, and calculated amounts are transaction facts after recording. | No sale correction mutation exists in Release 1; retain the posted sale and report `correctionStatus: NONE`. |
| `GoodsReceipt` / `GoodsReceiptItem` | Created as one receipt transaction with stock movements and payable impact. A posted receipt with no recorded payments can be cancelled. | Supplier, receipt lines, quantities, purchase-price snapshots, totals, and resulting movements are transaction facts after recording. | Cancel eligible receipts with compensating stock movements and audit metadata. Returns and corrections for receipts with payment history remain unresolved. |
| Supplier payment record | Recorded with amount, method, payable application, and cash-session link when it is a drawer-cash payment. May gain void audit metadata. | Original financial and recording facts are immutable. | An audited void restores the payable. A first CASH void requires the original session to be open and adds one compensating movement. |
| `Supplier` | Supplier master data may be maintained independently of transaction facts. | Historical receipts and payments retain their transaction identity; the supplier's payable is not a directly editable balance. | Correct source receipts/payments through an approved audit path, not by overwriting debt. |
| `CashSession` | An `OPEN` session may receive eligible sales and drawer-affecting records. Closing sets actual `closingCash`, `closedAt`, and `CLOSED`. | `openingCash` and `openedAt` are opening facts. A `CLOSED` session rejects new drawer-affecting records. | Reopen and post-close correction behavior is unresolved. |
| `Expense` | Created in an open session. It may gain void metadata through the approved void/reversal path. | Original amount, category, description, session, and audit data remain present. It is never deleted. | A first void requires the original session to be open. Already-committed voids replay after close; a future post-close correction workflow is outside Release 1. |

## Explicit Release 1 exclusions

The following are outside Release 1:

- Package, pack-size, or alternate-UOM conversion, including ROLL-to-METER.
- Conversion ratios, UOM hierarchies, and automatic quantity conversion.
- Stock locations other than `STORE` and `WAREHOUSE`.
- Negative inventory, back-ordering against unavailable stock, or using one location's balance to cover another location.
- Customer credit, customer debt, accounts receivable, unpaid or partially paid sales, or reusing supplier payable concepts for customers.
- Supplier payment methods other than `CASH`, `BANK_TRANSFER`, and `QRIS`.
- Sale payment methods other than the existing `CASH` and `QRIS` scope.
- Sale void, cancellation, refund, and item-return mutations.
- More than one concurrently open drawer/cash session.
- React Native. Release 1 integrates with the existing React web app.
- Hibernate-generated schema or any non-Flyway schema mutation.

Unresolved correction and allocation behaviors listed in this document are not approved features merely because they are named.

## Current repository alignment observations

These observations describe the repository at review time; they are not additional product decisions.

- `bloom-app-boot/src/main/resources/application.properties` currently uses `spring.jpa.hibernate.ddl-auto=none`, not the Release 1 target `validate`.
- Flyway is enabled and migrations are located under `bloom-app-boot/src/main/resources/migration`.
- `V1__init-table.sql` currently mixes `DOUBLE PRECISION`, `NUMERIC(19,2)`, and integer quantities; it also defines a single `items.stock_quantity`.
- The Java model already uses `stockStore` and `stockWarehouse` in `Item`, and `StockLocation` already contains exactly `STORE` and `WAREHOUSE`.
- Current stock fields, movement quantities, sale quantities, goods-receipt quantities, and adjustment quantities are Java integer types and require later alignment to `BigDecimal`.
- `StockMovementService` already centralizes sale, goods-receipt, and adjustment movements and prevents a negative result, but its interface and implementation currently use integer quantities.
- Current item create/update DTOs allow stock balances to enter through item master-data requests. That conflicts with opening-balance movements and the rule that all stock mutation goes through `StockMovementService`.
- The current Flyway baseline does not yet align with mapped columns such as the two stock locations and movement before/after/location fields, and does not define all mapped supplier, cash-session, and expense structures.
- `GoodsReceipt`, `GoodsReceiptItem`, `Supplier`, and `SupplierPayment` exist in the domain. BE-14 implements the immutable payment ledger and the audited void described above.
- The earlier absence of expense and cash-session application services/controllers is superseded by the implemented contracts above. Expense create/list/detail/void now return backend-owned void eligibility (FE-30); first voids after close remain prohibited, while committed voids replay without another movement.
- The current sale `PaymentType` contains `CASH` and `QRIS`. `BANK_TRANSFER` is approved for supplier payments, not automatically for sales.
- No React source tree or `package.json` was found in this Maven repository, so the existing React web client's request/response contract could not be verified here.

These gaps require implementation PRs with Flyway migrations, code, validation, and tests. This planning document intentionally changes none of those artifacts.

## Implementation recommendations

The following are recommendations, not approved product features:

1. Enforce the globally open `CashSession` invariant in PostgreSQL as well as in the service layer so concurrent requests cannot open two sessions.
2. Serialize or lock stock updates per item/location, or use an equivalent atomic persistence strategy, so concurrent valid-looking transactions cannot cause lost updates or negative stock.
3. Add database `CHECK` constraints for non-negative cached stock balances and positive movement quantities, while keeping application validation for useful errors.
4. Make `StockMovementService` depend on abstractions rather than injecting `StockMovementServiceImpl` directly from callers.
5. Use separate payment-method types for sales and supplier payments if doing so prevents `BANK_TRANSFER` from leaking into the approved sale methods.
6. Add reconciliation tests that prove QRIS and bank-transfer records have zero drawer effect and that voided expenses are counted exactly once as zero.
7. Add schema-validation startup tests after the alignment migration so CI detects future JPA/Flyway drift.

## Unresolved implementation blockers

The approved contract is sufficient for planning, but these decisions are required before the affected implementation can be completed:

1. The allowed `baseUnitOfMeasure` values and whether they are stored as an enum, controlled code, or another representation.
2. A future CASH supplier-payment correction workflow after the original session closes. Release 1 limits payments to a single receipt and rejects overpayment.
3. Goods-receipt returns and corrections for receipts with payment history.
4. A future post-close expense-correction workflow that does not mutate a reconciled session.
5. Cash-session reopen policy and authorization, if reopening is to exist at all.
6. The React web client API contract beyond the sale checkout contract documented above, because that client is not present in this repository.
