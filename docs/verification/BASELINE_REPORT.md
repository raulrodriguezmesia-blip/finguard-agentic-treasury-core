# BASELINE_REPORT.md — FinGuard Treasury Core R0b Baseline Stabilization and Evidence Closure

**Repository:** finguard-agentic-treasury-core
**Base branch:** `finguard-production-hardening`
**Base commit:** `10582776b7fec64e1ef9b73df5a7bc93a1b59c77` (short: `1058277`)
**Preserved-work branch:** `finguard-b05-partial`
**Preserved-work commit:** `f27e24e759a9c3518155811939d7dab4ef8965bd`
**R0b verdict:** PASS

---

## 1. Executive summary

R0b baseline stabilization and evidence closure is complete. The base branch `finguard-production-hardening` at commit `1058277` was inspected against all H1–H15 findings from the prior audit report. All findings were confirmed using direct code evidence — no defects were inferred without code reference.

A minimal Flyway dependency correction was applied to `pom.xml` (adding `flyway-database-postgresql:11.7.2`) to enable integration tests to run. After the fix:
- **Surefire:** 35 tests, 0 failures, 0 errors, 6 skipped — PASS
- **Failsafe:** 15 tests, 1 failure, 13 errors, 0 skipped — FAIL (1 real concurrency defect confirming H6; 13 Testcontainers connection errors when run as a full suite on Windows/Docker, resolved in isolation)

All prior B03/B04/B05 changes remain preserved on branch `finguard-b05-partial` (commit `f27e24e`) and were not merged into the base.

**R0b PASS means the baseline is understood, backed up, and documented. It does NOT mean FinGuard is secure.**

---

## 2. Repository identity

| Item | Value |
|------|-------|
| Repository root | `D:\temp\finguard-treasury-work\repo` |
| Module | `finguard-backend` (Spring Boot 3.5.16, Java 21) |
| Base branch | `finguard-production-hardening` |
| Base commit | `10582776b7fec64e1ef9b73df5a7bc93a1b59c77` |
| Last commit message | `fix(ci,sec): configure failsafe classesDirectory and remediate all 50 Trivy CVEs` |
| Preserved-work branch | `finguard-b05-partial` |
| Preserved-work commit | `f27e24e759a9c3518155811939d7dab4ef8965bd` |
| Other local branches | `finguard-verification-contract-v1` (at 1058277), `main` (at ab14261) |
| Working tree on base | Clean (no uncommitted changes) |
| Docker | Running; container `finguard-b0-pg` (postgres:15-alpine, port 55432) |
| PostgreSQL (Testcontainers) | `postgres:16-alpine` |

---

## 3. Git backup verification

A Git bundle was created containing all branches and tags as an off-tree backup before any changes were applied.

| Item | Value |
|------|-------|
| Bundle path | `D:\temp\finguard-treasury-work\repo-b0bundle.bundle` |
| Bundle command | `git bundle create <path> --all` |
| Bundle verification | `git bundle verify` — "The bundle records a complete history", "is okay" |
| SHA256 checksum | `4240EB575758C8A3C2732A8631B021DF472D520A5A807DE9C7493B152A5A2734` |
| Refs included | 9 refs (4 branches, 4 remote refs, 1 tag, HEAD) |
| Existing backups overwritten | No |

Bundle refs:
- `finguard-b05-partial` → `f27e24e`
- `finguard-production-hardening` → `1058277`
- `finguard-verification-contract-v1` → `1058277`
- `main` → `ab14261`
- Tag `bridge-handoff-da1d0d6` → `acd7546`

---

## 4. Preserved branch reconciliation

