# B04 — Idempotencia Durable: Informe de Implementación y Verificación

- **Rama:** `b04-idempotency-design` (sobre `9e8e04c`, cierre R3)
- **Último commit:** `4e26e39` (reconciliación de ejecuciones EXECUTING + V10 + ITs R1–R5)
- **Cierre R3 de referencia:** `9e8e04c` (97/97)
- **Fecha:** 2026-12-27
- **Alcance:** B04 — idempotencia durable coherente con R3 (atomicidad A/C,
  reservas V7, proofs V5, `execution_state.idempotency_key` inmutable,
  `audit_incidents` V8, aislamiento de tenant R2). No se fusiona
  `finguard-b05-partial` (`f27e24e`, WIP mezclado B03/B04/B05). No toca
  Observabilidad. Sin push/deploy.

**Nota:** este informe complementa `ADR-005` (diseño) y
`B04_IDEMPOTENCY_COMPATIBILITY_AUDIT.md` (auditoría de `f27e24e`). Describe
qué se implementó, la matriz de pruebas, los resultados y los riesgos/restos.

---

## 1. Estado de implementación

Implementado en `b04-idempotency-design` (commits `8ebf36d`, `398581e`, `ae73f6d`):

- **`IdempotencyService` durable** (reemplaza el in-memory `ConcurrentHashMap`):
  - `begin(tenant, key, requestHash)` → `STARTED/REPLAY/IN_PROGRESS/CONFLICT`,
    adquisición atómica via `INSERT … ON CONFLICT (tenant_id, idempotency_key)
    DO NOTHING` (sin TOCTOU). Devuelve el `id` del registro creado.
  - `complete(id, body)` / `fail(id)` / `markUnknown(id)` → transiciones
    condicionales sobre `PROCESSING`.
  - `reconcileProcessing(tenant, key, authorizationId)` → si la clave sigue
    `PROCESSING` y el `execution_state` de la autorización ya está concluido
    (CONFIRMED/FAILED/UNKNOWN), completa la clave de forma coherente (COMPLETED
    con body derivado, o FAILED/UNKNOWN) y devuelve el body; si sigue
    EXECUTING/no hay estado, devuelve `null` (no re-ejecuta a ciegas).
  - Sobrecargas de compatibilidad `isDuplicate/registerRequest` (resuelven el
    tenant vía `TenantResolver`, fail-closed) para el flujo histórico `/evaluate`
    (read-only en R1).
- **`IdempotencyKey` (entidad)** y **`IdempotencyKeyRepository`** (query atómica
  `tryInsertProcessing`, updates condicionales `complete/fail/markUnknown`,
  `deleteExpired` TTL 24h; cada `@Modifying` con `@Transactional`).
- **Migración V9 aditiva**: permite `UNKNOWN` en el CHECK de
  `idempotency_keys.status` (no modifica V1–V8).
- **`TreasuryControllerService.executeAction`**: sub-IDs de sub-acción
  **deterministas** (`sha256(parentRequestId|actionType)`) en lugar de
  `UUID.randomUUID()`, para que el reintento reutilice la misma identidad.
- **`TreasuryController.convertFx`**: idempotencia por `X-Request-ID` (o
  `auth:<authorizationId>`), hash sobre `source|target|amount|authorization`;
  REPLAY devuelve body cacheado; CONFLICT (mismo clave, payload distinto) →
  409; IN_PROGRESS intenta `reconcileProcessing` y si resuelve devuelve REPLAY,
  si no 409; STARTED ejecuta y completa; AMBIGUOUS → `markUnknown`, rechazo →
  `fail`.
- **`IdempotencyService.begin`** devuelve el `id` del registro creado (corrige
  `complete/fail` no-op) y los métodos del repositorio llevan `@Transactional`
  (corrige `TransactionRequiredException` en `deleteExpired`).

## 2. Matriz de pruebas (T1–T9) y resultados

Todos contra PostgreSQL real (Testcontainers, Flyway V1–V9), en
`B04IdempotencyIT` (T1–T9) y `R3FxConvertIdempotencyIT` (T9 HTTP).

| # | Escenario | Resultado |
|---|---|---|
| T1 | misma clave+payload, secuencial → replay con body almacenado | ✅ |
| T2 | misma clave, payload distinto → CONFLICT, 1 solo registro | ✅ |
| T3 | concurrente (misma instancia, N hilos) → exactamente 1 STARTED | ✅ |
| T4 | concurrente simulando 2 instancias (2 servicios, misma BD) → 1 STARTED, 1 fila | ✅ |
| T5 | reinicio (nuevo servicio sobre misma BD) ve COMPLETED y hace REPLAY | ✅ |
| T6 | `complete` condicional no sobrescribe COMPLETED | ✅ |
| T7 | `fail` / `markUnknown` transiciones desde PROCESSING (UNKNOWN permitido por V9) | ✅ |
| T8 | clave PROCESSING + execution CONFIRMED → reconciliada a COMPLETED con body derivado | ✅ |
| T9 | clave PROCESSING sin execution → reconcile devuelve null, sigue PROCESSING (sin re-ejecución) | ✅ |
| T9-HTTP (`/fx/convert`) | mismo X-Request-ID+payload → REPLAY, sin 2º débito, 1 solo CONFIRMED; misma clave+payload distinto → 409 sin débito | ✅ (2/2) |
| R1 | EXECUTING + provider CONFIRMED → RECONCILED_CONFIRMED + 1 débito | ✅ |
| R2 | EXECUTING sin confirmación → UNRESOLVED, sigue EXECUTING, sin débito, incidente | ✅ |
| R3 | EXECUTING + provider FAILED → RECONCILED_FAILED, sin débito | ✅ |
| R4 | ya CONFIRMED → NOT_EXECUTING, sin 2º débito (idempotente) | ✅ |
| R5 | tras reconciliar CONFIRMED, Σ EXECUTING/UNKNOWN → 0 y débito aplicado una vez | ✅ |

