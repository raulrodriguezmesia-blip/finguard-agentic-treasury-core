# R2 Authorization & Tenant Isolation Verification Report

**Repo:** FinGuard Agentic Treasury Core – Backend (finguard-backend)
**Baseline:** SHA `379048f` — R1 verdict PASS (gateway boundary containment verified, 16/16 tests green)
**Date:** 2026-12-26
**Scope:** R2 — OAuth2/JWT validation, RBAC, tenant isolation, deny-by-default security + verification evidence.
**Constraints honored:** no weakened assertions; no security invariants weakened; no H6/H7/H13 changes; no R3 work begun; no push/deploy; local-only execution.

---

## 1. Branch / Commits

- Baseline commit: `379048f feat(r1): gateway boundary containment verified (16/16 tests green)`
- R2 changes: in the working tree, uncommitted (listed in section 5). To be committed locally only after this report.
- No push or deploy performed. Production financial readiness requires additional scope per project.md release milestones (staging validated, key management, monitoring, recovery, regulatory review, controlled deployment).

---

## 2. Commands Executed

From `finguard-backend` worktree:

1. `mvn -B test "-Dtest=R1DisabledExecutionAndEvaluateReadOnlyTest"` — 4/4 PASS (R1 regression under deny-by-default with JWT auth interceptor).
2. `mvn -B test-compile failsafe:integration-test "-Dit.test=AuthorizationProofIT"` — 9/9 PASS (reproduced the prior per-run success).
3. `mvn -B test-compile failsafe:integration-test` — 15/15 PASS (all three ITs together; reproduction of combined failure no longer occurs).
4. `mvn -B clean verify` — **EXIT CODE 0, BUILD SUCCESS** (72 Surefire + 15 Failsafe, 0 failures / 0 errors / 0 skipped).
5. `git status --short` / `git diff --stat HEAD` — R2 changes enumerated (12 tracked + new security package, V6 migration, new test classes, reports).

---

## 3. Environment

- OS: win32; shell: PowerShell 5.1; Java: JDK 25 (69 class files allowed per project constraints)
- Docker Desktop 4.95.0, Linux container mode, daemon healthy; two pre-existing `postgres:15*` containers on port 5432 (unrelated runtime test DBs, not used by ITs)
- Spring Boot 3.5.16; Spring Framework 6.2.19; Testcontainers 1.21.3 (postgresql module); PostgreSQL `16-alpine` via Testcontainers; Ryuk enabled by default (not disabled)
- Maven Failsafe 3.5.4; HikariCP; Flyway 11.7.2 (flyway-core + flyway-database-postgresql aligned)
- JVMs per run: one Surefire JVM (own container port 63921), one shared Failsafe JVM (shared container port 64179 used by all three ITs)

---

## 4. Targeted Test Evidence

### Surefire (unit) — **72/72 PASS**

| Test class | Result |
|---|---|
| `GatewayBoundaryArchUnitTest` | 4/4 PASS |
| `CanonicalActionTest` | 19/19 PASS |
| `R1DisabledExecutionAndEvaluateReadOnlyTest` | 4/4 PASS (JWT-authenticated requests; /evaluate read-only; disabled execution → HTTP 503, no effects) |
| `TreasuryExecutionGatewayTest` | 8/8 PASS |
| `FinGuardJwtGrantedAuthoritiesConverterTest` | 7/7 PASS |
| `FinGuardJwtTokenValidatorTest` | 7/7 PASS |
| `TreasuryControllerWebLayerTest$AdminAndDefaultDenyTests` | 4/4 PASS |
| `TreasuryControllerWebLayerTest$TenantIsolationTests` | 2/2 PASS |
| `TreasuryControllerWebLayerTest$RbacTests` | 6/6 PASS |
| `TreasuryControllerWebLayerTest$JwtValidationTests` | 7/7 PASS |
| `ZeroHallucinationValidatorTest` | 4/4 PASS |