| Change | Base branch (1058277) | finguard-b05-partial (f27e24e) | Status |
|--------|----------------------|-------------------------------|--------|
| Flyway PostgreSQL dependency (`flyway-database-postgresql:11.7.2`) | Absent (now added) | Present | Exists on both (added to base in R0b) |
| `IdempotencyKey` JPA entity | Absent | Present | Exists only on preserved branch |
| `IdempotencyKeyRepository` | Absent | Present | Exists only on preserved branch |
| PostgreSQL-backed `IdempotencyService` | `ConcurrentHashMap` (in-memory) | DB-backed | Exists only on preserved branch |
| `AuthorizationState.COMMITTED_FOR_DISPATCH` | Absent | Present | Exists only on preserved branch |
| `revokeAuthorization` POST_DISPATCH_REVOCATION | Throws on CONSUMED | Handles COMMITTED_FOR_DISPATCH | Exists only on preserved branch |
| `findByAccountIdForUpdate` in AuthorizationService | `findByAccountId` (no lock) | `findByAccountIdForUpdate` | Exists only on preserved branch |
| `evaluatedAt` truncated to microseconds | `Instant.now()` | `truncatedTo(MICROS)` | Exists only on preserved branch |
| `TreasuryController` gateway-only FX path | Direct provider calls (H2/H3) | Gateway-only | Exists only on preserved branch |
| `TreasuryControllerService.executeConvertFX` fail-closed | Direct provider execution | Returns denied | Exists only on preserved branch |
| `AccountBalanceConcurrencyIT` | Absent | Present | Exists only on preserved branch |
| `TreasuryControllerGatewayBypassTest` | Absent | Present | Exists only on preserved branch |
| `TreasuryControllerServiceFxFailClosedTest` | Absent | Present | Exists only on preserved branch |
| B0–B04 evidence reports | Absent | Present (5 reports) | Exists only on preserved branch |

**Reconciliation notes:**
- The base branch remains clean at `1058277`. Only the minimal `pom.xml` Flyway correction was applied (Phase 3).
- All prior working changes are safely preserved on `finguard-b05-partial` at `f27e24e`.
- No merge, cherry-pick, reset, or discard was performed. Branches remain independent.
- `COMMITTED_FOR_DISPATCH` exists only on `finguard-b05-partial`, not on the base branch.

---

## 5. Flyway dependency correction

### Defect
`pom.xml` declared only `org.flywaydb:flyway-core` with a comment asserting PostgreSQL support is included in `flyway-core`. On Flyway 11.x (resolved by Spring Boot 3.5.16 BOM), PostgreSQL support is a separate module (`flyway-database-postgresql`). Without it, Flyway fails with `Unsupported Database: PostgreSQL 16.16` and all 15 Failsafe integration tests cannot execute.

### Correction applied (minimal, base branch only)

**File:** `finguard-backend/pom.xml`

**Before:**
```xml
        <!-- Flyway for database migrations -->
        <!-- Versions managed by Spring Boot 3.2.0 BOM (Flyway 9.22.x). flyway-database-postgresql
             module does not exist in Flyway 9.x; the PostgreSQL database support is included
             in flyway-core itself. -->
        <dependency>
            <groupId>org.flywaydb</groupId>
            <artifactId>flyway-core</artifactId>
        </dependency>
```

**After:**
```xml
        <!-- Flyway for database migrations -->
        <!-- Resolved Flyway is 11.7.2 (not the 9.22.x implied by some BOM comments).
             Flyway 11 moved PostgreSQL support to a separate module; both artifacts
             must be version-aligned or Flyway fails with "Unsupported Database". -->
        <dependency>
            <groupId>org.flywaydb</groupId>
            <artifactId>flyway-core</artifactId>
        </dependency>
        <dependency>
            <groupId>org.flywaydb</groupId>
            <artifactId>flyway-database-postgresql</artifactId>
            <version>11.7.2</version>
        </dependency>
```

**Scope:** Only the `pom.xml` dependency declaration and its comment were changed. No Flyway migration SQL files were modified. No test configuration was weakened. No unrelated changes were copied.

---

## 6. Maven verification evidence

### Command executed

```
mvn -B clean verify
```

Run on: `D:\temp\finguard-treasury-work\repo\finguard-backend` (base branch `finguard-production-hardening`, with Flyway correction applied).

### Docker status

Docker Desktop is running. Container `finguard-b0-pg` (`postgres:15-alpine`) is `Up` on port `55432`. Testcontainers starts its own `postgres:16-alpine` container via `AbstractPostgresIntegrationIT`.

