# FastPay Remediation Progress

| Phase | Name | Status | Verification Summary |
|---|---|---|---|
| **0** | Baseline and Dependency Analysis | **DONE** | Baseline recorded in `docs/REMEDIATION_BASELINE.md` |
| **1** | Fix Backend Startup and API Routing | **DONE** | Deleted conflicting `V1PaymentController`; fixed duplicate-webhook test assertions & concurrent `PROCESSING` idempotency wait (`173/173` passed in `task-1513`) |
| **2** | Payment Lifecycle and State Machine | **DONE** | Added `Order.expiresAt` (`V11__order_expiry.sql`), INR currency/order-match & expiry validation, UTC JVM/Hibernate alignment, and `PaymentLifecycleValidationIntegrationTest` (`4/4` passed; `176/177` full suite with transient 206ms vs 200ms jitter in `UpiIntegrationTest`) |
| **3** | Idempotency and Redis Distributed Locks | **IN PROGRESS** | Decoupling crash-recovery from `lockToken != null` across controllers and hardening Redis/idempotency tests |
| **4** | PSP Adapter Architecture | PENDING | — |
| **5** | Payment Reconciliation | PENDING | — |
| **6** | Refund Processing | PENDING | — |
| **7** | Double-Entry Ledger and Financial Correctness | PENDING | — |
| **8** | Transactional Outbox and RabbitMQ | PENDING | — |
| **9** | Outbound Merchant Webhooks | PENDING | — |
| **10** | SSE and Real-Time Checkout Updates | PENDING | — |
| **11** | Orders, Payment Links and Checkout Security | PENDING | — |
| **12** | Merchant Configuration and DB Persistence | PENDING | — |
| **13** | Authentication and Security | PENDING | — |
| **14** | Settlements and Payouts | PENDING | — |
| **15** | Disputes and Chargebacks | PENDING | — |
| **16** | Database and Flyway Cleanup | PENDING | — |
| **17** | Frontend and Backend Integration | PENDING | — |
| **18** | Observability and Logging | PENDING | — |
| **19** | Testing Strategy | PENDING | — |
| **20** | Docker and Local Development | PENDING | — |
| **21** | Final End-to-End Verification | PENDING | — |