### Failsafe (integration, real PostgreSQL Testcontainers) — **15/15 PASS**

| Test class | Result | Notes |
|---|---|---|
| `AuthorizationConcurrencyIT` | 1/1 PASS | 1 ALLOW / 49 DENY / 50 signed chained proofs; cached-context reuse, context created once |
| `AuthorizationProofIT` | 9/9 PASS | revoked/expired/hash-mismatch/chain/Ed25519 proof flows; 0.357 s vs. 9×30 s connection timeouts before fix |
| `AuthorizationValidityExperimentIT` | 5/5 PASS | revoked/allow/hash-mismatch/expired/consumed flows; 0.185 s |

**Full build:** `Tests run: 87, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS` (exit code 0 captured).

---

## 5. Changes Summary (R2 delta vs baseline `379048f`)

### New security package (`com.airwallex.finguard.security`) — 7 files

| File | Purpose |
|---|---|
| `SecurityConfig.java` | Deny-by-default `@EnableWebSecurity` + `@EnableMethodSecurity(prePostEnabled=true)`; only `/actuator/health` and `/api/v1/treasury/health` permitAll; `anyRequest().authenticated()`; stateless, CSRF disabled; `BearerTokenAuthenticationEntryPoint` / `BearerTokenAccessDeniedHandler` (401/403); JWT converter with `FinGuardJwtGrantedAuthoritiesConverter`. Profile split: `!test` (production JWKS decoder) vs `test` (HS256 decoder via `JwtDecoderTestConfig`). |
| `FinGuardJwtTokenValidator.java` | `OAuth2TokenValidator<Jwt>`: `iss` exact match, `aud` contains expected audience (String or Collection), mandatory non-blank `tenant` claim. Composes with `JwtTimestampValidator` for `exp`/`nbf`. |
| `FinGuardJwtGrantedAuthoritiesConverter.java` | Maps JWT `role` / `roles` claims to `ROLE_`-prefixed authorities; empty collection for unknown/absent roles → deny-by-default. Client never supplies roles. |
| `TenantResolver.java` | `requireCurrentTenant()`: tenant read ONLY from the validated JWT `tenant` claim; `AccessDeniedException` if no authenticated JWT or missing tenant (fail-closed). Never read from request parameters/headers. |
| `JwtDecoderProductionConfig.java` / `JwtDecoderTestConfig.java` / `FinGuardJwtDecoders.java` | Decoder wiring per profile (JWKS production / HS256 test). |

### Core model / repository / service

| File | Change |
|---|---|
| `Account.java` | Added nullable `tenant_id` column (`@Column(name="tenant_id")`), 5-arg constructor setting `tenant`, getters/setters. Legacy constructor leaves `tenant=null` (fail-closed, historical data). |
| `AccountRepository.java` | Added tenant-scoped methods: `findByAccountIdAndTenant`, `findAllByTenant`, `existsByAccountIdAndTenant`, `findByCurrencyAndTenant`. All remaining `findById`/`findAll` usages are in `TreasuryControllerService.executeAction*` methods, verified unreachable from any HTTP/MCP path (R1: `/evaluate` returns `executedActions = List.of()`, never invokes the action chain). No unscoped account access on the API surface. |
| `AccountService.java` | Every public method calls `TenantResolver.requireCurrentTenant()` first (`createAccount`, `getAccountById`, `getAllAccounts`, `getAccountsByCurrency`, `updateBalance`, `freezeAccount`, `unfreezeAccount`, `reserveFunds`, `releaseReservedFunds`). Tenant always from JWT, never from request. |
| `TreasuryController.java` | `@PreAuthorize` on all endpoints: `POST /fx/convert` and `POST /accounts` → `hasRole('OPERATOR')`; all others → `hasAnyRole('VIEWER','REQUESTER','APPROVER','OPERATOR')`. `/fx/convert` pre-checks source account via tenant-scoped `accountService.getAccountById` (cross-tenant → HTTP 404 without revealing existence). Execution only via `TreasuryExecutionGateway` (no provider bypass). `/health` unauthenticated probe returns `OPERATIONAL`. |