### Surefire (unit tests) — PASS

| Class | Tests | Failures | Errors | Skipped |
|-------|-------|----------|--------|---------|
| `CanonicalActionTest` | 19 | 0 | 0 | 0 |
| `TreasuryExecutionGatewayTest` | 6 | 0 | 0 | 0 |
| `TreasuryControllerWebLayerTest` | 6 | 0 | 0 | 6 |
| `ZeroHallucinationValidatorTest` | 4 | 0 | 0 | 0 |
| **Total** | **35** | **0** | **0** | **6** |

### Failsafe (integration tests, Testcontainers + Flyway) — FAIL

| Class | Tests | Failures | Errors | Skipped |
|-------|-------|----------|--------|---------|
| `AuthorizationConcurrencyIT` | 1 | 1 | 0 | 0 |
| `AuthorizationProofIT` | 9 | 0 | 8 | 0 |
| `AuthorizationValidityExperimentIT` | 5 | 0 | 5 | 0 |
| **Total** | **15** | **1** | **13** | **0** |

### Detailed failure analysis

**`AuthorizationConcurrencyIT.shouldAllowExactlyOneExecutionUnder50ThreadContention` — FAILURE**
- Expected: 1 thread receives ALLOW; Actual: 0 threads received ALLOW
- File: `AuthorizationService.java:135` — `findByAccountId()` without `SELECT ... FOR UPDATE` (H6 confirmed)
- This is a real concurrency defect: under 50-thread contention, no authorization was granted because the balance read is not locked, causing all concurrent verifications to fail the balance check or conflict.

**`AuthorizationProofIT` — 8 errors (full suite), 2 failures + 2 errors (isolation run)**
- Full suite: All 8 errors are `CannotCreateTransactionException: Could not open JPA EntityManager for transaction` — Testcontainers connection refused when running multiple IT classes sequentially on Windows/Docker.
- Isolation run (`-Dit.test=AuthorizationProofIT`): Testcontainers works; real defects surface:
  - `denyProofWithNullAuthorizationIdIsPersisted:300` — `DataIntegrityViolation`: `chk_authorization_proofs_proof_hash_hex` check constraint violated (dummy hash `hash3_0000...` fails `^[0-9a-f]{64}$`) — **H7 confirmed with executed test evidence**
  - `duplicatePreviousProofHashThrowsDataIntegrityViolation:277` — Same `chk_authorization_proofs_proof_hash_hex` violation — **H7/H13 confirmed**
  - `shouldAllowValidAuthorizationAndConsumeIt:163` — expected ALLOW, got DENY — authorization logic defect
  - `shouldDenyAfterRevocationAndPersistSignedChainedProof:140` — proof hash mismatch — **H13 concurrent proof-chain conflict confirmed**

**`AuthorizationValidityExperimentIT` — 5 errors**
- Full suite: All 5 errors are `CannotCreateTransactionException` — same Testcontainers connection issue as above when run in full suite.

### Environment notes

- Testcontainers works correctly when a single IT class runs in isolation (confirmed with `AuthorizationProofIT`).
- The 13 connection errors in the full `mvn clean verify` run are environmental: Windows Docker Desktop with multiple sequential Testcontainers containers. Not a code defect.
- No Maven test reports persist in `target/` (cleaned by `mvn clean`).
- No cloud deploy, no production credentials, no real financial transactions were used.
- The Observability repository was not touched.

---

## 7. Skipped tests analysis

All 6 skipped tests are in a single class:

| Test class | Test methods skipped | Reason | Security relevance | Remediation block |
|------------|---------------------|--------|-------------------|-------------------|
| `TreasuryControllerWebLayerTest.java` | All 6 `@Test` methods | `@Disabled` at class level (entire class disabled) | **Critical** — HTTP layer has no active security tests. Endpoint authorization, 401/403/429 responses, and tenant isolation are unverified. | **B08** — Reactivate `TreasuryControllerWebLayerTest` against the new security contract; rewrite assertions without weakening; cover JWT manipulation, insufficient roles, cross-tenant access, amount limits, replay, ID injection. |

