# FastPay Remediation Progress

| Phase | Name | Status | Verification Summary |
|---|---|---|---|
| **0** | Baseline and Dependency Analysis | **DONE** | Baseline recorded in `docs/REMEDIATION_BASELINE.md` |
| **1** | Fix Backend Startup and API Routing | **DONE** | Deleted conflicting `V1PaymentController`; fixed duplicate-webhook test assertions & concurrent `PROCESSING` idempotency wait (`173/173` passed in `task-1513`) |
| **2** | Payment Lifecycle and State Machine | **DONE** | Added `Order.expiresAt` (`V11__order_expiry.sql`), INR currency/order-match & expiry validation, UTC JVM/Hibernate alignment, and `PaymentLifecycleValidationIntegrationTest` (`4/4` passed; `176/177` full suite with transient 206ms vs 200ms jitter in `UpiIntegrationTest`) |
| **3** | Idempotency and Redis Distributed Locks | **DONE** | Unified `IdempotencyService.executeIdempotent(...)` across `PaymentController`, `RefundController`, and `OrderController` with lock-independent DB crash recovery; verified Redis outage fallback, lock token ownership, conflict detection, and crash recovery (`IdempotencyComprehensiveIntegrationTest` + all idempotency tests `8/8` + `UpiIntegrationTest` `2/2` passed in `task-1717`) |
| **4** | PSP Adapter Architecture | **DONE** | Added `ProviderErrorCategory`/`ProviderErrorNormalizer`, `CashfreeConfig`/`CashfreeProvider` (mocked HTTP contract + Base64 HMAC webhook verification; live sandbox verification pending credentials), gated mock providers via `MockProviderGuard` & `ProviderRouter` (`22/22` passed in `task-1790`) |
| **5** | Payment Reconciliation | **DONE** | Decoupled `PaymentReconciliationScheduler` batch claims (`next_retry_at` lease + `reconciliation_attempts` via `V12__payment_reconciliation_retry.sql`) from external `activeProvider.getStatus(...)` calls outside `@Transactional`, added `razorpayOrderId` fallback + stale no-ref cleanup + `MDC` correlation logging (`7/7` passed in `task-1825`) |
| **6** | Refund Processing | **DONE** | Fixed null-errorCode pending misclassification, added pre-PSP provider ref validation, `resolveTargetProvider`, and async `processRefundStatusUpdate` webhook settlement; verified with `RefundComprehensiveIntegrationTest`, `RefundIntegrationTest`, `RefundServiceTest` (`8/8` passed in `task-1877`) |
| **7** | Double-Entry Ledger and Financial Correctness | **DONE** | Added centralized `FeePolicy`, `MerchantRepository.findByIdForUpdate` serialization + double-entry balance adjustments, removed `2%` fee divergence in `MerchantPlatformController`; verified `LedgerComprehensiveIntegrationTest` + `AuditSecurityAndLedgerFixesIntegrationTest` + `FastPayCompleteMerchantLifecycleE2ETest` (`38/38` passed in `task-1893`) |
| **8** | Transactional Outbox and RabbitMQ | **DONE** | Refactored `OutboxRelayScheduler` into Claim (`DISPATCHING` + 60s `next_retry_at` lease via `V13__outbox_claim_retry.sql`) -> Publish outside DB tx -> Ack/Backoff/`FAILED` DLQ; verified `OutboxRelayComprehensiveIntegrationTest` + `DlqAndResilienceIntegrationTest` + `AuditSecurityAndLedgerFixesIntegrationTest` + `AnalyticsPipelineIntegrationTest` (`10/10` passed in `task-1912`) |
| **9** | Outbound Merchant Webhooks | **DONE** | Added `WebhookDelivery` (`V14__outbound_webhook_deliveries.sql`), `WebhookUrlValidator` SSRF guard (blocks localhost/private/metadata IPs & disables redirects), `OutboundWebhookService` HMAC SHA256 signing & exponential backoff retries, real delivery history & stats in `MerchantPlatformController` (`9/9` passed in `task-1944`) |
| **10** | SSE and Real-Time Checkout Updates | **IN PROGRESS** | Aligning `SseEmitter` timeout to 300s + heartbeat, adding Redis Pub/Sub multi-instance SSE broadcast fan-out & reconnect state sync |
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
