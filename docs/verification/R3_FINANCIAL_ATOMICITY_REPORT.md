# R3 Final Evidence Report — Financial Atomicity, Concurrency Safety, DENY Evidence, and Proof-Chain Integrity

- **Project:** FinGuard Agentic Treasury Core (`finguard-backend`)
- **Branch:** `finguard-production-hardening`
- **Base commit:** `dafae27` — `feat(r2): JWT auth, RBAC, tenant isolation verified (87/87 tests green)`
- **Report date:** 2026-12-27
- **Scope:** R3 only. No R1/R2 business logic weakened; no Observability changes; B05 (`finguard-b05-partial`, commit `f27e24e`) remains **unmerged**; no push/deploy.

---

## 1. Exact Maven command used for the final full verification

```
mvn -B clean verify -DargLine="-Xms128m -Xmx1024m -XX:+UseSerialGC -XX:MaxMetaspaceSize=256m"
```
(with `MAVEN_OPTS="-Xms256m -Xmx1280m -XX:+UseSerialGC -XX:MaxMetaspaceSize=320m"` for the Maven JVM)

- Working directory: `finguard-backend`
- Result: **BUILD SUCCESS** (exit 0)
- Environment note: JDK 25.0.3; the build uses a **subclass Mockito mock maker** and a bounded heap (see §10) to avoid JDK-25 dynamic self-attach failures under low virtual memory. Tests and assertions are **not** weakened.

---

## 2. Test execution results (from the final `clean verify`)

Per-class evidence from `target/surefire-reports/` and `target/failsafe-reports/`:

**Surefire (unit) — 72 tests, 0 failures, 0 errors, 0 skipped**
- `GatewayBoundaryArchUnitTest` — 4
- `CanonicalActionTest` — 19
- `R1DisabledExecutionAndEvaluateReadOnlyTest` — 4
- `TreasuryExecutionGatewayTest` — 8
- `FinGuardJwtGrantedAuthoritiesConverterTest` — 7
- `FinGuardJwtTokenValidatorTest` — 7
- `TreasuryControllerWebLayerTest$AdminAndDefaultDenyTests` — 4
- `TreasuryControllerWebLayerTest$JwtValidationTests` — 7
- `TreasuryControllerWebLayerTest$RbacTests` — 6
- `TreasuryControllerWebLayerTest$TenantIsolationTests` — 2
- `TreasuryControllerWebLayerTest` (abstract) — 0
- `ZeroHallucinationValidatorTest` — 4

**Failsafe (integration, `*IT`) — 25 tests, 0 failures, 0 errors, 0 skipped**
- `AuthorizationConcurrencyIT` — 1
- `AuthorizationProofIT` — 9
- `AuthorizationValidityExperimentIT` — 5
- `R3ConcurrencyIntegrityIT` — 7
- `R3ProductionExecutionPathIT` — 3

**Totals: 72 + 25 = 97 tests, 0 failures, 0 errors, 0 skipped. BUILD SUCCESS.** (Execution time ≈ 57.7 s in the full run.)

Note: the count is derived from each report's own `Tests run:` line, not inferred from a summary alone. The `AuthorizationProofIT` 9 tests were previously observed failing with Mockito inline self-attach errors under low virtual memory; they pass with the subclass mock maker (§10) — no assertions were weakened.

---

## 3. Changed files

**Modified (main)**
- `finguard-backend/src/main/java/.../authorization/AuthorizationService.java`
- `finguard-backend/src/main/java/.../authorization/AuthorizationRepository.java` (lock timeout query hint context)
- `finguard-backend/src/main/java/.../authorization/ProofCryptoService.java` (null-safe canonical payload)
- `finguard-backend/src/main/java/.../execution/ExecutionState.java` (reservation linkage fields)
- `finguard-backend/src/main/java/.../execution/ExecutionStateRepository.java` (pending Σ query)
- `finguard-backend/src/main/java/.../execution/TreasuryExecutionGateway.java` (TransactionTemplate tramos, DENY short-circuit, chain-exhaustion fail-closed)
- `finguard-backend/src/main/java/.../repository/AccountRepository.java` (conditional debit, tenant-scoped lock, lock-timeout hint)

**Added (main)**
- `.../authorization/AuditIncidentEntity.java`
- `.../authorization/AuditIncidentRepository.java`
- `.../execution/ExecutionClosureService.java`
- `.../resources/db/migration/V7__execution_state_reservation_linkage.sql`
- `.../resources/db/migration/V8__audit_incidents.sql`

**Added (test)**
- `.../authorization/R3ConcurrencyIntegrityIT.java`
- `.../controller/R3ProductionExecutionPathIT.java`
- `src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker` (subclass mock maker)

