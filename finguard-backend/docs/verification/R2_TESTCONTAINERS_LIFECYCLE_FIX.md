# R2 — Testcontainers Lifecycle Fix Report

**Repo:** FinGuard Agentic Treasury Core – Backend (finguard-backend)
**Date:** 2026-12-25/26
**Scope:** Integration-test PostgreSQL connection failures in the Failsafe phase (`mvn -B clean verify`).
**Constraints honored:** no weakened assertions, no security changes, no financial business logic modified, no R3 work begun, no push/deploy.

---

## 1. Confirmed root cause

**Spring context cache reuse vs per-class container lifecycle collision.**

All three integration tests extend `AbstractPostgresIntegrationIT`:

| Test class | Tests | Role |
|---|---|---|
| `AuthorizationConcurrencyIT` | 1 | first class (alphabetical/filesystem order) |
| `AuthorizationProofIT` | 9 | second |
| `AuthorizationValidityExperimentIT` | 5 | third |

The base class declared the PostgreSQL container **per class** (`@Testcontainers` + `@Container` on a static field → Testcontainers JUnit Jupiter starts it in `beforeAll` and **stops it in `afterAll`**) **and** the `@DynamicPropertySource` in the **same base class** — the declaring class shared by all three tests.

Because `@SpringBootTest` + `@ActiveProfiles("test")` + the `@DynamicPropertySource` **declaring class** (`AbstractPostgresIntegrationIT`) are identical for all three classes, Spring (Framework 6.2.19 / Boot 3.5.16) produces **one cached `ApplicationContext`** shared by all three ITs. The cached context's Hikari pool was built with the **first** class's container port; when that class's `afterAll` stopped its container, the two later classes reused the cached context and connected to a **stopped container** → `Connection refused`, `HikariPool-1 total=0`.

Chronological evidence from the failing run (`target/failsafe-reports/`):

1. `23:13:13.807` `AuthorizationConcurrencyIT` — `Container is started (JDBC URL: jdbc:postgresql://localhost:62504/finguard_test)`
2. `23:13:19` Spring context created for ConcurrencyIT: `HikariPool-1 - Start completed` bound to **localhost:62504** → ConcurrencyIT **PASSED 1/1**
3. ConcurrencyIT `afterAll` stopped that container.
4. `AuthorizationProofIT` (9 tests) and `AuthorizationValidityExperimentIT` (5 tests) all failed: `Caused by: org.postgresql.util.PSQLException: Connection to localhost:62504 refused` — **the dead port of ConcurrencyIT's stopped container**, not their own restarted containers (each restart lands on a new random port that nothing references anymore).

This also explains the historical "flaky Hikari port race (container 58975 vs target 58699)" — it was never a port race; it is **deterministic order-dependent context reuse**. Individual runs passed because the single class created its own context first.

## 2. Modified files (minimal fix — 1 file)

`finguard-backend/src/test/java/com/airwallex/finguard/authorization/AbstractPostgresIntegrationIT.java`

- Removed `@Testcontainers` / `@Container` per-class lifecycle.
- Converted the static container field to a **JVM-singleton** started once in a static initializer, **never stopped per class**.
- Kept `@DynamicPropertySource` unchanged (same declaring class → same shared cached context; its lifetime now matches the container).

Rationale: the shared container's lifetime now matches the shared cached context — exactly what the cached-context design requires. Ryuk stays enabled (default) and reaps the container at JVM exit; no hardcoded ports; no Hikari timeout changes; no test-logic changes in any `*IT` class.

Untouched on purpose: `R1DisabledExecutionAndEvaluateReadOnlyTest` (Surefire JVM) declares its own `@DynamicPropertySource` in its own class → unique context key; it is the only container-using test in the Surefire JVM and runs green.

## 3. Before / after evidence

**Before** (`mvn -B clean verify`, 2026-12-25 23:13–23:20):
- Failsafe: **Tests run: 15, Failures: 0, Errors: 14, Skipped: 0**
  - `AuthorizationConcurrencyIT` 1/1 pass; `AuthorizationProofIT` 9 errors; `AuthorizationValidityExperimentIT` 5 errors
  - All 14 errors: `Unable to acquire JDBC Connection … (total=0, active=0, idle=0, waiting=0)` → `Connection to localhost:62504 refused`