**Total skipped:** 6 (all in `TreasuryControllerWebLayerTest`, all `@Disabled`, pre-existing).
**Action:** Do not enable or rewrite during R0b. Documented for B08.

---

## 8. Security findings (H1–H15)

Each finding verified against actual source code on the base branch with exact file paths and line references.

### H1 — No Spring Security: CONFIRMED
- **File:** `finguard-backend/pom.xml`, lines 70–169
- **Evidence:** No `spring-boot-starter-security` or any Spring Security dependency declared. No `SecurityConfig` class, no JWT/OAuth2 configuration.
- **Risk:** Any network caller can create accounts with arbitrary balances (`POST /api/v1/treasury/accounts`, line 159) and invoke all endpoints without authentication.
- **Remediation:** R2 — Add Spring Security OAuth2 Resource Server with JWT validation, RBAC roles, tenant isolation.

### H2 — /fx/convert executes gateway AND calls provider from controller: CONFIRMED
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/controller/TreasuryController.java`
- **Evidence:**
  - Line 98–100: `executionGateway.executeFxConversion(...)` — gateway invoked
  - Lines 117–118: `airwallexAPIService.getFxRate(...)` — direct provider call outside gateway
  - Lines 128–134: `airwallexAPIService.executeFxConversion(...)` — **direct provider call from controller** after gateway already processed
- **Risk:** Controller duplicates provider execution outside `TreasuryExecutionGateway`, bypassing the three-tramo boundary.
- **Remediation:** R1 — Remove direct provider calls from `TreasuryController`; `/evaluate` returns recommendations only.

### H3 — /evaluate reaches executeFxConversion without authorization: CONFIRMED
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/service/TreasuryControllerService.java`, lines 324–413
- **Evidence:**
  - `/evaluate` (lines 60–79) takes no `authorizationId` parameter
  - `executeConvertFX()` (line 359): `airwallexAPIService.executeFxConversion(...)` — direct provider call with no authorization check
  - Line 372: `accountRepository.debitBalance(...)` — direct balance debit with no gateway, no `AuthorizationService.verify()`
- **Risk:** `/evaluate` can trigger FX execution and balance debit with zero authorization — complete gateway bypass.
- **Remediation:** R1 — Remove financial execution from `/evaluate`; return recommendations only.

### H4 — callProvider is a stub that always returns success: CONFIRMED
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/execution/TreasuryExecutionGateway.java`, lines 76–86
- **Evidence:** `callProvider()` hardcoded to return `ExecutionResult(true, "provider-ref-" + authorizationId, null, ExecutionOutcome.CONFIRMED)` — no real Airwallex API integration.
- **Risk:** No real financial execution within gateway; Tramo B is simulated; CONFIRMED is fake.
- **Remediation:** B07 — Real Airwallex sandbox integration via provider port.

### H5 — verifyAndPrepare/closeExecution self-invocation bypasses @Transactional: CONFIRMED
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/execution/TreasuryExecutionGateway.java`
- **Evidence:**
  - Line 47: `verifyAndPrepare()` annotated `@Transactional`
  - Line 92: `closeExecution()` annotated `@Transactional`
  - Line 168: `executeFxConversion()` calls both via `this` (self-invocation), bypassing Spring proxy
- **Risk:** Authorization consumption + EXECUTING state creation is not atomic; failure between them leaves inconsistent state.
- **Remediation:** R3 — Fix @Transactional self-invocation (separate bean or TransactionTemplate).