**Added (evidence)**
- `docs/verification/R3_FINANCIAL_ATOMICITY_REPORT.md` (this file)

---

## 4. Transaction boundaries

- **Tramo A (atomic):** verify/consume authorization + persist signed proof + create `EXECUTING` reservation (with `source_account_id` and `amount`) in a **single transaction** holding the account row lock. Implemented in `AuthorizationService.doVerify` (the gateway no longer inserts a duplicate reservation). Chain serialization uses up to 3 fresh transactions per attempt on the `previous_proof_hash` unique conflict, reloading the chain head each attempt (ADR-003).
- **Tramo B (outside DB transaction):** provider call — never inside a DB transaction. No distributed ACID is claimed across the provider.
- **Tramo C (atomic):** `ExecutionClosureService.closeExecution` — on `CONFIRMED` performs a **conditional single debit** (`currentBalance >= amount` guard) via `debitCurrentBalanceConditional`; on `AMBIGUOUS`/timeout → `UNKNOWN` (no debit, reservation retained); on explicit provider rejection → `FAILED` (no debit, reservation retained). Never debits partially; if the conditional debit affects 0 rows it marks `UNKNOWN` (fail-closed), not `CONFIRMED`.
- DENY evidence survives applicable rollbacks: lock-timeout DENY is persisted in a separate `REQUIRES_NEW` transaction (`denyWithLockTimeout`); chain-retry exhaustion is fail-closed (throws, no fabricated proof) and records a durable incident (`CHAIN_SERIALIZATION_EXHAUSTED`) in a `REQUIRES_NEW` transaction.

---

## 5. PostgreSQL lock ordering and lock timeout

- **Order (ADR-002):** Account row first (`SELECT ... FOR UPDATE` / `NO KEY UPDATE`), then AuthorizationEntity (`FOR UPDATE`). Always account → authorization, no reverse order, to avoid deadlock.
- **Lock timeout:** The JPA `jakarta.persistence.lock.timeout` hint is **not** reliably applied to derived `@Lock` queries on PostgreSQL in this deployment (verified: a competing transaction caused the verifier to wait and then proceed). Correction: `AuthorizationService.applyTransactionLocalLockTimeout()` executes PostgreSQL transaction-local `SET LOCAL lock_timeout = '3000ms'` before acquiring the account lock. The lock wait is translated to `PessimisticLockingFailureException`/`QueryTimeoutException` and maps to **DENY LOCK_TIMEOUT** with evidence persisted in a new transaction.
- **Evidence (deterministic, two transactions, latches — no sleep-based synchronization):** `R3ConcurrencyIntegrityIT.lockTimeout_twoTransactions_timesOutAndDeniesWithEvidence` — Transaction A holds the account lock; Transaction B (`verify` in `REQUIRES_NEW`) blocks and times out (~3000 ms) and returns DENY LOCK_TIMEOUT. Asserts: authorization NOT consumed, balance unchanged, no `execution_state` created, DENY proof persisted with `authorization_id`, and the lock released after A commits. Passed (7/7 in `R3ConcurrencyIntegrityIT`).

---

## 6. Reservation invariants (ADR-001)

- **Authoritative available balance:** `disponible = current_balance − Σ amount of execution_state rows with status IN (EXECUTING, UNKNOWN) AND source_account_id = account` (query `sumPendingAmountByAccount`).
- **Tramo A does not debit**; it reserves by inserting the `EXECUTING` row (account + amount) in the same transaction/lock as the authorization consumption. **Tramo C debits once** on `CONFIRMED` via the conditional update. No double-counting: pending set excludes `CONFIRMED` (already debited) and `FAILED` keeps its reservation without debit (not auto-released).
- **Overspending prevention:** verified concurrently (`concurrentReservation_preventsOverspending_andNoDebit`) — reservations never exceed the balance; `verify()` does not debit; single debit on CONFIRMED (`fxConvertEnabledExecutesViaProductionGatewayWithSingleDebit`: 10000 → 9900, exactly one execution_state).
- `accounts.available_balance` is treated as a denormalized/advisory column; the Σ formula is authoritative for decisions.

---

## 7. Tenant isolation

- Production `/fx/convert` resolves the source account **tenant-scoped** (`findByAccountIdAndTenant`) and verifies/authorizes with tenant scope (`verifyForTenant` / `verifyForTenantJoined`), using `TenantResolver.requireCurrentTenant()` (fail-closed). The controller also pre-checks the source via the tenant-scoped `AccountService`.
- Cross-tenant source is rejected without writes (`fxConvertCrossTenantSourceRejectedWithoutWrites`: no debit, no execution_state on the foreign account).
- The 4-arg constructor bridge (test-only) retains legacy unscoped behavior; the production 6-arg path is tenant-scoped.

