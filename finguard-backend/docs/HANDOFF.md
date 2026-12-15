# Handoff: finguard-verification-contract-v1

## Branch
- `finguard-verification-contract-v1`
- Last commit: `7f7afd1` (pushed to `personal` remote: `raulrodriguezmesia-blip/finguard-agentic-treasury-core.git`)
- Working tree: clean

## What Was Delivered

### Core Authorization Entities
- `CanonicalAction` — deterministic SHA-256 hash of normalized action fields; length-prefixed serialization; currency-specific scale normalization via `Currency.getInstance().getDefaultFractionDigits()`; tenant/agent optional; validation of amount, currency, targetCurrency
- `Authorization`, `AuthorizationProof` — JPA entities for authorization state and proof chain
- `AuthorizationService` — fail-closed `verify()` with `@Value("${finguard.crypto.ed25519.key-id}")`
- `InvalidCanonicalActionException` — typed `RuntimeException` with `reasonCode` (AMOUNT_NULL, AMOUNT_INVALID, AMOUNT_SCALE_EXCEEDED, CURRENCY_NULL, CURRENCY_UNKNOWN, TARGET_CURRENCY_NULL, TARGET_CURRENCY_UNKNOWN, SAME_CURRENCY, ACCOUNT_NULL, AMOUNT_EXCEEDS_SANITY_CAP)

### JPA Persistence
- `AuthorizationEntity`, `AuthorizationProofEntity`, `ExecutionStateEntity` + repositories
- `findByIdWithLock` for pessimistic locking (TOCTOU protection)
- Flyway migrations: `V1__init_authorization_tables.sql`, `V2__execution_state.sql`
- Append-only proof chain via `previousProofHash` → `proofHash`
- `@EnableJpaAuditing` removed from `FinGuardApplication.java`

### Crypto
- `ProofCryptoService` — SHA-256, Ed25519 signing/verification, chain hash linking
- `AuthorizationCryptoConfig` — `@Profile("test")` ephemeral keys; production bean validates `private-key`/`key-id` and throws `IllegalStateException` if missing
- `finguard.crypto.ed25519.key-id` / `finguard.crypto.ed25519.private-key` in `application.yml` (env-var fallback)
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
- `CanonicalActionTest` — 14 tests, all verde (same amount different scale → same hash; separator injection → different hash; null/blank currency → CURRENCY_NULL; null/zero/negative amount → typed exception; unknown currency → CURRENCY_UNKNOWN; excess decimals → AMOUNT_SCALE_EXCEEDED; JPY 0-decimal valid/decimals rejected; KWD 3-decimal valid; ACCOUNT_NULL, TARGET_CURRENCY_NULL, TARGET_CURRENCY_UNKNOWN, SAME_CURRENCY)
- `TreasuryExecutionGatewayTest` — 6 tests, all verde (null/negative/zero/null-currency/unknown-currency → DENY with zero interactions; excessDecimals → DENY with account repo interaction; valid → EXECUTING→CONFIRMED)
- `ZeroHallucinationValidatorTest` — 4/4 verde
- `AuthorizationConcurrencyTest` — 50-thread test (not executed at runtime)
- `TreasuryControllerWebLayerTest` — `@WebMvcTest`, `@Disabled` (mock-based, pending rewrite); 32 known failures documented in `docs/KNOWN_FAILURES.md`

### Build & CI
- `pom.xml`: Testcontainers 1.21.3, Flyway, H2 test scope
- `application-test.yml`: Flyway enabled, `ddl-auto: validate`, `locations: classpath:db/migration`; duplicate removed
- `ci.yml`: Docker-in-Docker removed, Surefire artifact upload added, `|| true` removed from pytest step
- `mvn -B clean test-compile` with JDK 21 → BUILD SUCCESS
- `mvn -B -Dtest='CanonicalActionTest,TreasuryExecutionGatewayTest,ZeroHallucinationValidatorTest' test` → 29/29 pass

## Blockers (Not Resolved)

### Docker/Testcontainers on Windows
- Docker Desktop installed but inaccessible from Windows Java process (`Could not find a valid Docker environment`)
- Blocks PostgreSQL integration tests (`AbstractPostgresIntegrationTest`, 3 integration test classes)
- Cannot run F0 locally; needs CI "Integration Tests" job or WSL2 `mvn -B verify`

### Prompt 2 — Core Authorization Logic (Blocked Until F0)
- Account lock + fund reservation in `verify()` (pessimistic `SELECT ... FOR UPDATE`, debit/credit balance)
- UNIQUE constraint on `previous_proof_hash` for append-only chain
- `/fx/convert` null currency handling

### Prompt 3 — Wiring (Blocked Until Prompt 2)
- `createAuthorization` into production flow
- Split `evaluateTreasury` into three-tram per action
- DENY for nonexistent authorization FK violation

### Other Known Issues
- `executeFxConversion` self-invocation bypasses transactional proxy (D4)
- `IdempotencyService` still in-memory; needs DB migration
- `/accounts` prod-profile restriction
- README update pending
- `buildRejected` discards failed/skipped lists (D8)

## Immediate Next Steps
1. Obtain F0 PostgreSQL run results (CI "Integration Tests" job or WSL2)
2. Write `docs/HANDOFF.md` ← **this document**
3. Proceed to Prompt 2 core authorization logic
4. Then Prompt 3 wiring

## Key Files
- `src/main/java/com/airwallex/finguard/authorization/CanonicalAction.java`
- `src/main/java/com/airwallex/finguard/authorization/AuthorizationService.java`
- `src/main/java/com/airwallex/finguard/authorization/InvalidCanonicalActionException.java`
- `src/main/java/com/airwallex/finguard/authorization/AuthorizationCryptoConfig.java`
- `src/main/java/com/airwallex/finguard/execution/TreasuryExecutionGateway.java`
- `src/main/java/com/airwallex/finguard/controller/TreasuryController.java`
- `src/main/resources/application.yml`
- `src/main/resources/db/migration/V1__init_authorization_tables.sql`
- `src/main/resources/db/migration/V2__execution_state.sql`
- `src/test/java/com/airwallex/finguard/authorization/CanonicalActionTest.java`
- `src/test/java/com/airwallex/finguard/execution/TreasuryExecutionGatewayTest.java`
- `src/test/java/com/airwallex/finguard/security/ZeroHallucinationValidatorTest.java`
- `docs/KNOWN_FAILURES.md`