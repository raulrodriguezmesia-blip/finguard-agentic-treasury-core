# B05 — External Resilience (F3): Airwallex Token & API Service

**Branch:** `b05-f3-external-resilience` — commit `40a94b5`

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

## Criteria de aceptación (pruebas)

| ID | Descripción |
|----|-------------|
| T-F3-1 | HTTP 422/4xx → `execution_state.FAILED` y resolución de reserva según política; sin doble débito |
| T-F3-2 | timeout/5xx → `execution_state.UNKNOWN` y reserva retenida; nuevo intento del mismo importe `DENY` hasta conciliación |
| T-F3-3 | Timeouts configurados (connect/read) y refresh de token concurrente-safe (sin carreras de condición) |
| T-F3-4 | `BigDecimal` (sin pérdida de precisión `.doubleValue()`) y TOCTOU en cuentas (lock pesimista) bajo concurrencia |
| T-F3-5 | Integración con reconciliación B04 para resolver UNKNOWN → CONFIRMED/FAILED coherente con saldo y cadena |

## Comandos de verificación

```bash
# Compilación
mvn -B clean compile

# Tests (requiere Docker para ITs con Testcontainers)
mvn -B clean verify  # 1 error ambiental (sin Docker): R1DisabledExecutionAndEvaluateReadOnlyTest

# Tests unitarios (sin Docker): 69/69 pasan, 0 failures
# Solo R1DisabledExecutionAndEvaluateReadOnlyTest falla por falta de Docker
```

## Base y relaciones

- **Base:** `dafae27` (R2) tiene `AirwallexAPIService`/`AirwallexTokenService`; la rama `b04-idempotency-design` no los tiene
- **No fusionar:** `f27e24e` / `finguard-b05-partial` (contiene cambios mezclados de B03, B04 y B05)
- **Depende de:** B04 (ExecutionReconciliationService para resolución UNKNOWN/FAILED)
- **ADRs relacionadas:** ADR-001 (tramo A RESERVES / Tramo C DEBITS), ADR-002 (orden de bloques Account → AuthorizationEntity)

## Criterios de salida del bloque

- `mvn -B clean verify` verde con las IT de F3 (PostgreSQL real)
- Regresión R3 (97/97) y B04 (113/113) intactes
- Commiteo local en `b05-f3-external-resilience`