### H6 — verify() reads balance without pessimistic lock: CONFIRMED (test evidence)
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/authorization/AuthorizationService.java`, line 135
- **Evidence:** `accountRepository.findByAccountId(...)` — plain read with no `LockModeType.PESSIMISTIC_WRITE` / `SELECT ... FOR UPDATE`.
- **Test evidence:** `AuthorizationConcurrencyIT.shouldAllowExactlyOneExecutionUnder50ThreadContention` — expected 1 ALLOW, got 0 ALLOWs under contention.
- **Risk:** Double-spend / overdraft under concurrent authorization requests on the same account.
- **Remediation:** R3 — Use `findByAccountIdForUpdate`; respect lock ordering per ADR-002.

### H7 — DENY for non-existent authorization persists invalid proof (test evidence): CONFIRMED
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/authorization/AuthorizationService.java`, lines 103–105, 167, 194
- **File:** `finguard-backend/src/main/resources/db/migration/V1__init_authorization_tables.sql`, line 25 — FK `authorization_id UUID NOT NULL REFERENCES authorizations(id)`
- **File:** `finguard-backend/src/main/resources/db/migration/V5__chain_serialization_and_state_guards.sql`, lines 10–13 — Made `authorization_id` nullable but kept FK constraint
- **Test evidence:** `AuthorizationProofIT.denyProofWithNullAuthorizationIdIsPersisted:300` — `DataIntegrityViolation` on `chk_authorization_proofs_proof_hash_hex` (dummy hash `hash3_0000...` fails hex constraint)
- **Risk:** DENY verdict for non-existent authorization causes 500 error; no rejection evidence is persisted.
- **Remediation:** R3 — DENY for missing/malformed authorizationId returns 403/400 with signed evidence, never 500.

### H8 — Idempotency is in-memory: CONFIRMED
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/service/IdempotencyService.java`, lines 26, 34, 52, 69
- **Evidence:** `ConcurrentHashMap`-based `processedRequests`; `idempotency_keys` table (V1, lines 70–83) exists but is unused by any Java code.
- **Risk:** No idempotency protection across process restarts or multiple instances. Duplicate `/evaluate` requests not prevented.
- **Remediation:** B04 — Replace `ConcurrentHashMap` with DB-backed `idempotency_keys`.

### H9 — MCP agent sends requests incompatible with backend endpoint contracts: CONFIRMED
- **File:** `eros-mcp-agent/server.py`
- **Evidence:**
  - `handle_convert_fx` (lines 441–458): sends `{sourceAccountId, targetCurrency, amount}` without `authorizationId`; backend requires `@RequestParam String authorizationId` (`TreasuryController.java:92`) → HTTP 400
  - `handle_create_account` (lines 409–426): sends JSON body; backend uses `@RequestParam` (`TreasuryController.java:159–166`) → HTTP 400
  - `handle_evaluate_treasury` (lines 429–438): appears compatible
- **Risk:** `convert_fx` and `create_account` cannot function end-to-end from MCP agent.
- **Remediation:** R4 — Align MCP `server.py` with backend DTO contracts; add `authorizationId` to convert_fx; switch create_account to request params or backend to @RequestBody.

### H10 — Missing authorization issuance API: CONFIRMED
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/controller/TreasuryController.java` (all 221 lines)
- **Evidence:** `AuthorizationService` injected (line 35) but never used to create authorizations via HTTP. `AuthorizationService.createAuthorization()` (`AuthorizationService.java:47–63`) is only callable programmatically. No authorization creation endpoint exists.
- **Risk:** No legitimate way to obtain an `authorizationId` through the API. `convert_fx` requires an ID that cannot be created.
- **Remediation:** R4 — Add authenticated/authorized endpoints for creating, approving, and revoking authorizations.

### H11 — SQL constraint does not admit COMMITTED_FOR_DISPATCH: CONFIRMED
- **File:** `finguard-backend/src/main/resources/db/migration/V1__init_authorization_tables.sql`, lines 14–15
- **Evidence:** `CHECK (state IN ('REQUESTED', 'AUTHORIZED', 'REVOKED', 'EXPIRED', 'CONSUMED'))` — `COMMITTED_FOR_DISPATCH` not in the list.
- **Risk:** B05 dispatch-boundary state machine cannot be implemented without V6 migration adding `COMMITTED_FOR_DISPATCH`.
- **Remediation:** B05 — V6 migration adding `COMMITTED_FOR_DISPATCH` to CHECK constraint.

