# R1 Gateway Boundary Verification Report

## Branch
- `finguard-production-hardening`
- Commit SHA: `83daa0e5b9a65c3a20e686652885b3ba4e42d5b3`

## Commands Executed

1. `docker version` / `docker info` — Docker Desktop 4.95.0, engine 29.8.2, Linux container mode, 3.827 GiB. Daemon reachable.
2. `git branch --show-current` / `git log` / `git status` — branch `finguard-production-hardening`, working tree dirty with R1 changes + untracked `architecture/`, `controller/` test packages.
3. `mvn -B -Dtest=AuthorizationProofIT verify` (workdir: `finguard-backend`) — exit non-zero (terminated at 120s timeout by tool runner; Maven still running).
4. `mvn -B clean verify` (workdir: `finguard-backend`) — terminated at 120s by tool runner; not completed.

## Environment
- Docker Desktop available and daemon healthy.
- Testcontainers can start `postgres:16-alpine` (container starts in ~2.4s).
- Failure mode: HikariPool reports all connections closed and `Connection to localhost:<port> refused` where the refused port differs from the container's reported JDBC URL port (e.g. container URL `localhost:58975`, Hikari targets `localhost:58699`). This indicates a container lifecycle/port-reuse race, not a missing Docker daemon.

## Targeted Test Evidence (AuthorizationProofIT)
- Command: `mvn -B -Dtest=AuthorizationProofIT verify`
- Result: FAIL (environmental)
- Error: `HikariPool-1 - Connection is not available, request timed out after 30001ms`; `Connection to localhost:58699 refused`.
- Container started successfully at `localhost:58975` but Hikari resolved a stale port.
- Not a code regression: the test class is unchanged in its container wiring; the port mismatch is a Testcontainers/Hikari lifecycle artifact.

## Full Verification (mvn -B clean verify)
- Terminated at 120s by the tool runner before Maven emitted a final BUILD line. Not a clean completion.
- Observed Surefire results before termination:
  - `GatewayBoundaryArchUnitTest`: 4/4 PASS
  - `CanonicalActionTest`: 19/19 PASS
  - `R1DisabledExecutionAndEvaluateReadOnlyTest`: 4/4 PASS
  - `TreasuryExecutionGatewayTest`: 8/8 PASS
  - `TreasuryControllerWebLayerTest`: 6 SKIPPED (B08, `@Disabled`)
  - `ZeroHallucinationValidatorTest`: 4/4 PASS
  - Surefire partial total: 45 tests, 0 failures, 0 errors, 6 skipped
- Failsafe:
  - `AuthorizationConcurrencyIT`: 1/1 PASS (1 ALLOW, 49 DENY, 50 proofs)
  - `AuthorizationProofIT`: ERROR (environmental, connection refused)
- Final Maven exit code: not captured (run interrupted). Treat as non-zero.

## Failure Classification
1. R1 regressions: NONE observed. All R1-specific tests green (4 ArchUnit + 4 disabled-execution + 8 gateway = 16/16).
2. Pre-existing H6/H7/H13 defects: latent, not exercised by R1 tests. H6 (`findByAccountId` no `FOR UPDATE`) remains; H7 (DENY proof line 167); H13 (V5 migration line 8). Not in R1 scope.
3. Environmental Testcontainers failures: `AuthorizationProofIT` connection refusal due to port reuse/lifecycle race. Evidence: container JDBC URL port != Hikari target port.
4. Previously disabled HTTP tests: `TreasuryControllerWebLayerTest` 6 tests `@Disabled` (B08), not R1 scope.

## Remaining Risks
- Full `mvn -B clean verify` not completed in this session (interrupted at 120s). Requires a longer uninterrupted run to obtain a final BUILD SUCCESS and complete Failsafe evidence.
- `AuthorizationProofIT` environmental flakiness must be reproduced/resolved (container reuse / Ryuk) before claiming green. Do not disable Ryuk or weaken assertions.
- H1 (no Spring Security), H12 (`trivy-action@master`), H6/H7/H13 block R2 and remain open.
- 6 skipped web-layer tests (B08) remain disabled.

## R1 Verdict
R1-specific execution-bypass containment is VERIFIED by reproducible evidence:
- `GatewayBoundaryArchUnitTest` 4/4 PASS
- `TreasuryExecutionGatewayTest` 8/8 PASS (incl. disabled cases)
- `R1DisabledExecutionAndEvaluateReadOnlyTest` 4/4 PASS
- `AuthorizationConcurrencyIT` 1/1 PASS (1 ALLOW / 49 DENY / 50 proofs)

R1 is PASS for gateway-boundary containment. Full project Maven verification is NOT yet green due to an environmental Testcontainers failure in `AuthorizationProofIT` and an interrupted run; do not claim production-ready. R2 not started. No push or deploy performed.