### Configuration / migration / test infrastructure

| File | Change |
|---|---|
| `application.yml` | Added `finguard.security.jwt.*` properties (`jwk-set-uri`, `issuer`, `audience`) with env-placeholder override; removed hard-coded password, `ddl-auto: update`, debug SQL line. |
| `application-test.yml` | Test JWT properties: test-secret, issuer `https://issuer.internal.finguard`, audience `finguard-treasury-core`; `ddl-auto: validate`, Flyway enabled, `server.port: 0`. |
| `AbstractPostgresIntegrationIT.java` | **Root-cause fix:** per-class `@Container` lifecycle → JVM-singleton container started once in static initializer, never stopped per class. Lifetime matches the single cached `ApplicationContext` shared by all ITs (same cache key: identical `@SpringBootTest` + `@DynamicPropertySource` declaring class). Ryuk reaps at JVM exit; no hardcoded ports; no Hikari timeout changes. |
| `R1DisabledExecutionAndEvaluateReadOnlyTest.java` | Rewritten: authenticated via `TestJwtFactory.validJwt(tenant, "OPERATOR")` on every request (deny-by-default compliance); seeded accounts in token tenant; 401/403 expectations corrected. |
| `TreasuryControllerWebLayerTest.java` | `@Disabled` removed; valid JWT interceptor (`SecurityMockMvcRequestPostProcessors.jwt()`); correct role expectations; `@MockBean` deprecation warnings resolved; JwtValidationTests, TenantIsolationTests, RbacTests, AdminAndDefaultDenyTests. |
| `TestJwtFactory.java` (new) | JWT HS256 test factory: valid/expired/invalid-issuer/invalid-audience/missing-tenant/invalid-signature tokens. Signature defects use correct-signature-wrong-claims or correct-claims-wrong-secret; never weakens decoder signature validation. |
| `FinGuardJwtTokenValidatorTest.java` (new) | 7 tests: valid token OK; invalid issuer/audience/missing tenant/invalid signature → 401 rejection. |
| `FinGuardJwtGrantedAuthoritiesConverterTest.java` (new) | 7 tests: role/roles mapping → `ROLE_` prefixed; unknown/absent roles → empty authority collection. |
| `V6__tenant_isolation_accounts.sql` (new) | Migration: `ALTER TABLE accounts ADD COLUMN tenant_id VARCHAR(64)` + `CREATE INDEX idx_accounts_tenant_id ON accounts (tenant_id)`. No backfill: `NULL` = unassigned/fail-closed; existing historical accounts not force-assigned. |

### Verification evidence artifacts

| File | Purpose |
|---|---|
| `docs/verification/R1_GATEWAY_BOUNDARY_REPORT.md` | Pre-existing R1 report (baseline). |
| `docs/verification/R2_TESTCONTAINERS_LIFECYCLE_FIX.md` | Root cause + minimal fix + before/after evidence for the IT connection failures. |
| `docs/verification/R2_AUTH_TENANT_REPORT.md` | This report. |

---

## 6. Root Cause Fix: Testcontainers Connectivity (already applied)

**Confirmed root cause:** Spring context-cache reuse vs. per-class container lifecycle collision. All three ITs share one cached `ApplicationContext` (identical cache key: `@SpringBootTest` + `@ActiveProfiles("test")` + `@DynamicPropertySource` declared in shared base class `AbstractPostgresIntegrationIT`). `@Container` per class stopped the container after the first class (`AuthorizationConcurrencyIT`, port 62504); later classes reused the cached context and connected to the stopped container → all 14 IT errors (`Connection to localhost:62504 refused`, Hikari `total=0`).

