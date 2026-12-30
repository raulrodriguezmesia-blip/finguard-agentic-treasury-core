# FinGuard B06.3 - Persisted SoD Verification Report

- **Branch:** feat/b06-auth-boundary-hardening
- **Commit (HEAD):** ddd7028
- **Verification Window:** 2026-12-30 (Failsafe verify completed with BUILD SUCCESS, 51/51)
- **Report Updated (local):** 2026-12-30

## Separated Test Metrics (Never Consolidated)

| Plugin | Report Path | XML Files | Tests | Failures | Errors | Skipped | Status |
| --- | --- | ---: | ---: | ---: | ---: | ---: | --- |
| Surefire | target/surefire-reports | 13 | 93 | 0 | 0 | 0 | PASS |
| Failsafe | target/failsafe-reports | 10 | 51 | 0 | 0 | 0 | PASS |

> Nota: en esta iteración se corrigieron dos flakes de aislamiento en
> `AuthorizationConcurrencyIT` (commits `d1dfad3` y `9eb510d`). `d1dfad3` acota el
> conteo de proofs a la autorización bajo test. `9eb510d` aísla la clase en su propio
> contenedor Postgres/base de datos para que la cadena global empiece en GENESIS sin
> borrar tablas append-only (`authorization_proofs`/`execution_state` tienen triggers
> BEFORE DELETE en V1/V2 y `authorizations` es referenciado por `execution_state`);
> el intento previo de `deleteAll()` en `@BeforeEach` fallaba en CI por esas
> protecciones. Re-verificación completa: Surefire 93/93 y Failsafe 51/51,
> 0 failures/0 errors.

## Failsafe Suites Breakdown

| Suite | Tests | Failures | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: |
| AuthorizationConcurrencyIT | 1 | 0 | 0 | 0 |
| AuthorizationNegativeBoundaryIT | 6 | 0 | 0 | 0 |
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
- **Negative IT status:** AuthorizationNegativeBoundaryIT.java contains 6 real negative security tests (no placeholder). Tests use TestJwtFactory.validJwt(tenant, role) for real JWTs and AuthorizationService.verify() for real authorization checks.
- **Canonical identity:** Base64(issuer) + "." + Base64(subject) + "." + Base64(tenant) (URL-safe, sin padding). Two tokens with same issuer+subject+tenant produce same identity.
- **Migration V11:** Additive migration adding proposed_by, approved_by, approved_at columns with CHECK constraints for AUTHORIZED state and segregation.

## Security Changes

- **Authorization.java:** Added constructor with explicit authorizationId, rehydrate() method for domain reconstruction from persistence.
- **AuthorizationEntity.java:** Added proposedBy, approvedBy, approvedAt fields with getters/setters.
- **AuthorizationService.java:** Added approveAuthorization() (transactional, pessimistic lock, segregation check, expired rejection, cross-tenant check), hasValidApproval(), doVerify() fail-closed checks (REQUESTED -> DENY, AUTHORIZED without approval -> DENY, self-approval -> DENY).
- **TreasuryController.java:** Added /authorizations/{authorizationId}/approve endpoint with @PreAuthorize("hasRole('APPROVER')"), CanonicalIdentity from JWT, tenant isolation.
- **CanonicalIdentity.java:** New class deriving stable identity from JWT issuer+subject+tenant. Added fromCanonicalString() for parsing.

## Negative Security Tests (6 scenarios)

1. **401 sin JWT / 403 rol inválido** — Sin credenciales → 401; VIEWER → 403
2. **Self-approval bloqueado** — Mismo (issuer, subject, tenant) → IllegalStateException
3. **Cross-tenant denial** — Aprobador de tenant-b no puede aprobar autorización de tenant-a
4. **REQUESTED y AUTHORIZED sin aprobación no ejecutan** — verify() retorna DENY
5. **Concurrencia** — 8 hilos, exactamente 1 SUCCESS, resto CONFLICT
6. **Client-supplied balance/currency no autoritativos** — CanonicalAction usa currency del servidor

## Working Tree Snapshot

```
(empty - clean working tree)
```

## Guardrails & Exclusions Verified

- No merge of finguard-b05-partial (f27e24e).
- No modifications to Observabilidad or Flyway migrations V1-V10.
- No @Disabled, @Ignore, or weakened assertions (el fix d1dfad3 acota la aserción de conteo a la autorización bajo test; no la debilita).
- Push local de la rama a origin efectuado tras verificación verde (d791dab..d1dfad3); sin merge ni despliegue.
- No sumas cruzadas de Surefire/Failsafe (93 + 51 = 144, reportados por separado).
- BigDecimal puro (cero doubleValue()).
- Fail-closed en toda la logica.

## Final Verdict

**PASS** — B06.3 Security Hardening Complete. Infrastructure complete (CanonicalIdentity, V11, AuthorizationEntity, Authorization domain, AuthorizationService, TreasuryController /approve, doVerify fail-closed). Negative security tests implemented (6 scenarios). Surefire 93/93 PASS, Failsafe 51/51 PASS (incluye `AuthorizationConcurrencyIT` 1/1 con aislamiento en base dedicada `9eb510d`). Verificación completa ejecutada con BUILD SUCCESS.

## Security Scan (Trivy) — Open Security Gate

El job `Security Scan (Trivy)` del CI sigue en **FAIL** por 14 findings de **dependencias** (11 CRITICAL + 3 HIGH) en Tomcat / Spring Framework / actuator, **independientes de la lógica de B06.3**. Se mantiene como *open security gate* y se propone un PR dedicado al upgrade de Spring Boot 3.2.0 → 3.5.16 (y Tomcat/Spring correspondientes), por el salto mayor y su propio riesgo. No se mezcla con este PR de auth boundary.