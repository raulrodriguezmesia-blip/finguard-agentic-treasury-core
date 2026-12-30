# FinGuard B06.3 - Persisted SoD Verification Report

- **Branch:** feat/b06-auth-boundary-hardening
- **Commit (HEAD):** f07e6a8
- **Generated (local):** 2026-12-30T02:01:16-05:00
- **Status:** `PASS_WITH_PENDING_NEGATIVE_BINDINGS`

## Separated Metrics (Never Consolidated)

| Plugin | XML Files | Tests | Failures | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| Surefire | 13 | 93 | 0 | 0 | 0 |
| Failsafe | 10 | 46 | 0 | 0 | 0 |

## Failsafe Suites Breakdown

| Suite | Tests | Failures | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: |
| `com.airwallex.finguard.authorization.AuthorizationConcurrencyIT` | 1 | 0 | 0 | 0 |
| `com.airwallex.finguard.authorization.AuthorizationNegativeBoundaryIT` | 1 | 0 | 0 | 0 |
| `com.airwallex.finguard.authorization.AuthorizationProofIT` | 9 | 0 | 0 | 0 |
| `com.airwallex.finguard.authorization.AuthorizationValidityExperimentIT` | 5 | 0 | 0 | 0 |
| `com.airwallex.finguard.authorization.B04IdempotencyIT` | 9 | 0 | 0 | 0 |
| `com.airwallex.finguard.authorization.R3ConcurrencyIntegrityIT` | 7 | 0 | 0 | 0 |
| `com.airwallex.finguard.controller.R3FxConvertIdempotencyIT` | 2 | 0 | 0 | 0 |
| `com.airwallex.finguard.controller.R3ProductionExecutionPathIT` | 3 | 0 | 0 | 0 |
| `com.airwallex.finguard.execution.B04ExecutingReconciliationIT` | 5 | 0 | 0 | 0 |
| `com.airwallex.finguard.execution.B04ReconciliationWorkerIT` | 4 | 0 | 0 | 0 |

## Working Tree Snapshot

``text
(clean)
``

## Negative Boundary Status

- AuthorizationNegativeBoundaryIT.java exists: True
- Placeholder detected: True

## Guardrails & Exclusions Verified

- No merge of finguard-b05-partial (f27e24e).
- No modifications to Observabilidad or Flyway migrations V1-V10.
- No @Disabled, @Ignore, or weakened assertions.
- No push or deployment performed.
- BigDecimal puro (cero doubleValue()).
- Fail-closed en toda la logica.

## Final Verdict

**PASS_WITH_PENDING_NEGATIVE_BINDINGS** â€” Infrastructure complete. Surefire 93/93 PASS, Failsafe 46/46 PASS. Negative boundary tests pending (placeholder only). Report and commit pending.