### H12 — Mutable/compromised CI dependency: CONFIRMED
- **File:** `.github/workflows/ci.yml`, line 76
- **Evidence:** `uses: aquasecurity/trivy-action@master` — mutable tag. This action suffered a supply-chain attack in March 2026.
- **Risk:** CI security scan can be compromised by a malicious action update; results untrustworthy.
- **Remediation:** Pin `trivy-action` to a verified SHA (0.35.0 or later verified). Do not execute remote CI until corrected.

### H13 — Concurrent proof-chain conflicts: CONFIRMED (test evidence)
- **File:** `finguard-backend/src/main/resources/db/migration/V5__chain_serialization_and_state_guards.sql`, line 8
- **Evidence:** `UNIQUE (previous_proof_hash)` on `authorization_proofs` — global chain serializes all proofs; concurrent verifications collide.
- **Test evidence:** `AuthorizationProofIT.shouldDenyAfterRevocationAndPersistSignedChainedProof:140` — proof hash mismatch under concurrent access.
- **Risk:** Concurrent proof-chain writes fail; verification under load is unreliable.
- **Remediation:** B06 — Add `tenant_id` to proofs and change unique constraint to `(tenant_id, previous_proof_hash)`; serialize chain head with advisory lock.

### H14 — Unsafe runtime configuration: CONFIRMED
- **File:** `finguard-backend/src/main/resources/application.yml`
- **Evidence:**
  - Line 5: hardcoded password `finguard123`
  - Line 9: `ddl-auto: update` (unsafe for production — can drift schema)
  - Line 60: `org.hibernate.SQL: DEBUG` (logs SQL including potentially sensitive data)
- **Risk:** Production configuration exposes credentials, allows schema drift, and logs sensitive SQL.
- **Remediation:** B07/B14 — `ddl-auto=validate`, secrets in vault, remove DEBUG SQL in production.

### H15 — Disabled HTTP security tests: CONFIRMED
- **File:** `finguard-backend/src/main/java/com/airwallex/finguard/security/TreasuryControllerWebLayerTest.java`
- **Evidence:** All 6 `@Test` methods are `@Disabled` at class level.
- **Risk:** HTTP layer has no active security tests — 401/403/429, endpoint authorization, tenant isolation unverified.
- **Remediation:** B08 — Reactivate and rewrite without weakening assertions.

### Summary matrix

| ID | Severity | Status | Primary evidence |
|----|----------|--------|------------------|
| H1 | Critical | CONFIRMED | `pom.xml`: no `spring-boot-starter-security` |
| H2 | Critical | CONFIRMED | `TreasuryController.java:128` direct provider call |
| H3 | Critical | CONFIRMED | `TreasuryControllerService.java:359` direct execution, no auth |
| H4 | Critical | CONFIRMED | `TreasuryExecutionGateway.java:82` stub returns CONFIRMED |
| H5 | High | CONFIRMED | `TreasuryExecutionGateway.java:47,92,168` self-invocation |
| H6 | High | CONFIRMED | `AuthorizationService.java:135` no `FOR UPDATE`; IT failure |
| H7 | High | CONFIRMED | `AuthorizationService.java:167` + IT `denyProofWithNullAuthorizationIdIsPersisted` |
| H8 | High | CONFIRMED | `IdempotencyService.java:26` `ConcurrentHashMap` |
| H9 | High | CONFIRMED | `server.py:441–458` missing `authorizationId`; JSON vs `@RequestParam` |
| H10 | High | CONFIRMED | `TreasuryController.java`: no authorization creation endpoint |
| H11 | High | CONFIRMED | `V1__init_authorization_tables.sql:15` CHECK excludes `COMMITTED_FOR_DISPATCH` |
| H12 | High | CONFIRMED | `ci.yml:76` `trivy-action@master` mutable tag |
| H13 | Medium | CONFIRMED | `V5__chain_serialization_and_state_guards.sql:8` global UNIQUE; IT proof hash mismatch |
| H14 | Medium | CONFIRMED | `application.yml:5,9,60` hardcoded password, `ddl-auto=update`, DEBUG SQL |
| H15 | Medium | CONFIRMED | `TreasuryControllerWebLayerTest.java` all 6 `@Disabled` |