## 3. Resultados de verificación (`mvn -B clean verify`, desde limpio)

- **Surefire 72/72**, **Failsafe 41/41** → **113/113 verdes, 0 fallos/errores/omitidos, BUILD SUCCESS**.
- Incluye la regresión R3 (97: `AuthorizationConcurrencyIT` 1, `AuthorizationProofIT` 9,
  `AuthorizationValidityExperimentIT` 5, `R3ConcurrencyIntegrityIT` 7,
  `R3ProductionExecutionPathIT` 3 = 25 Failsafe R3 + 72 Surefire) y los nuevos
  B04/T9 (`B04IdempotencyIT` 9, `R3FxConvertIdempotencyIT` 2 = 11 Failsafe).
  72 + 41 = 113. (Los 25 R3 Failsafe + 11 B04/T9/reconciling PROCESSING = 36, más los 5 de B04ExecutingReconciliationIT = 41 Failsafe.)
- El cancel `canceling statement due to lock timeout` en
  `R3ConcurrencyIntegrityIT` es el lock-timeout esperado (manejado, no fallo).
- Heaps acotados + mock-maker de subclase (mitigen la baja memoria virtual del
  entorno y el self-attach de JDK 25). Sin fallos de fork-start.

## 4. Invariantes y coherencia con R3

- **Una clave = una operación**; clave scoped por tenant real; `UNIQUE(tenant_id,
  idempotency_key)` en V1; `UNKNOWN` habilitado por V9.
- **Adquisición atómica** evita check-then-act; reintento concurrentes no crean
  efectos duplicados (T3/T4).
- **Reinicio/reintento**: claves COMPLETED hacen replay (T5); claves PROCESSING
  se reconcilian con el `execution_state` (T8/T9); no hay re-ejecución a ciegas.
- **Vínculo con la ejecución financiera**: `execution_state.idempotency_key` es
  NOT NULL/inmutable (V5) y es el vínculo para reconciliar; la clave de request
  (X-Request-ID) y la de ejecución (authorizationId) se documentan como dos
  dimensiones (request-level vs execution-level).
- **Orden de bloqueos/timeout** de R3 intactos; la idempotencia no introduce
  ciclos de lock (no toma locks financieros; usa unicidad de BD + transacciones
  cortas).

## 5. Riesgos y restos (para cierre exhaustivo de B04)

1. **Outbox / reconciliación de `EXECUTING`:** implementado
   `ExecutionReconciliationService` (ADR-006) + `reconcileProcessing` para claves
   PROCESSING, con ITs R1–R5 y migración V10 (incidentes
   `EXECUTING_RECONCILED`/`EXECUTING_UNRESOLVED`). El caso de proceso caído con
   ejecución EXECUTING **sin confirmación del proveedor** queda en EXECUTING y
   escala (incidente `EXECUTING_UNRESOLVED`) **sin debitar ni re-ejecutar**
   (conservador). La **atomicidad estricta clave↔Tramo A/C vía outbox** y la
   reconciliación automática de EXECUTING en un worker/relay (vs. on-demand) son
   los restos de diseño (ADR-006).
2. **Atomicidad estricta clave↔Tramo A/C:** el `begin/complete` del controller
   ancla el ciclo de vida, pero el efecto es multi-tramo (provider fuera de BD);
   la atomicidad transaccional estricta requiere outbox/patró de reintento
   confiable (documentado, no implementado).
3. **`/evaluate` (read-only en R1):** los `executeXxx` son código muerto en esa
   ruta; la corrección de sub-IDs deterministas está en el código pero su
   cobertura funcional (T8 `/evaluate`) no se ha testeado porque la ruta no
   ejecuta efectos. Documentar como "no aplica" o añadir test cuando `/evaluate`
   se vuelva ejecutor.
4. **Dimensiones de clave:** request-level (`X-Request-ID`) vs execution-level
   (`authorizationId` como `execution_state.idempotency_key`). Convivir, pero
   conviene documentar explícitamente el mapeo para operaciones futuras.
5. **TTL/ventana:** TTL 24h; la ventana de reintento debe ser ≤ TTL; elegir y
   documentar. `deleteExpired` corre por `begin`/`getRegisteredCount`.
6. **Higiene:** sobrecargas de compatibilidad (`isDuplicate/registerRequest`,
   `getRegisteredCount/clearAll`) y imports/fields no usados (si los hubiera) a
   revisar/depreciar.
7. **Ambiente:** baja memoria virtual del entorno (pagefile 4 GB, Docker 3.8 GB)
   → se usan heaps acotados + mock-maker de subclase; para CI no supervisado
   conviene pagefile/heaps mayores o ejecución en lotes.

## 6. Veredicto

**B04 implementación y verificación (al commit `4e26e39`): FUNCIONAL Y VERIFICADO
para lo cubierto** — idempotencia durable (T1–T7), wiring `/fx/convert` con
replay/conflicto/concurrencia (T9-HTTP 2/2), reconciliación de `PROCESSING`
(T8/T9) **y reconciliación de ejecuciones EXECUTING (R1–R5, incl. V10)**, con
regresión R3 intacta y **113/113 verdes en `clean verify` desde limpio**.
limpio**.

**PENDIENTE para cierre exhaustivo:** implementar la reconciliación de EXECUTING
en worker/relay (vs on-demand) y el outbox/atomicidad estricta clave↔Tramo A/C
(ADR-006), el test T8 `/evaluate` (o su exclusión documentada por ser read-only) y
la higiene de sobrecargas de compatibilidad. B04 no se
declara "cerrado definitivo" hasta esos puntos.