---

## 8. DENY proof integrity and proof-chain concurrency

- **DENY evidence:** missing authorization, invalid UUID, hash mismatch, expired, revoked, consumed, insufficient balance, frozen account, and lock-timeout all persist a signed DENY proof (or, for unparseable/missing authorization, `authorization_id = NULL` with a deterministic canonical payload). Canonical payload serialization is null-safe and matches the entity (`ProofCryptoService.canonicalize`), so hashes remain verifiable.
- **Proof chain (ADR-003):** append-only with `UNIQUE (previous_proof_hash)` (V5). Concurrent appends are serialized by retrying up to **3 attempts in fresh transactions**, reloading the chain head, retrying **only** the identified `previous_proof_hash` unique conflict; exhausted retries fail closed (no fabricated proof) and record `CHAIN_SERIALIZATION_EXHAUSTED` in `audit_incidents` (V8).
- **Concurrency evidence:** `concurrentProofGeneration_linearChainNoForksNoDuplicates` (25 parallel verifies → linear chain, no forks, unique hashes) and `concurrentAuthorization_singleAllowAndChainedProofs` (30 threads on one authorization → exactly 1 ALLOW, 49 DENY, one consumed authorization, chain intact). `AuthorizationProofIT` (9) covers chaining, revocation, expiry, hash mismatch, and duplicate-previous-proof uniqueness.

---

## 9. Test inventory (R3-specific)

- `R3ProductionExecutionPathIT` (3): production 6-arg gateway single debit; cross-tenant rejection without writes; AMBIGUOUS→UNKNOWN with no debit and reservation retained.
- `R3ConcurrencyIntegrityIT` (7): concurrent authorization (1 ALLOW); concurrent reservation/overspending prevention; concurrent proof generation (linear chain, no forks); lock-timeout two-transaction deterministic test; lock-timeout DENY evidence; incident on proof-persistence failure; deny-insufficient (no reservation/consumption).

---

## 10. Environment, tooling, and the Mockito self-attach issue

- JDK 25.0.3; low free virtual memory (~0.8–1.0 GB) with a 4096 MB pagefile and Docker limited to 3.827 GiB under agent-environment memory pressure caused two environmental symptoms:
  1. Mockito **inline** mock maker could not self-attach (`Could not self-attach to current VM using external process`), producing spurious errors in `AuthorizationProofIT`.
  2. Forked Surefire JVMs occasionally failed to start ("Error occurred in starting fork") under the memory constraint.
- **Fix (non-weakening):** added `src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker` = `mock-maker-subclass` (avoids the JDK-25 dynamic self-attach path; assertions unchanged) and bounded the test/Maven heaps with SerialGC. With this, the full `clean verify` is BUILD SUCCESS (72 + 25 green). The pagefile was **not** modified and no unrelated processes were terminated.

---

## 11. Remaining risks / limitations

- `/fx/convert` debits only the tenant-scoped **source** account; there is no destination-account write in the current FX model (a true two-account transfer would require additional design/tests).
- `accounts.available_balance` is advisory; the Σ formula is authoritative.
- Legacy unscoped `verify`/`verifyJoined` remain for internal/IT callers; the production gateway uses the tenant-scoped path.
- The 4096 MB pagefile / low virtual memory is an environmental constraint; the bounded-heap + subclass-mock-maker configuration mitigates it for CI, but a larger pagefile/heap is recommended for unattended full `clean verify` without argLine tuning.
- The 3-attempt chain-retry bound and fail-closed exhaustion are deliberate; exhaustion results in no execution plus a durable incident (operational follow-up may be required to resolve the chain head contention).

---

## 12. Final R3 verdict

**R3 IMPLEMENTATION AND VERIFICATION: PASS** for the scoped financial-atomicity/concurrency/DENY-evidence/proof-chain objectives, with the full `mvn -B clean verify` BUILD SUCCESS (72 Surefire + 25 Failsafe = 97 tests, 0 failures/errors/skipped) executed on branch `finguard-production-hardening` from base `dafae27`. The two-transaction PostgreSQL lock-timeout (~3000 ms) is verified deterministically; overspending prevention, single-debit-on-CONFIRMED, tenant-scoped production execution, fail-closed DENY evidence, incident persistence (V8), and chain serialization (max-3 fresh-tx retry) are all covered by green integration tests.

Not in scope / not claimed: distributed ACID with the external provider; true two-account FX destination transfer; production deployment/staging validation (future R4/staging); and no merge of `finguard-b05-partial`.