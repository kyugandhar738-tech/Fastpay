# Ledger, Settlements, and Disputes

## Double-Entry Immutable Ledger (`LedgerService`, `FeePolicy`)

1. **Monetary Precision**:
   - All money columns (`amount`, `fee`, `gst`, `net_amount`, `balance_after`) use **64-bit integer minor units (paise)** (`Long`), never floating-point types.
   - **`FeePolicy`** centralizes fee computation with `BigDecimal` + `RoundingMode.HALF_UP`: default **1.8% (`0.018`) processing fee + 18% (`0.18`) GST on the fee**.
2. **Append-Only Immutability (`LedgerEntry`)**:
   - `@PreUpdate` and `@PreRemove` throw `UnsupportedOperationException` so posted ledger rows can never be altered or deleted; corrections post explicit compensating `DEBIT` / `CREDIT` / `REFUND_DEBIT` / `REFUND_CREDIT` entries.
3. **Serialized Merchant Balance Updates**:
   - `LedgerService` acquires an optional Redis lock (`ledger:lock:{merchantId}`) AND an authoritative PostgreSQL row lock (`merchantRepository.findByIdForUpdate(merchantId)`) inside the ledger transaction before computing `balance_after`.
   - `recordPaymentSuccess` writes 4 entries (`CREDIT`, `FEE`, `TAX`, plus informational `NET_SETTLEMENT` excluded from balance sums) without double-counting.

## Settlements & Payouts (`SettlementService`)

```mermaid
flowchart LR
    LED["Unsettled Ledger Entries (CREDIT, FEE, TAX, REFUND_DEBIT, REFUND_CREDIT, DEBIT)"] --> LOCK["Lock Merchant Row (findByIdForUpdate)"]
    LOCK --> SUM["Aggregate Gross, Fees, GST, Refunds, Adjustments -> Net Amount"]
    SUM -->|"net > 0"| SAVE_S["Save Settlement (PROCESSED + Persistent UTR)"]
    SAVE_S --> MAP["Insert settlement_items (UNIQUE ledger_entry_id)"]
    MAP --> PAYOUT["Post DEBIT Payout Entry in Ledger (Zeroes Settled Balance)"]
```

- **Double-Settlement Prevention (`V17__settlements_and_disputes.sql`)**: `settlement_items.ledger_entry_id` has a database `UNIQUE` constraint, and `LedgerRepository.findUnsettledEntriesByMerchantId` selects only entries not yet linked in `settlement_items`. Even the payout `DEBIT` entry itself is linked into `settlement_items` so subsequent payout cycles never deduct prior payouts.
- **No Fabricated Data**: `GET /api/v1/merchant/settlements` returns real database `Settlement` records (never synthetic stubs), `GET /api/v1/merchant/settlements/summary` reports live `unsettledBalancePaise`, and `POST /api/v1/merchant/settlements` executes on-demand payouts (alongside admin `POST /api/v1/reconciliation/settlements/run`).

## Disputes & Chargebacks (`DisputeService`)

- **`POST /api/v1/merchant/disputes`**: Validates tenant ownership and `PaymentStateMachine` (`SUCCESS`/`SETTLED`/`PARTIALLY_REFUNDED` -> `DISPUTED`), opens a `Dispute` (`NEEDS_RESPONSE`), and posts a ledger hold `DEBIT` (`amount`).
- **`POST /api/v1/merchant/disputes/{id}/respond`**: Persists `evidenceText` + `evidenceSubmittedAt` and moves status to `UNDER_REVIEW` (rejects already resolved disputes).
- **`POST /api/v1/merchant/disputes/{id}/resolve`**:
  - **`WON`**: Marks `WON`, restores `Payment` `DISPUTED -> SUCCESS`, and posts a compensating `CREDIT` releasing the hold.
  - **`LOST`**: Marks `LOST` and retains the hold debit (`Payment` remains `DISPUTED`).
  - Double resolution is rejected (`INVALID_STATE_TRANSITION`).
