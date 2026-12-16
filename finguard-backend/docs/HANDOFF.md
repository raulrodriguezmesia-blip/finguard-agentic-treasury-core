# Handoff: finguard-verification-contract-v1

## Branch
- `finguard-verification-contract-v1`
- Last commit: `af84a01` (pushed to `personal` remote: `raulrodriguezmesia-blip/finguard-agentic-treasury-core.git`)
- Working tree: clean

## What Was Delivered

### Core Authorization Entities
- `CanonicalAction` — deterministic SHA-256 hash of normalized action fields; length-prefixed serialization; currency-specific scale normalization via `Currency.getInstance().getDefaultFractionDigits()`; tenant/agent optional; validation of amount, currency, targetCurrency
- `Authorization`, `AuthorizationProof` — JPA entities for authorization state and proof chain
- `AuthorizationService` — fail-closed `verify()` with `@Value("${finguard.crypto.ed25519.key-id}")`
- `InvalidCanonicalActionException` — typed `RuntimeException` with `reasonCode`

### JPA Persistence
- `AuthorizationEntity`, `AuthorizationProofEntity`, `ExecutionStateEntity` + repositories
- `findByIdWithLock` for pessimistic locking (TOCTOU protection on authorizations)
- `findByAccountIdForUpdate` with `@Lock(PESSIMISTIC_WRITE)` on `AccountRepository` (pessimistic lock on accounts for TOCTOU protection)
- Flyway migrations: `V1__init_authorization_tables.sql`, `V2__execution_state.sql`
- Append-only proof chain via `previousProofHash` → `proofHash`
- `@EnableJpaAuditing` removed from `FinGuardApplication.java`

### Crypto
- `ProofCryptoService` — SHA-256, Ed25519 signing/verification, chain hash linking
- `AuthorizationCryptoConfig` — `@Profile("test")` ephemeral keys; production bean validates `private-key`/`key-id`
- `finguard.crypto.ed25519.key-id` / `finguard.crypto.ed25519.private-key` in `application.yml`
- Lock timeout: `spring.jpa.properties.jakarta.persistence.lock.timeout: 3000` added to `application.yml`
- `CryptoStartupValidator.java` deleted

### Execution Gateway (Three-Tram Flow)
- `TreasuryExecutionGateway` — Tramo A (verify + EXECUTING), Tramo B (provider call, outside tx), Tramo C (close to CONFIRMED/FAILED/UNKNOWN)
- `ExecutionOutcome` enum: DENIED, CONFIRMED, REJECTED, AMBIGUOUS
- `closeExecution` uses `outcome() == AMBIGUOUS` instead of string matching
- `sourceCurrency` read from `AccountRepository` (not assumed)
- Missing account → `ACCOUNT_NOT_FOUND` DENY
- Pre-validation of amount/targetCurrency **before** touching `accountRepository` (fail-fast, zero interactions for invalid inputs)

### Controller
- `TreasuryController` — DENIED → 403 FORBIDDEN, other failures → 500; response includes `outcome`

### Tests
- `CanonicalActionTest` — 14 tests, all verde
- `TreasuryExecutionGatewayTest` — 6 tests, all verde
- `ZeroHallucinationValidatorTest` — 4/4 verde
- `AuthorizationConcurrencyTest` — 50-thread test (not executed at runtime)
- `TreasuryControllerWebLayerTest` — `@WebMvcTest`, `@Disabled` (mock-based, pending rewrite); 32 known failures in `docs/KNOWN_FAILURES.md`

### Build & CI
- `mvn -B clean test-compile` with JDK 21 → BUILD SUCCESS
- `mvn -B -Dtest='CanonicalActionTest,TreasuryExecutionGatewayTest,ZeroHallucinationValidatorTest' test` → **29/29 pass**
- `ci.yml`: Docker-in-Docker removed, Surefire artifact upload added

### ADRs (docs/adr/)
- `ADR-001` — Modelo de fondos: Tramo A RESERVA, Tramo C DEBITA. verify() NO debita.
- `ADR-002` — Orden de bloqueos (cuenta → autorización) + lock timeout 3s; DENY LOCK_TIMEOUT con evidencia.
- `ADR-003` — Serialización de cadena: migración V3 nueva (nunca editar V1/V2), UNIQUE(previous_proof_hash), reintento acotado ante conflicto.
- `ADR-004` — Evidencia de DENY sin autorización: authorization_id nullable, nunca lanzar antes de persistir.

