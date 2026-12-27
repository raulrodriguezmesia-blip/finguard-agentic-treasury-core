# ADR-005 — Idempotencia Durable Coherente con R3 (B04)

- **Estado:** Propuesto (diseño). No implementado en este ADR.
- **Rama:** `b04-idempotency-design` (sobre `9e8e04c`, cierre R3).
- **Alcance:** B04 — idempotencia durable que sobreviva reinicio y funcione en
  múltiples instancias, coherente con las invariantes de R3 (atomicidad A/C,
  reservas V7, proofs V5, `execution_state.idempotency_key` inmutable,
  `audit_incidents` V8, aislamiento de tenant R2).
- **No se fusiona** `finguard-b05-partial` (`f27e24e`, WIP mezclado B03/B04/B05).
  Se reutiliza solo la entidad/repositorio/esquema V1 tras adaptación (ver
  `B04_IDEMPOTENCY_COMPATIBILITY_AUDIT.md`).

## Contexto

- R3 dejó la idempotencia **en memoria** (`ConcurrentHashMap` en
  `IdempotencyService`) para la ruta `/evaluate`; la ruta `/fx/convert` usa el
  gateway y no está protegida por idempotencia (acepta `X-Request-ID` pero no lo
  usa como clave de idempotencia).
- `TreasuryControllerService.executeAction()` construye el ID de sub-acción con
  `UUID.randomUUID()` (line 239) → un reintento del request padre genera
  sub-IDs nuevos y **rompe** la idempotencia a nivel de sub-acción.
- `execution_state.idempotency_key` es `NOT NULL`/`updatable=false`/inmutable
  (trigger V5): cada ejecución tiene una clave de idempotencia propia.
- `idempotency_keys` (V1) tiene `UNIQUE(tenant_id, idempotency_key)` y
  `CHECK(status IN ('PROCESSING','COMPLETED','FAILED'))`.

## Decisión

Implementar idempotencia **durable, atómica y tenant-scoped**, integrada con
la frontera transaccional de R3, con máquina de estados y replay. Principios:

1. **Una clave = una operación de negocio.** La clave es el `X-Request-ID`
   (tenant-scoped), nunca un ID aleatorio por sub-acción.
2. **Adquisición atómica** (check-then-act prohibido): la fila se crea con
   `INSERT … ON CONFLICT (tenant_id, idempotency_key) DO NOTHING` (o bloqueo
   `FOR UPDATE` sobre la fila) en la misma transacción que decide el flujo.
3. **Máquina de estados:** `PROCESSING → COMPLETED(response_body)` o
   `PROCESSING → FAILED`/`UNKNOWN`. Nunca liberar/repetir efecto en `UNKNOWN`
   sin decisión explícita.
4. **Atomicidad con R3:** la transacción que marca `COMPLETED` con
   `response_body` debe abarcar (o estar coordinada vía outbox con) Tramo A
   (consume autorización + reserva EXECUTING + proof) y Tramo C (débito
   condicional). El provider (Tramo B) permanece **fuera** de la transacción de
   BD; el estado `PROCESSING` cubre la llamada ambígua y `UNKNOWN` refleja el
   resultado sin re-ejecutar a ciegas.
5. **Sub-IDs deterministas:** si hay sub-acciones, su ID se deriva del request
   padre (p. ej. `HMAC/HASH(parentRequestId + actionType + índice)`), no
   `UUID.randomUUID()`, para que el reintento reutilice la misma identidad.
6. **Tenant:** la clave y la búsqueda usan el tenant autenticado
   (`TenantResolver.requireCurrentTenant()`), nunca un literal "default".
7. **Conflicto de payload:** si existe la clave con `request_hash` distinto →
   conflicto (409/422), no re-ejecutar ni devolver respuesta ajena.
8. **Replay:** misma clave + mismo hash + `COMPLETED` → devolver `response_body`
   almacenado (mismo status/cuerpo), sin re-ejecutar.
9. **Procesamiento concurrente:** misma clave + mismo hash + `PROCESSING` →
   `409/202` "en progreso" (no duplicar, no devolver respuesta ajena).
10. **UNKNOWN/timeout del proveedor:** no marcar COMPLETED ni re-ejecutar
    automáticamente; conservar el `execution_state`/estado para revisión o
    reintento controlado que reutilice la misma clave y el mismo execution_state.

## Diseño detallado

### 1. Esquema (usa V1, posible migración aditiva V9 solo si falta)
- Reutilizar `idempotency_keys` (V1): `tenant_id`, `idempotency_key`,
  `request_hash CHAR(64)`, `status`, `response_body TEXT`, `created_at`,
  `expires_at`, `UNIQUE(tenant_id, idempotency_key)`.
- Ajustes sugeridos (aditivos): índice en `expires_at` (ya existe), y si se
  requiere rastro de ejecución, columna opcional `execution_state_id UUID`
  nullable para enlazar la clave con la ejecución R3 (no obligatoria si se usa
  `execution_state.idempotency_key` como vínculo). No modificar V1–V8 sin
  justificación; preferir V9 aditiva si se añade algo.

### 2. Servicio de idempotencia (reemplaza el in-memory)
- `begin(requestId, tenant, requestHash) → BeginResult` (atomico):
  - INSERT `PROCESSING` (ON CONFLICT DO NOTHING). Si insertó → `STARTED`.
  - Si conflicto: SELECT la fila; comparar `request_hash`:
    - igual + COMPLETED → `REPLAY(response_body)`;
    - igual + PROCESSING → `IN_PROGRESS`;
    - distinto → `CONFLICT`.
