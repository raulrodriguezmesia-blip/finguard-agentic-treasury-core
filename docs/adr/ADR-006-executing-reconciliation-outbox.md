# ADR-006 — Reconciliación de ejecuciones EXECUTING y atomicidad clave↔efecto (B04 cierre)

- **Estado:** Implementado (reconciliación on-demand + worker/relay `ExecutionReconciliationWorker` con ITs R1–R5 y W1–W4) — commits `4e26e39`, `686a3d1`.
  El **outbox completo** con clave de provider persistida y la atomicidad estricta clave↔Tramo A/C quedan como diseño futuro; el schedule está deshabilitado por defecto (`finguard.reconcile.enabled`) y se invoca manualmente o se habilita para ops.
- **Alcance:** cerrar B04 de forma exhaustiva: reconciliar ejecuciones
  `EXECUTING` huérfanas (proceso caído) y atomicidad estricta entre la clave de
  idempotencia y los Tramos A/C, sin doble efecto ni claves huérfanas.
- **Referencia:** ADR-005 (idempotencia), `B04_IDEMPOTENCY_IMPLEMENTATION_REPORT.md`,
  R3 (`9e8e04c`), `execution_state` (EXECUTING/CONFIRMED/FAILED/UNKNOWN),
  V7 (reserva `source_account_id`+`amount`), V8 (`audit_incidents`).
- **No fusiona** `finguard-b05-partial`. No toca Observabilidad. Sin push/deploy.

## Contexto

- `execution_state` (V7) guarda la reserva (`source_account_id`+`amount`) y el
  estado EXECUTING/CONFIRMED/FAILED/UNKNOWN. El gateway R3 crea la fila EXECUTING
  en Tramo A y la cierra en Tramo C (CONFIRMED con débito condicional, o
  FAILED/UNKNOWN sin débito). El `idempotency_key` de la fila es el
  `authorizationId` (R3), no el `X-Request-ID`.
- Si el proceso muere entre Tramo A (EXECUTING) y Tramo C (cierre), queda una
  ejecución EXECUTING con reserva contada y sin débito confirmado, y la clave de
  idempotencia en PROCESSING (o sin enlace, si el gateway no la recibió).
  Reconciliar sin re-ejecutar a ciegas es imprescindible para no duplicar el
  débito ni dejar reservas/colas incoherentes.

## Problema

- Un `EXECUTING` huérfano indica que el resultado del proveedor es desconocido.
  No se puede asumir CONFIRMED ni FAILED sin evidencia del proveedor.
- Re-ejecutar el `/fx/convert` con la misma autorización suele dar DENY
  (ya consumida) — no resuelve el EXECUTING. Re-ejecutar con otra autorización
  crearía un segundo efecto (double-spend/reserva duplicada).
- La clave de idempotencia (`X-Request-ID`) y el `authorizationId` (execution)
  son dimensiones distintas; sin un vínculo persistente explícito, reconciliar es
  ambiguo.

## Decisión (diseño)

1. **Clave de idempotencia en el execution_state (o vínculo explícito):**
   - Opción preferida: el gateway recibe/usa la clave de idempotencia (`X-Request-ID`
     o `auth:<authorizationId>`) y la almacena/liga al `execution_state` (requeriría
     columna aditiva V10 `idempotency_key_request` o reutilizar el campo existente
     con el valor de request). Mientras no, se usa `authorizationId` como clave de
     ejecución y se conserva la correspondencia request↔execución en el registro
     de idempotencia (`idempotency_keys`) si se añade columna opcional.
   - Para no romper el contrato actual y `ddl-auto=validate`, se propone **V10
     aditiva**: añadir `execution_state.request_id VARCHAR(255) NULL` (nullable,
     no obligatorio) para enlazar request↔ejecución sin afectar las existentes.

2. **Reconciliación de EXECUTING (al arranque / sobre demanda):**
   - Para cada `execution_state EXECUTING` con `updated_at` más antiguo que un
     umbral (p. ej. > TTL de ejecución/provider), se intenta **consultar al
     proveedor** usando la clave de idempotencia (la misma que usaría un reintento)
     para obtener el resultado real (CONFIRMED/FAILED/UNKNOWN).
   - Si el proveedor responde CONFIRMED → Tramo C (débito condicional) → CONFIRMED.
     Si FAILED/UNKNOWN → cerrar sin débito (FAILED/UNKNOWN), manteniendo la
     reserva en UNKNOWN/FAILED según política (UNKNOWN cuenta; FAILED no debita).
   - **Si no hay confirmación del proveedor** (no disponible/no responde): NO
     re-ejecutar ni asumir resultado; dejar `EXECUTING` y **marcar para
     reconciliación/manual** (evento en `audit_incidents`), nunca debitar ni
     confirmar a ciegas. La reserva sigue contando (EXECUTING) — conservadora.
   - Esto evita doble débito y claves huérfanas: no se re-ejecuta el efecto; se
     resuelve el resultado o se escala.

3. **Atomicidad clave↔efecto (outbox):**
   - Patrón outbox: al iniciar la ejecución, escribir la intención (outbox) en la
     misma transacción que Tramo A (consume+reserva EXECUTING+proof) con la clave
     de idempotencia y la clave de provider. Un worker/relay procesa el outbox,
     llamando al proveedor con la clave de idempotencia y escribiendo el resultado
     (Tramo C) idempotentemente. El `complete` de la clave ocurre al finalizar el
     outbox.
   - Alternativa más simple si no se adopta outbox completo: el gateway ya es
     atómico por tramo; añadir la reconciliación (punto 2) y un registro
     request↔execution (V10) para que un reintento reconcilie en vez de re-ejecutar.
   - Nunca dos efectos por clave: el `UNIQUE`/estado del execution_state y el
     procesamiento idempotente del outbox garantizan un solo cierre.

4. **Incidentes:** toda reconciliación (o su imposibilidad) emite evento en
   `audit_incidents` (V8) con tipo nuevo (p. ej. `EXECUTING_RECONCILED`,
   `EXECUTING_UNRESOLVED`) y correlación a execution_state/clave.

## Consecuencias / criterios de aceptación (pruebas)

- R1 (reinicio con EXECUTING y provider respondiendo CONFIRMED): reconciliación
  → CONFIRMED + 1 débito; clave COMPLETED; sin doble débito.
- R2 (EXECUTING sin confirmación del provider): permanece EXECUTING/flagged,
  sin débito, sin re-ejecución; incidente emitido.
- R3 (reintento de clave con ejecución ya CONFIRMED): REPLAY, sin nuevo efecto.
- R4 (clave↔efecto): un solo cierre por clave/evicción; no hay clave huérfana
  ni efecto doble.
- R5 (reservas): tras reconciliación, `disponible` (Σ EXECUTING/UNKNOWN) coherente
  con el débito aplicado.

## Riesgos / notas

- Requiere capacidad del proveedor para idempotencia por clave (o al menos consulta
  de estado); si no existe, el máximo seguro es "no re-ejecutar y escalar".
- V10 aditiva (si se adopta) para el vínculo request↔execution; mantener
  `ddl-auto=validate`.
- Umbral de reconciliación y TTL deben definirse según SLA del proveedor.
- No se modifica V1–V9 sin justificación; preferir aditiva.

## Próximos pasos
1. Aprobar ADR-006 y decidir V10 (vínculo request↔execution) y estrategia
   (outbox vs reconciliación-on-demand con consulta al provider).
2. Implementar `reconcileExecuting`/worker + V10 si aplica + ITs R1–R5.
3. Actualizar el informe de B04 y validar `clean verify`; commit local.