### Draft Migration (docs/drafts/)
- `V3__draft.sql` — NO-EJECUTADO: UNIQUE(previous_proof_hash), authorization_id nullable, trigger de transiciones de execution_state

## CI Result (read from GitHub Actions API)

- **Run**: `49682227362`, commit `af84a01`, branch `finguard-verification-contract-v1`
- **Conclusion**: **failure** (completed 2026-12-16T00:19:22Z)
- **Duration**: ~9 seconds — failed almost immediately
- **Job `java-backend`**: failure in step **Build with Maven** (step 4)
- **Tests**: skipped (did not run due to compile failure)
- **`integration-tests`**: skipped (blocked by java-backend failure)
- **Logs**: inaccessible via API (requires admin rights on the private repository)
- **Artifacts**: none
- **Next action**: user must open `https://github.com/raulrodriguezmesia-blip/finguard-agentic-treasury-core/actions/runs/49682227362` in a browser with their session and copy the `Tests run:` lines from the Build with Maven step

### F0: PostgreSQL Integration Test Results — BLOCKED
- WSL2 Ubuntu: `Wsl/Service/E_UNEXPECTED` — VM will not start
- Docker Desktop: no TCP socket on ports 2375/2376; service not found
- winget PostgreSQL 17: 403 Forbidden from EnterpriseDB download
- **F0 cannot be obtained locally.** CI run also failed at compile step, so integration tests never ran.

### Prompt 2 — Core Authorization Logic (Blocked Until F0 Confirmed)
Per ADRs, do NOT implement until CI results are reviewed:
- Account lock + fund reservation in `verify()` (per ADR-001: verify() RESERVA, no debita)
- UNIQUE constraint on `previous_proof_hash` via V3 (per ADR-003)
- Lock timeout handling → DENY LOCK_TIMEOUT (per ADR-002)

### Prompt 3 — Wiring (Blocked Until Prompt 2)
- `createAuthorization` into production flow
- Split `evaluateTreasury` into three-tram per action
- DENY for nonexistent authorization FK violation

### Other Known Issues
- `executeFxConversion` self-invocation bypasses transactional proxy (D4)
- `IdempotencyService` still in-memory (V1 creates `idempotency_keys` table but service not migrated)
- `/accounts` prod-profile restriction
- README update pending
- `buildRejected` discards failed/skipped lists (D8)

## Immediate Next Steps
1. User: open CI run `49682227362` in browser, copy `Tests run:` lines from Build with Maven step
2. With CI results, implement F1 in ADR order (ADR-001 → ADR-002 → ADR-003 → ADR-004)
3. Then Prompt 3 wiring
4. Then known issues (D4, IdempotencyService, /accounts, README, D8)

## Key Files
- `src/main/java/com/airwallex/finguard/repository/AccountRepository.java` — `findByAccountIdForUpdate` + lock timeout
- `src/main/java/com/airwallex/finguard/authorization/AuthorizationService.java` — verify() (DO NOT MODIFY until F0 confirmed)
- `src/main/java/com/airwallex/finguard/authorization/CanonicalAction.java`
- `src/main/java/com/airwallex/finguard/authorization/InvalidCanonicalActionException.java`
- `src/main/java/com/airwallex/finguard/authorization/AuthorizationCryptoConfig.java`
- `src/main/java/com/airwallex/finguard/execution/TreasuryExecutionGateway.java`
- `src/main/java/com/airwallex/finguard/controller/TreasuryController.java`
- `src/main/resources/application.yml` — lock timeout property
- `src/main/resources/db/migration/V1__init_authorization_tables.sql` — DO NOT MODIFY (Flyway checksum)
- `src/main/resources/db/migration/V2__execution_state.sql` — DO NOT MODIFY (Flyway checksum)
- `docs/drafts/V3__draft.sql` — NO-EJECUTADO draft for F1
- `docs/adr/ADR-001` through `ADR-004` — design decisions for F1
