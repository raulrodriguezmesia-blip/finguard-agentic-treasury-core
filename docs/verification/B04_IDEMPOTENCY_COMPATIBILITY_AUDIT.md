# B04 (Idempotencia Durable) — Auditoría de Compatibilidad sobre R3

> **Auditoría, no implementación.** No se fusiona `finguard-b05-partial`
> (`f27e24e`, WIP con mezcla B03+B04+B05). No se modifica lógica de R3.
> Objetivo: determinar qué reutilizar, qué es incompatible con R3 y qué
> pruebas/diseño hacen falta para idempotencia durable real (multi-instancia
> y reinicio) coherente con las invariantes de R3.

- **Rama de referencia:** `finguard-b05-partial` @ `f27e24e`
- **Base R3:** `dafae27` (HEAD del cierre R3), commit de cierre R3 `9e8e04c`
- **Alcance:** solo inspección y recomendación.

---

## 1. Qué contiene realmente `finguard-b05-partial`

Es un commit **WIP de línea base** (`f27e24e` "WIP: preserve B03+B04+B05 working
changes for baseline reconciliation") con **46 archivos** vs `dafae27`
(+1585 / −2510). No es una rama limpia de B04: incluye cambios de CI/failsafe/
Trivy, reescrituras de seguridad (`TenantResolver`, `SecurityConfig`,
decoders/validators JWT`, `TestJwtFactory`, `TreasuryControllerWebLayerTest`
grandes), y **revierte/parcialmente reemplaza** piezas de R1/R2/R3.

Piezas **atribuibles a B04 (idempotencia)**:
- `model/IdempotencyKey.java` — entidad JPA (`idempotency_keys`).
- `repository/IdempotencyKeyRepository.java` — `findByTenantIdAndIdempotencyKey`, `deleteExpired`.
- `service/IdempotencyService.java` — versión durable (reemplaza la in-memory de R3).
- `docs/verification/BLOCK04_IDEMPOTENCY_REPORT.md`.

Otras modificaciones en la rama son **B02/B03/CI/seguridad** y **no deben**
importarse tal cual (ver §4).

## 2. Hallazgos sobre el código de idempotencia de B04

### 2.1 Lo que está bien (reutilizable)
- `idempotency_keys` **existe en V1** con
  `UNIQUE (tenant_id, idempotency_key)` y `CHECK (status IN ('PROCESSING','COMPLETED','FAILED'))`
  + índice en `expires_at`. Por tanto la **unicidad a nivel de BD está definida**
  y el `catch (DataIntegrityViolationException)` en `registerRequest` es
  significativo (protege contra inserción concurrente).
- La entidad `IdempotencyKey` mapea `tenant_id`, `idempotency_key`,
  `request_hash` (char64), `status`, `response_body`, `created_at`, `expires_at`.
  El **hash SHA-256 del payload** y el **TTL 24h** son la dirección correcta.
- `IdempotencyKeyRepository` es adecuado (`findByTenantIdAndIdempotencyKey`,
  `deleteExpired`).

### 2.2 Problemas / incompatibilidades con R3 (críticos)

1. **Aislamiento de tenant violado:** `IdempotencyService` usa un
   `DEFAULT_TENANT = "default"` **hardcodeado** en `isDuplicate`/`registerRequest`.
   Eso agrupa tenants en la clave `default` y **rompe R2** (aislamiento).
   Debe usar el tenant autenticado (`TenantResolver.requireCurrentTenant()`)
   como parte de la clave y de la búsqueda.

2. **No detecta el mismo key con payload distinto:** `registerRequest` calcula
   `request_hash` pero **nunca lo compara** contra el existente. Un replay con
   la misma clave y cuerpo distinto debe ser **conflicto (409/422)**, no
   "duplicado silencioso". Falta la comparación `request_hash`.

3. **Sin flujo COMPLETED/replay ni transición de estado:** `status` permanece
   `PROCESSING`; no hay marcado `COMPLETED` con `response_body` ni reenvío de la
   respuesta cached. Hoy solo "no re-ejecuta", sin devolver la respuesta original.
   Para idempotencia durable útil se necesita `PROCESSING → COMPLETED (response_body)`
   y reenvío del almacenado; y `PROCESSING` en lectura concurrente → respuesta
   "en progreso" (409/202), no skip silencioso.

4. **TOCTOU / adquisición no atómica:** `isDuplicate` y `registerRequest` son
   `@Transactional` separados (check-then-insert). La unicidad de BD mitiga la
   inserción concurrente, pero no hay "adquisición atómica PROCESSING→COMPLETED".
   Se necesita `INSERT ... ON CONFLICT` / bloqueo y máquina de estados atómica,
   idealmente en la **misma transacción** que el efecto financiero (ver §4).

5. **Desajuste de identidad clave:** `execution_state.idempotency_key` es
   `NOT NULL`, `updatable = false` y **inmutable** (trigger V5). La entidad de
   idempotencia usa `idempotency_key` del **request**. Hay que definir y
   documentar la relación: ¿la clave de request = `idempotency_key` del
   execution_state, o se deriva? Si se generan sub-IDs nuevos por intento, la
   inmutabilidad de `execution_state.idempotency_key` y la unicidad del request
   se descoordinan.

6. **Punto crítico: `TreasuryControllerService.executeAction` genera sub-IDs con
   `UUID.randomUUID()`** (`parentRequestId + "_" + action + "_" + randomUUID()`).
   Con un reintento del request padre se generan **sub-IDs nuevos** → la
   idempotencia por request **no se sostiene** entre reintentos. Los IDs de
   sub-acción deben derivarse **determinísticamente** del request padre (p. ej.
   HMAC/hash de `parentRequestId + actionType`), no aleatorios.

7. **Integración con R3 incompleta / ausente en la ruta `/fx/convert`:**
   - En R3 (`dafae27`), `IdempotencyService` (in-memory) se usa solo en
     `TreasuryControllerService.evaluateTreasury` (ruta `/evaluate`).
   - La ruta de ejecución financiera R3 (`/fx/convert` → `TreasuryExecutionGateway`
     6-arg + Tramo A/C + proof chain) **no** está protegida por idempotencia.
   - No hay orquestación atómica entre la clave de idempotencia, la reserva
     (`execution_state EXECUTING`, V7), el débito condicional (Tramo C) y los
     proofs/cadena (V5). Sin eso, "idempotente" y "atómico financiero" pueden
     divergir (clave registrada pero efecto falla, o efecto aplicado sin clave).
   - Falta enlazar la clave de idempotencia a `execution_state.idempotency_key`
     y a `audit_incidents` (V8) para conflictos/UNKNOWN.

8. **`clearAll()` borra todas las filas** (utilidad de test) — no para
   producción; conviene restringir/nombrar como test-only.

9. **Cobertura de pruebas inadecuada (propio riesgo del reporte B04):**
   el reporte declara PASS pero §8 admite que **no hay pruebas dedicadas** de
   idempotencia: duplicado simple, payload conflictivo, concurrente, reinicio,
   dos instancias, y timeout/AMBIGUOUS (¿reintentar o no?). Sin esas pruebas
   el "PASS" no evidencia las propiedades para las que existe B04.

## 3. Incompatibilidades concretas con R3 (checklist)

| Aspecto R3 | Requerimiento para B04 | Estado en `f27e24e` |
|---|---|---|
| Reserva V7 (`EXECUTING` + cuenta/importe) | Idempotencia debe ser atómica con Tramo A (reserva+proof+consume) | Desacoplado (servicio aparte, sin tx compartida) |
| Débito condicional Tramo C | Un solo efecto por clave, incl. CONFIRMED vs UNKNOWN | No integrado |
| Orden de bloqueos (Account→Auth) | Si la clave se adquiere con lock, respetar el orden y no introducir ciclos | Sin locks de idempotencia definidos |
| `SET LOCAL lock_timeout` / DENY LOCK_TIMEOUT | Timeout de idempotencia no debe colarse en el lock financiero | No aplica/descrito |
| `audit_incidents` V8 | Incidentes de conflicto de clave/UNKNOWN/reintento | No integrado |
| `execution_state.idempotency_key` (inmutable) | Clave de request ↔ execution_state bien definida | Desalineada (sub-IDs aleatorios) |
| Aislamiento de tenant (R2) | Clave scoped por tenant real | `DEFAULT_TENANT="default"` (viola) |
| Cadena de proofs V5 | Idempotencia no debe romper `UNIQUE(previous_proof_hash)` | No afecta (distinta tabla), pero debe probarse en flujo combinado |
| Proveedor fuera de tx (R3 Tramo B) | Estado PROCESSING/COMPLETED alrededor de la llamada al proveedor | No modelado (sin estado alrededor del provider) |

## 4. Qué NO reutilizar de `f27e24e` sin revalidación
- Cambios de seguridad/JWT (`TenantResolver`, `SecurityConfig`, decoders/validators,
  `TestJwtFactory`, tests web layer): mezclados y potencialmente incompatibles con
  el R3 vigente (JWT/RBAC/tenant de R2). Revisar antes de cualquier import.
- `pom.xml` (quita 15 líneas), `application.yml` (+6), `TreasuryController`
  (+68)/`FinGuardExceptionHandler` (+45), `TreasuryControllerService` (+130/−),
  `AccountService` (+57/−): probar contra R3 (compilación + tests R3 97/97)
  antes de adoptar.
- El reporte B04 declara `clean verify` verde a su base, **pero no es la base R3
  actual**; sus conteos (59) no corresponden a R3 (97).

## 5. Diseño recomendado para idempotencia durable (B04), coherente con R3

Principio: **una transacción de negocio = una clave de idempotencia**, con
adquisición atómica y máquina de estados, y el efecto financiero dentro de la
misma frontera (o coordinado explícitamente) para no divergir clave/efecto.

1. **Clave:** `idempotency_key` del request (header `X-Request-ID`), scoped por
   **tenant real** (`TenantResolver`), con `UNIQUE(tenant_id, idempotency_key)`
   (ya en V1).
2. **Adquisición atómica:** `INSERT ... ON CONFLICT (tenant_id, idempotency_key)
   DO NOTHING` (o bloqueo) para crear la fila `PROCESSING` en una transacción;
   si conflicto → leer la fila existente y decidir:
   - mismo `request_hash` + `COMPLETED` → **replay** de `response_body` (200/201 original);
   - mismo `request_hash` + `PROCESSING` → **409/202** "en progreso" (no re-ejecutar);
   - distinto `request_hash` → **422/409** "key reutilizada con payload distinto".
3. **Atomicidad con el efecto (R3):** la transacción que registra `COMPLETED` con
   `response_body` debe abarcar (o ser coordinada con) el Tramo A (consume+
   reserva EXECUTING+proof) y el Tramo C (débito condicional) o un patrón outbox
   para el provider. Mínimo: la fila de idempotencia y el `execution_state`
   (con `idempotency_key` inmutable) se crean/consultan en la misma unidad
   transaccional, respetando el orden de bloqueos de R3. El provider (Tramo B)
   permanece fuera de la transacción de BD; el estado `PROCESSING` cubre la
   llamada ambígua y `UNKNOWN` se refleja para no re-ejecutar a ciegas.
4. **Sub-IDs deterministas:** los IDs de sub-acción deben derivarse del request
   padre (hash), no `UUID.randomUUID()`, para que el reintento reutilice la misma
   identidad.
5. **Reintento/UNKNOWN:** si el resultado es AMBIGUO/UNKNOWN, **no** marcar
   COMPLETED ni re-ejecutar automáticamente; marcar el estado para revisión y,
   si se reintenta, reutilizar la misma clave y el mismo `execution_state`
   (idempotente) en lugar de crear efecto nuevo.
6. **Vencimiento:** TTL 24h con limpieza (`deleteExpired`), pero la ventana de
   reintento/reproceso debe ser >= TTL; documentar.
7. **Observabilidad:** incidentes V8 para conflicto de clave, reintento en
   PROCESSING, y desconocimiento; métricas de replays/duplicados.
8. **Pruebas obligatorias (B04 cierre):**
   - mismo request + mismo payload → un solo efecto (1 débito/1 proof), replay devuelve respuesta original;
   - mismo request + payload distinto → conflicto (no efecto);
   - concurrente (N hilos/múltiples instancias) → exactamente un efecto, los demás 409/202/replay;
   - reinicio de proceso entre request y efecto → clave duradera, sin doble efecto;
   - múltiples instancias (2 contexts/contenedores) → unicidad por BD;
   - timeout/AMBIGUOUS del proveedor → no doble efecto, estado correcto;
   - integración con R3: clave + reserva + proof + débito consistentes; y
     `execution_state.idempotency_key` inmutable respetado.

## 6. Recomendación (senior)

- **No fusionar `f27e24e`.** Reutilizar solo, tras adaptación: la entidad
  `IdempotencyKey`, el repositorio y el esquema V1 (UNIQUE/CHECK) — son la base
  correcta. **No** adoptar tal cual el `IdempotencyService` (DEFAULT_TENANT,
  sin comparación de hash, sin COMPLETED/replay, TOCTOU) ni el
  `TreasuryControllerService` con sub-IDs aleatorios.
- **Revalidar contra R3 (97/97)** cualquier cambio de seguridad/CI/pom antes de
  importar; `f27e24e` mezcla B02/B03/CI/seguridad y revierte piezas de R1/R2/R3.
- **B04 se cierra** implementando (en una rama propia, no desde la rama WIP):
  adquisición atómica + máquina de estados + replay + comparación de hash,
  tenant-scoped, integrando con Tramo A/C y `execution_state.idempotency_key`,
  y **con las pruebas de §5.8** (concurrencia, reinicio, multi-instancia,
  payload conflictivo, UNKNOWN). Solo entonces PASS con evidencia.
- Secuencia: auditoría (esta) → diseño/ADR → implementación en rama nueva →
  pruebas B04 → validación R3+verificación → commit local (sin push/deploy).

## 7. Veredicto de la auditoría

- **Reutilizable (con adaptación):** entidad `IdempotencyKey`, repositorio,
  esquema V1 (`UNIQUE(tenant_id, idempotency_key)`, CHECK de status, TTL).
- **No reutilizable tal cual:** `IdempotencyService` (tenant hardcodeado, sin
  hash-compare/ COMPLETED/replay, TOCTOU), sub-IDs aleatorios en
  `TreasuryControllerService`, y cualquier cambio de seguridad/CI/pom de la rama
  WIP sin revalidación contra R3.
- **Integración con R3: ausente/incompleta** en `/fx/convert`; requiere
  orquestación atómica (o outbox) entre clave, reserva (V7), proofs (V5) y
  débito (Tramo C), más `execution_state.idempotency_key` y `audit_incidents` (V8).
- **B04: NO listo para PASS** según la evidencia disponible (sin pruebas
  dedicadas de concurrencia/reinicio/multi-instancia/payload conflictivo/UNKNOWN).
  Es un punto de partida, no una implementación cerrada.