- `BUILD FAILURE` at `maven-failsafe-plugin:3.5.4:verify`.

**Individual run before fix** (`failsafe:integration-test -Dit.test=AuthorizationProofIT`): **9/9 PASS** with its own container (port 57467) — proving order-dependence, not a broken test.

**After** (`mvn -B clean verify`, EXIT CODE 0):
- Surefire: **Tests run: 72, Failures: 0, Errors: 0, Skipped: 0**
- Failsafe: **Tests run: 15, Failures: 0, Errors: 0, Skipped: 0**
  - `AuthorizationConcurrencyIT` 1/1 in 13.19 s (container start + context creation)
  - `AuthorizationProofIT` 9/9 in **0.357 s** (cached context reuse against live shared container; previously 9×30 s connection timeouts)
  - `AuthorizationValidityExperimentIT` 5/5 in **0.185 s**
- `BUILD SUCCESS`, jar repackaged.

Container lifecycle after fix (full verify log): exactly **2 container starts** for the whole build — Surefire JVM port 63921 (R1 test, 23:36:43) and Failsafe JVM port **64179 shared once** (23:37:03) used by all three IT classes. Zero `Connection refused` occurrences.

## 4. Commands executed

```
mvn -B test-compile failsafe:integration-test "-Dit.test=AuthorizationProofIT"   # 9/9 PASS (individual, before fix)
mvn -B test-compile failsafe:integration-test                                      # 15/15 PASS after fix (all ITs together)
mvn -B clean verify                                                               # EXIT CODE 0; 72 surefire + 15 failsafe, 0 skipped
```

Reproduction of the failure mode was taken from the pre-fix `mvn -B clean verify` (report files preserved under `target/failsafe-reports/` of that run: `AuthorizationProofIT.txt` line 79 etc.).

## 5. Test results (final)

| Phase | Tests | Failures | Errors | Skipped | Result |
|---|---|---|---|---|---|
| Surefire (unit) | 72 | 0 | 0 | 0 | PASS |
| Failsafe (integration) | 15 | 0 | 0 | 0 | PASS |
| Total | 87 | 0 | 0 | 0 | **BUILD SUCCESS (exit 0)** |

Notable suites green in this run: `GatewayBoundaryArchUnitTest` 4, `CanonicalActionTest` 19, `R1DisabledExecutionAndEvaluateReadOnlyTest` 4 (JWT-authenticated), `TreasuryExecutionGatewayTest` 8, `FinGuardJwtGrantedAuthoritiesConverterTest` 7, `FinGuardJwtTokenValidatorTest` 7, `TreasuryControllerWebLayerTest` nested classes 19, `ZeroHallucinationValidatorTest` 4.

## 6. Remaining risks

1. **Shared context + shared DB across IT classes.** All three ITs now share one Spring context and one PostgreSQL database. Tests remain self-contained today (unique authorization IDs, `existsByAccountId`-guarded seeding, per-test cleanup), but a future IT class that assumes a pristine DB or adds a second `@DynamicPropertySource` declaring class must re-check this invariant.
2. **Convention risk.** If a future IT introduces its own `@Container` with per-class stop while sharing this cached context, the failure returns. The base class javadoc states the invariant; enforce by review.
3. **Surefire-side pattern.** `R1DisabledExecutionAndEvaluateReadOnlyTest` still uses per-class `@Container`; safe today because it is the only container test in the Surefire JVM with a unique context key. If more container tests are added to Surefire sharing a base with `@DynamicPropertySource`, apply the same singleton pattern there.
4. **Environmental dependencies.** ITs require Docker Desktop (Testcontainers); `Ryuk` active by default (not disabled). Mockito self-attach JDK warning remains (cosmetic, non-failing).
5. **Uncommitted work.** This fix sits in the working tree together with the ongoing R2 changes (tenant isolation, JWT security tests). Local commit of R2 changes + evidence is still pending per the R2 plan; **no push/deploy performed**.
6. **Unrelated open items** (unchanged by this fix): H12 `trivy-action@master` pinning required before remote CI; no R3 work started.
