# Idempotency and Distributed Locking

## Overview

Financial write endpoints (`POST /api/v1/orders`, `POST /api/v1/payments`, `POST /api/v1/refunds`) share a unified execution pipeline implemented in **`IdempotencyService.executeIdempotent(...)`** backed by **`RedisIdempotencyLockService`** and PostgreSQL persistence (`idempotency_records`).

## Execution Algorithm

```mermaid
flowchart TD
    REQ["Incoming Request + Idempotency-Key + Payload Hash"] --> LOCK["Acquire Redis Lock (fastpay:lock:...) with Unique Owner Token"]
    LOCK --> CHECK{"Check idempotency_records (merchantId, endpoint, key)"}
    CHECK -->|"COMPLETED + Same Hash"| REPLAY["Return Stored Response (HTTP 200/201)"]
    CHECK -->|"Hash Mismatch"| CONFLICT["Throw 409 IDEMPOTENCY_CONFLICT"]
    CHECK -->|"PROCESSING"| STALE{"Stale/Crashed Lock?"}
    STALE -->|"Active In-Flight"| WAIT["Wait Briefly or Return 409 In-Progress"]
    STALE -->|"Stale Processing Record"| RECOVER["Check Target Payment/Refund Table"]
    RECOVER -->|"Domain Row Exists"| ADOPT["Promote Idempotency Record from Domain State"]
    RECOVER -->|"No Domain Row"| CLEAR["Clear Stale PROCESSING Record & Re-Execute"]
    CHECK -->|"Not Found"| EXEC["Mark PROCESSING -> Execute Supplier -> Save COMPLETED Response"]
    EXEC --> UNLOCK["Atomic Lua Compare-and-Delete Release Using Owner Token"]
```

## Key Security & Reliability Properties

1. **Tenant-Scoped Uniqueness**: Idempotency keys are scoped by `(merchantId, method/path, idempotencyKey)`, preventing Merchant A from colliding with or snooping on Merchant B's keys.
2. **Payload Integrity Verification**: A deterministic SHA-256 hash of request attributes detects reuse of an existing `Idempotency-Key` with altered parameters (`amount`, `currency`, `orderId`, `method`), returning `409 Conflict` (`ErrorCode.IDEMPOTENCY_CONFLICT`).
3. **Owner-Token Lock Release**: `RedisIdempotencyLockService.acquireLockWithToken` stores a random UUID token via `SET NX EX`, and `releaseLockWithToken` executes an atomic Redis Lua script that deletes the key *only if* the stored token matches — preventing a slow worker whose TTL expired from accidentally releasing another worker's lock.
4. **Lock-Independent Crash Recovery**: Because `clearUnfinishedProcessingRecord` inspects actual committed domain tables (`PaymentRepository` / `RefundRepository`), crash recovery does not require `lockToken != null`. Even if Redis fails mid-flight or restarts, a subsequent retry deterministically inspects Postgres and either adopts the committed domain result or safely retries.
5. **Redis Outage Fallback**: If Redis is unreachable (`Unable to connect to Redis`), `RedisIdempotencyLockService` logs a warning and degrades cleanly without crashing the JVM, relying on Postgres unique constraints (`idempotency_records` + `payments.idempotency_key` + row locks) as the final safety net.
6. **Concurrent Duplicate Wait (`ExternalPaymentController` / `PaymentService.awaitSettledOrLatestPayment`)**: When two concurrent threads race on an already-recorded `PROCESSING` key, callers perform a bounded short wait rather than prematurely caching a transient `PROCESSING` snapshot.