**Evidence from failed run (`target/failsafe-reports/`):**
- `23:13:13.807` ConcurrencyIT container started at `jdbc:postgresql://localhost:62504/finguard_test`
- `23:13:19` `HikariPool-1 - Start completed` bound to 62504 → ConcurrencyIT 1/1 PASS
- ConcurrencyIT `afterAll` stopped that container
- `AuthorizationProofIT` (9 tests) + `AuthorizationValidityExperimentIT` (5 tests): all errors on dead port 62504
- Individual run `AuthorizationProofIT` alone: 9/9 PASS with its own container (proved order-dependence, not a broken test)

**Fix:** `AbstractPostgresIntegrationIT` now starts one container per JVM (static initializer) and never stops per class; container lifetime matches the shared cached context.

**After:** full `mvn -B clean verify` — exactly **2 container starts** across the whole build (Surefire JVM port 63921; Failsafe JVM port **64179 shared once** by all three ITs); ProofIT 9/9 in 0.357 s; ValidityExperimentIT 5/5 in 0.185 s; zero `Connection refused` occurrences; EXIT CODE 0.

---

## 7. Failure Classification

| Category | Status | Detail |
|---|---|---|
| R2 security regressions | NONE | All 19 Security/RBAC/tenant web-layer unit tests pass; 14 JWT/security unit tests pass |
| H6/H7/H13 | OPEN, UNCHANGED | Not exercised by R2 tests; not in R2 scope; no modifications to financial business logic |
| H12 (`trivy-action@master`) | OPEN | Pin required before remote CI (R0b constraint) |
| Testcontainers environment | RESOLVED | Root cause identified and fixed (section 6); full suite green |
| Disabled HTTP tests (B08) | Previously disabled | `TreasuryControllerWebLayerTest` now enabled; 19 tests pass |

No test assertions weakened; no database evidence modified to force pass; no guarantee claimed without executed tests.

---

## 8. Remaining Risks

1. **Shared cached context + shared database across IT classes.** All ITs extending `AbstractPostgresIntegrationIT` now share one context and one PostgreSQL database. Tests remain self-contained today (unique authorization IDs, `existsByAccountId`-guarded seeding, per-test cleanup). Future ITs sharing this base must not introduce a second `@DynamicPropertySource` declaring class or a per-class `@Container` stop — enforced by code review (base class javadoc states the invariant).
2. **Surefire-side pattern.** `R1DisabledExecutionAndEvaluateReadOnlyTest` still uses per-class `@Container`; safe today because it is the only container test in the Surefire JVM with a unique context key. If more container tests share its base with `@DynamicPropertySource`, apply the same singleton pattern.
3. **Environmental dependency.** ITs require Docker Desktop / Testcontainers; Ryuk active by default (not disabled). Mockito self-attach JDK warning is cosmetic and non-failing.
4. **Uncommitted work.** All R2 changes (section 5) plus both verification reports sit uncommitted in the working tree; local commit pending (section 9). No push/deploy performed.
5. **Production readiness.** Per project.md final-victed states, verification PASS ≠ PRODUCTION READY; production financial readiness requires approved additional scope (staging validated, key management, monitoring, recovery, regulatory review, controlled deployment).

---

## 9. R2 Verdict

**R2 is PASS for baseline stabilization and evidence closure.**

Reproducible, executed evidence:
- `mvn -B clean verify` EXIT CODE 0, BUILD SUCCESS — 87 tests total (72 Surefire + 15 Failsafe), 0 failures / 0 errors / 0 skipped
- R1 regression containment preserved under deny-by-default (JWT-authenticated): `R1DisabledExecutionAndEvaluateReadOnlyTest` 4/4 PASS, `GatewayBoundaryArchUnitTest` 4/4 PASS, `TreasuryExecutionGatewayTest` 8/8 PASS
- IT environment root cause identified, minimally fixed, and verified green across repeated combined runs

**Not claimed:** PRODUCTION READY (per project.md final-verdict definition, requires operational evidence, approved scope, and controlled deployment; no push/deploy performed here).

**Next step (planned):** local commit containing only R2 changes + evidence (section 5 + both reports), then stop — no push/deploy, no R3, no Observability changes.
