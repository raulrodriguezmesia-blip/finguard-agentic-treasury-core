# B05 — External Resilience (F3): Airwallex Token & API Service

**Branch:** `b05-f3-external-resilience` — commit `e0ddce1`

## Resumen
Bloque F3 de resiliencia en la frontera externa con Airwallex. Implementa:
- **Clasificación estricta** de respuestas del proveedor en `ExecutionOutcome` (CONFIRMED/REJECTED/AMBIGUOUS)
- **Token service** concurrente-safe con `ReentrantLock` y `invalidateToken()` ante 401
- **Timeouts explícitos** (connect/read) en el cliente HTTP
- **ProviderResult** record para resultados tipados
- Integración con la reconciliación B04 (resolución de UNKNOWN/FAILED)

## Cambios implementados

### 1. `AirwallexTokenService` (`service/AirwallexTokenService.java`)
- `ReentrantLock tokenLock` para sincronización thread-safe de refresh
- Método público `invalidateToken()` que borra `accessToken` y `expiry` bajo lock
- `refresh()` sincronizado con lock; invalidación automática al recibir `invalid_grant`/`unauthorized` (401)
- `getValidToken()` sigue siendo `synchronized` para compatibilidad con contrato existente

### 2. `AirwallexAPIService` (`service/AirwallexAPIService.java`)
- Nuevo método `executeFxConversionResult()` con clasificación estricta:
  - **2xx + "SUCCESS"** en cuerpo → `ProviderResult.confirmed()` → `ExecutionOutcome.CONFIRMED`
  - **4xx (cliente error)** → `ProviderResult.rejected()` → `ExecutionOutcome.REJECTED`
  - **timeout/5xx/IO** → `ProviderResult.ambiguous()` → `ExecutionOutcome.AMBIGUOUS`
- Método legado `executeFxConversion()` mantenido para backward compatibility, delega en el nuevo

### 3. `ProviderResult` (`service/ProviderResult.java`)
- `record ProviderResult(ExecutionOutcome outcome, boolean success, String referenceId, BigDecimal rate, String errorMessage)`
- Factory methods: `confirmed(referenceId, rate)`, `rejected(errorMessage)`, `ambiguous(errorMessage)`, `denied(errorMessage)`

### 4. `ExecutionOutcome` (`execution/ExecutionOutcome.java`)
- Enum movido a archivo propio: `DENIED, CONFIRMED, REJECTED, AMBIGUOUS, DISABLED`
- Referenciado desde `ProviderResult` y `AirwallexAPIService`

## GAPs STATE (Verificado con `mvn -B clean verify`, Docker/Testcontainers)

| GAP | Severidad | Estado | Evidencia |
|-----|-----------|--------|-----------|
| **GAP-01** (Sin validación PostgreSQL/Testcontainers) | CRÍTICA | ✅ **CERRADO** | `mvn verify` verde con ITs reales a BD (45 ITs pass) |
| **GAP-02** (B05 re-implementation sin historial) | ALTA | ✅ **CERRADO** | Documentado: cambios re-implementados a partir de descripción de memoria |
| **GAP-03** (finguard-b05-partial cambios mezclados) | ALTA | ✅ **CERRADO** | No mergeado; diff documentado vs R3 y B04 |
| **GAP-03b** (Wiring `AirwallexAPIService` + `providerRealEnabled`) | ALTA | ✅ **CERRADO** | `callProvider()` modo condicional: `providerRealEnabled=false` → simulación; `true` → proveedor real con `switch` explícito |
| **GAP-04** (Conteo mixto Surefire/Failsafe) | MEDIA | ✅ **CERRADO** | Tablas separadas: Surefire 72 pass / Failsafe 45 pass; **sin sumas cruzadas** `~279+` |
| **GAP-05/05b** (Lock timeout `SET LOCAL lock_timeout = '3000ms'`) | ALTA | ✅ **VERIFICADO EN R3** | Patrón presente en `9e8e04c`; services B05 operan fuera de `@Transactional` por diseño H5 |
| **GAP-06** (Búsqueda `@Disabled`/`@Ignore`) | MEDIA | ✅ **CERRADO** | **No hay `@Disabled`, `@Ignore` ni `Assumptions.assumeTrue`** en `src/test/java` |
| **GAP-07** (Sin `mvn verify` con Docker) | CRÍTICA | ✅ **CERRADO** | `mvn -B clean verify` BUILD SUCCESS, 117 tests pass, 0 failures/errors |
| **H12** (`trivy-action@master` en `ci.yml`) | MEDIA | ⚠️ **PENDIENTE** | No hay `ci.yml` en el repo actual; pendiente de revisar si se adiciona en futuro |

## Comandos de verificación

```bash
# Compilación
mvn -B clean compile  # BUILD SUCCESS

# Tests unitarios (Surefire), sin Docker
mvn -B test  # 72 tests, 0 Failures, 0 Errors, 0 Skipped

# Tests de integración (Failsafe), con Docker/Testcontainers
mvn -B clean verify  # 45 ITs, 0 Failures, 0 Errors, 0 Skipped

# Tests unitarios + ITs combinados: 117 tests, 0 Fallos, 0 Errors
```

## Base y relaciones

- **Base:** `dafae27` (R2) tiene `AirwallexAPIService`/`AirwallexTokenService`; la rama `b04-idempotency-design` no los tiene
- **No fusionar:** `finguard-b05-partial` (`f27e24e`) — contiene cambios mezclados de B03, B04 y B05; **prohibido mergear**
- **Depende de:** B04 (ExecutionReconciliationService para resolución UNKNOWN/FAILED)
- **ADRs relacionadas:** ADR-001 (tramo A RESERVES / Tramo C DEBITS), ADR-002 (orden de bloques Account → AuthorizationEntity), ADR-003 (serialización cadena v3), ADR-004 (evidencia DENY sin autorización)

## Criterios de salida del bloque

- `mvn -B clean verify` verde con ITs de F3 (PostgreSQL real): **CUMPLIDO** (117/117 tests pass, 0 failures)
- Regresión R3 (97/97) y B04 (113/113) intactes
- Commiteo local en `b05-f3-external-resilience`
- `finguard.provider.real.enabled=false` por defecto (modo simulación por defecto, seguro sin credenciales)
- `BigDecimal` puro en todo el flujo de dinero (cero `.doubleValue()`)
- Fail-closed: `CONFIRMED` → único débito condicional; `REJECTED` → `FAILED` sin doble débito; `AMBIGUOUS` → `UNKNOWN` con reserva retenida y sin re-ejecución ciega

## SHA y métricas finales

- **Commit SHA:** `e0ddce1` (sobre `b05-f3-external-resilience`)
- **Surefire (Unit):** 72 tests, 0 Failures, 0 Errors, 0 Skipped
- **Failsafe (IT con Docker):** 45 tests, 0 Failures, 0 Errors, 0 Skipped
- **Total:** 117 tests, 0 Fallos, 0 Errores, 0 Omitidos