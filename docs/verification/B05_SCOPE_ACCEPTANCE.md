# B05 — Alcance y Acceptance Criteria (plantilla para definir antes de implementar)

> Documento de **planificación**, no de implementación. Su objetivo: definir el
> alcance y los criterios de aceptación del próximo bloque (B05) **antes** de
> escribir código, dado que `f27e24e` (WIP B03+B04+B05) no es separable y no
> debe fusionarse. No modifica código; solo fija el contrato del bloque.

## Base y relación con el PLAN MAESTRO (v3)

El plan maestro (`finguard-backend/docs/PRODUCTION_ROADMAP.md`, en la rama
`finguard-verification-contract-v1`) define Gates F0–F5. B04 corresponde a lo
parcialmente cubierto del **Gate F2** (idempotencia durable) más reconciliación
(F3.5 parcial). El siguiente gate natural es **F3 — Resiliencia de Frontera
Externa (REJECTED vs AMBIGUOUS)**, cuyo base (`AirwallexAPIService`,
`AirwallexTokenService`, RestClient) existe en `dafae27` (R2) pero no en la rama
B04.

## Objetivo de B05 (F3)

Hacer resiliente la frontera externa (Airwallex) distinguiendo fallos
deterministas de incertidumbre, y asegurar que el efecto financiero (reserva /
débito / estado) quede coherente ante cada clasificación, sin doble débito ni
reservas huérfanas.

## Alcance propuesto (F3)

1. **Timeouts explícitos** en el cliente HTTP (connect/read) para Tramo B.
2. **Clasificación estricta** de respuestas del proveedor en `ExecutionOutcome`:
   - 2xx con éxito → CONFIRMED
   - 4xx (determinista) → REJECTED (Tramo C → FAILED, libera/resuelve según política)
   - timeout/5xx/IO (incertidumbre) → AMBIGUOUS (Tramo C → UNKNOWN, retiene reserva)
3. **Token service** concurrente-safe (ReentrantLock / refresh / invalidate ante 401).
4. **BigDecimal puro** (sin `.doubleValue()`) y TOCTOU en cuentas (lock pesimista).
5. **Integración** con `ExecutionReconciliationService`/worker para resolver
   UNKNOWN (reuso de B04) y con la reserva de R3 (ADR-001).

## Acceptance Criteria (pruebas y negocio)

- T-F3-1: HTTP 422/4xx → execution_state FAILED y reserva resolución según política; sin doble débito.
- T-F3-2: timeout/5xx → UNKNOWN y reserva retenida; nuevo intento del mismo importe DENY hasta conciliación.
- T-F3-3: timeouts configurados (connect/read) y refresh de token concurrente-safe (sin carreras).
- T-F3-4: BigDecimal (sin pérdida de precisión) y TOCTOU en cuentas (lock) bajo concurrencia.
- T-F3-5: integración con reconciliación (B04) para resolver UNKNOWN → CONFIRMED/FAILED coherente con saldo y cadena.

## Base / rama sugerida

- Base: `dafae27` (R2) tiene `AirwallexAPIService`/`AirwallexTokenService`; la rama
  `b04-idempotency-design` no los tiene. Decidir si B05 se implementa sobre una rama
  que traiga ese base (o re-adoptándolo) antes de codificar.
- No fusionar `f27e24e` / `finguard-b05-partial`.

## Criterios de salida del bloque (definir antes de codificar)

- `mvn -B clean verify` verde en PostgreSQL real con las IT de F3.
- Regresión R3 (97/97) y B04 (117/117) intactas.
- Documento de bloque (objetivo, cambios, tests, call graph, comandos) + ADRs si aplica.