- `complete(requestKey, responseBody, status)` → `UPDATE … SET status='COMPLETED',
  response_body=? WHERE id=? AND status='PROCESSING'` (condicional; si 0 filas,
  ya no era PROCESSING → no sobrescribir).
- `fail/requestUnknown(...)` → transición a `FAILED`/`UNKNOWN` (según caso),
  condicional sobre `PROCESSING`.
- TTL/expiración: `deleteExpired` (como V1) con TTL >= ventana de reintento;
  documentar que el reintento debe ocurrir dentro de la ventana.

### 3. Integración con la ruta `/evaluate` (TreasuryControllerService)
- En `evaluateTreasury(requestId, …)`: obtener tenant; `begin(...)` con
  `requestHash = SHA-256(canonical payload)`. Si `REPLAY` → devolver respuesta
  almacenada. Si `IN_PROGRESS`/`CONFLICT` → responder apropiado.
- **Corregir sub-IDs:** `executeAction` debe derivar el ID de sub-acción de forma
  determinista (`hash(parentRequestId + actionType + scope)`), no
  `UUID.randomUUID()`. Cada sub-acción usa su propia clave derivada (o la clave
  del request si el efecto es todo-o-nada). Registro `complete` al finalizar.
- El registro `complete` debe ocurrir en la **misma transacción** que el efecto
  (o con outbox), para que clave y efecto no diverjan.

### 4. Integración con la ruta `/fx/convert` (gateway R3)
- Opción A (recomendada si el gateway ya tiene `authorizationId` de un solo
  uso): la clave natural es la `authorizationId` (consumo único). Documentar
  que el reintento con la misma autorización es DENY "already consumed"
  (idempotencia por consumo) y **no** re-ejecuta. Añadir, si se quiere replay
  de respuesta, almacenar `response_body` en `idempotency_keys` keyed por
  `X-Request-ID` y devolverlo en replay.
- Opción B (si se exige idempotencia por `X-Request-ID` independiente de la
  autorización): envolver la ejecución en `begin/complete` y, en Tramo A
  (`doVerify`/gateway), garantizar que la clave y la reserva/proof sean
  atómicas; coordinar con `execution_state.idempotency_key`.
- En cualquier caso, **no** duplicar el efecto: el gate de idempotencia debe
  estar antes de Tramo A y el `complete` con el resultado de Tramo C (o outbox).

### 5. Orden de bloqueos y locks
- Si se adquiere un lock sobre la fila de idempotencia, hacerlo **antes** de
  cuenta/autorización y en el orden definido (idempotency → account →
  authorization) o evitar locks de idempotencia usando `ON CONFLICT` sin bloqueo
  extra, para no introducir ciclos con el orden de R3 (Account→Authorization).
- El timeout de lock financiero (`SET LOCAL lock_timeout`) no debe aplicarse a
  la fila de idempotencia de forma que masacree el flujo; usar timeout propio y
  corto para la adquisición.

### 6. Incidentes y auditoría (V8)
- Registrar incidentes: conflicto de clave con payload distinto, reintento en
  PROCESSING, y transición a UNKNOWN por proveedor, con correlación a
  `execution_state`/proof cuando aplique.

## Matriz de pruebas (criterios de aceptación de B04)

| # | Escenario | Esperado |
|---|---|---|
| T1 | Mismo request + mismo payload, secuencial | 1 efecto; 2ª vez = replay de respuesta almacenada |
| T2 | Mismo request + payload distinto | Conflicto (409/422), 0 efectos nuevos |
| T3 | Concurrente (N hilos, misma instancia) | Exactamente 1 efecto; restos 409/202/replay; sin doble débito/proof |
| T4 | Concurrente (2 instancias / 2 contexts) | Unicidad por BD; 1 efecto; sin duplicados |
| T5 | Reinicio de proceso entre request y efecto | Clave duradera; sin doble efecto al reintentar |
| T6 | Reinicio tras COMPLETED | Replay devuelve respuesta; sin re-ejecutar |
| T7 | Provider timeout/AMBIGUOUS | No doble efecto; estado UNKNOWN/procesing coherente; reintento controlado reutiliza clave/execution_state |
| T8 | Integración R3 `/evaluate` con sub-acciones | Claves deterministas; 1 efecto por sub-acción; reserva/proof consistentes |
| T9 | Integración R3 `/fx/convert` | Idempotencia por autorización (o X-Request-ID) sin doble ejecución; reserva/débito/proof consistentes |
| T10 | Tenant isolation | Clave scoped por tenant; cross-tenant no colide ni filtra |

Cada prueba debe correr contra PostgreSQL real (Testcontainers) y, donde aplique,
con dos contexts/instancias. Criterio de aceptación: 0 dobles efectos, 0
inconsistentes clave↔efecto, y R3 sigue en 97/97.

## Riesgos / notas
- El patrón outbox puede ser necesario si el provider no es transaccional con la
  BD; decisión a tomar al implementar (probar T7/T9).
- TTL vs ventana de reintento: definir y documentar.
- `ddl-auto: validate` exigirá que cualquier cambio de esquema (V9) coincida con
  la entidad; preferir aditivo.
- No modificar V1–V8 sin justificación; el esquema de idempotencia ya existe en V1.

## Próximos pasos
1. Validar este ADR (aprobar/discusir).
2. Implementar en `b04-idempotency-design`: `IdempotencyService` durable con
   `begin/complete/fail`, sub-IDs deterministas, integración `/evaluate` y
   `/fx/convert`, migración V9 aditiva solo si hace falta.
3. Añadir las pruebas T1–T10 (PostgreSQL real; T4/T5 con dos contexts/reinicio).
4. Validar R3 97/97 + B04; commit local; no push/deploy; no fusionar
   `finguard-b05-partial`.