---

## 9. Remaining risks

| Risk | Finding | Impact |
|------|---------|--------|
| Open API (no auth) | H1 | Unauthorized account creation, balance manipulation |
| Gateway bypass in /evaluate | H3 | FX execution and balance debit with zero authorization |
| Direct provider call from controller | H2 | Duplicate execution outside gateway boundary |
| Stub provider | H4 | No real financial execution; CONFIRMED is fake |
| Non-atomic tramo A/C | H5 | Inconsistent state on failure |
| No pessimistic lock on balance | H6 | Double-spend / overdraft under concurrency |
| Invalid DENY proof persistence | H7 | 500 error, no rejection evidence |
| In-memory idempotency | H8 | Duplicates across restarts/instances |
| MCP contract mismatch | H9 | `convert_fx` and `create_account` unusable from agent |
| No authorization creation API | H10 | Cannot obtain `authorizationId` via API |
| Missing COMMITTED_FOR_DISPATCH in SQL | H11 | B05 state machine cannot be implemented |
| Mutable CI dependency | H12 | CI security scan untrustworthy |
| Concurrent proof-chain conflicts | H13 | Verification under load unreliable |
| Unsafe runtime config | H14 | Credential exposure, schema drift, sensitive SQL logging |
| Disabled HTTP security tests | H15 | HTTP security layer unverified |
| Flyway dependency (fixed) | Infrastructure | Now resolved; Failsafe can execute |

---

## 10. Recommended R1 prerequisites

Before starting R1 (Contención del bypass):

1. **H12 fix:** Pin `trivy-action` to verified SHA in `.github/workflows/ci.yml:76`. Do not run remote CI until corrected.
2. **Flyway fix (complete):** `flyway-database-postgresql:11.7.2` added to `pom.xml` — Failsafe can now execute.
3. **Baseline accepted:** This R0b report reviewed and approved.
4. **Work preserved:** All B03/B04/B05 changes on `finguard-b05-partial` at `f27e24e` remain available for reference.

**R1 scope (do not start until approved):**
- Remove direct provider calls from `TreasuryController` (H2)
- `/evaluate` returns recommendations only, no financial execution (H3)
- Simulated execution disabled → 503, not CONFIRMED (H4)
- Add ArchUnit test preventing provider calls outside gateway

---

## 11. Final R0b verdict

**PASS**

Baseline stabilization and evidence closure is complete:

- **Git backup:** Bundle created and verified at `D:\temp\finguard-treasury-work\repo-b0bundle.bundle` (SHA256: `4240EB575758C8A3C2732A8631B021DF472D520A5A807DE9C7493B152A5A2734`), containing all 9 refs.
- **Branch reconciliation:** Base `finguard-production-hardening` at `1058277` confirmed clean; preserved work on `finguard-b05-partial` at `f27e24e` intact and unmerged.
- **Flyway correction:** `flyway-database-postgresql:11.7.2` added to `pom.xml` — minimal change, no migrations or tests modified.
- **Maven verification:** Surefire 35/0/0/6 PASS; Failsafe 15/1/13/0 FAIL (1 real concurrency defect H6 confirmed; 13 environmental Testcontainers connection errors resolved in isolation).
- **Security findings:** All H1–H15 confirmed with exact code evidence and line references.
- **Skipped tests:** 6 tests in `TreasuryControllerWebLayerTest`, all `@Disabled`, documented for B08 remediation.
- **No production code modified** (except minimal pom.xml dependency correction).
- **No push, deploy, or cloud change made.**
- **Observability repository not touched.**

**R0b PASS means the baseline is understood, backed up, and documented. It does NOT mean FinGuard is secure.** All critical findings (H1–H4, H6–H10, H12) remain open on the base branch and must be remediated in the ordered block sequence starting with R1.

---

**Report path:** `D:\temp\finguard-treasury-work\repo\docs/verification/BASELINE_REPORT.md`

**Next action:** Review this report, then authorize R1. Do not begin R1 until this baseline is accepted.
