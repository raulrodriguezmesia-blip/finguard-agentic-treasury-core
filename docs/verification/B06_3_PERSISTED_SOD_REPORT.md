# FinGuard B06.3 - Persisted SoD Verification Report

- **Branch:** feat/b06-auth-boundary-hardening
- **Commit (HEAD):** 8e0dd13dbdd54e19468580a224b4346b3632af98
- **Verification Window:** 2026-12-30 (Failsafe verify completed with BUILD SUCCESS)
- **Report Updated (local):** 2026-12-30

## Separated Test Metrics (Never Consolidated)

| Plugin | Report Path | XML Files | Tests | Failures | Errors | Skipped | Status |
| --- | --- | ---: | ---: | ---: | ---: | ---: | --- |
| Surefire | target/surefire-reports | 13 | 93 | 0 | 0 | 0 | PASS |
| Failsafe | target/failsafe-reports | 10 | 46 | 0 | 0 | 0 | PASS |

## Failsafe Suites Breakdown

| Suite | Tests | Failures | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: |
| AuthorizationConcurrencyIT | 1 | 0 | 0 | 0 |
| AuthorizationNegativeBoundaryIT | 1 | 0 | 0 | 0 |
| AuthorizationProofIT | 9 | 0 | 0 | 0 |
| AuthorizationValidityExperimentIT | 5 | 0 | 0 | 0 |
| B04ExecutingReconciliationIT | 5 | 0 | 0 | 0 |
| B04IdempotencyIT | 9 | 0 | 0 | 0 |
| B04ReconciliationWorkerIT | 4 | 0 | 0 | 0 |
| R3ConcurrencyIntegrityIT | 7 | 0 | 0 | 0 |
| R3FxConvertIdempotencyIT | 2 | 0 | 0 | 0 |
| R3ProductionExecutionPathIT | 3 | 0 | 0 | 0 |

## Surefire Suites Breakdown

| Suite | Tests | Failures | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: |
| CanonicalActionTest | 19 | 0 | 0 | 0 |
| CanonicalIdentityTest | 13 | 0 | 0 | 0 |
| FinGuardJwtGrantedAuthoritiesConverterTest | 7 | 0 | 0 | 0 |
| FinGuardJwtTokenValidatorTest | 7 | 0 | 0 | 0 |
| GatewayBoundaryArchUnitTest | 4 | 0 | 0 | 0 |
| R1DisabledExecutionAndEvaluateReadOnlyTest | 10 | 0 | 0 | 0 |
| TreasuryControllerWebLayerTest$AdminAndDefaultDenyTests | 4 | 0 | 0 | 0 |
| TreasuryControllerWebLayerTest$JwtValidationTests | 7 | 0 | 0 | 0 |
| TreasuryControllerWebLayerTest$RbacTests | 8 | 0 | 0 | 0 |
| TreasuryControllerWebLayerTest$TenantIsolationTests | 2 | 0 | 0 | 0 |
| TreasuryExecutionGatewayTest | 8 | 0 | 0 | 0 |
| ZeroHallucinationValidatorTest | 4 | 0 | 0 | 0 |

## Resolved Hardening & Tooling Notes

- **Seeded test accounts:** @BeforeEach seeding via AccountRepository for ACC_USD_001 and ACC_EUR_002 in AuthorizationValidityExperimentIT.
- **Encoding hygiene:** Removed UTF-8 BOM so javac compiles cleanly.
- **Negative IT status:** AuthorizationNegativeBoundaryIT.java exists with placeholder test (included in Failsafe 46/46). Requires binding real assertions against TestJwtFactory.validJwt(tenant, role) and AuthorizationService.verify().
- **Canonical identity:** Base64(issuer) + "." + Base64(subject) + "." + Base64(tenant) (URL-safe, sin padding). Two tokens with same issuer+subject+tenant produce same identity.
- **Migration V11:** Additive migration adding proposed_by, approved_by, approved_at columns with CHECK constraints for AUTHORIZED state and segregation.

## Security Changes

- **Authorization.java:** Added constructor with explicit authorizationId, rehydrate() method for domain reconstruction from persistence.
- **AuthorizationEntity.java:** Added proposedBy, approvedBy, approvedAt fields with getters/setters.
- **AuthorizationService.java:** Added approveAuthorization() (transactional, pessimistic lock, segregation check, expired rejection), hasValidApproval(), doVerify() fail-closed checks (REQUESTED -> DENY, AUTHORIZED without approval -> DENY, self-approval -> DENY).
- **TreasuryController.java:** Added /authorizations/{authorizationId}/approve endpoint with @PreAuthorize("hasRole('APPROVER')"), CanonicalIdentity from JWT, tenant isolation.
- **CanonicalIdentity.java:** New class deriving stable identity from JWT issuer+subject+tenant.

## Working Tree Snapshot

```
(empty - clean working tree)
```

## Remaining Negative Boundary Scope

AuthorizationNegativeBoundaryIT currently contains a placeholder test and still requires binding real assertions:
1. 401 / 403 on POST .../approve (missing JWT / invalid role)
2. Self-approval rejection for identical (issuer, subject, tenant)
3. Cross-tenant isolation
4. Concurrent approval 409 conflict
5. Non-authoritative balance or currency DENY persistence

## Guardrails & Exclusions Verified

- No merge of finguard-b05-partial (f27e24e).
- No modifications to Observabilidad or Flyway migrations V1-V10.
- No @Disabled, @Ignore, or weakened assertions.
- No push or deployment performed.
- No sumas cruzadas de Surefire/Failsafe (93 + 46 = 139, reportados separadamente).
- BigDecimal puro (cero doubleValue()).
- Fail-closed en toda la lógica.

## Final Verdict

**HARDENING IN PROGRESS** — Infrastructure complete (CanonicalIdentity, V11, AuthorizationEntity, Authorization domain, AuthorizationService, TreasuryController /approve). Surefire 93/93 PASS, Failsafe 46/46 PASS. Negative boundary tests pending (placeholder only). Report and commit pending.