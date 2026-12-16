PLAN MAESTRO DE INGENIERÍA: FINGUARD → PRODUCTION LIVE (v3)

Repositorio: finguard-agentic-treasury-core (Rama: finguard-verification-contract-v1)
Propósito: Llevar FinGuard desde su diseño arquitectónico actual (~75 %) hasta Production Candidate (Gate F4) y Production Live Validated (Gate F5) mediante evidencia ejecutable en cada etapa.

Regla de Disciplina Operativa

Ningún Gate se da por cerrado hasta que sus pruebas técnicas Y sus escenarios funcionales de negocio pasen en verde en CI (mvn -B verify sobre PostgreSQL real) o en el entorno de despliegue correspondiente.

BLOQUE 0 — GATE F0: Reproducibilidad de CI, PostgreSQL Real y Esquema V3

• Propósito: Demostrar que GitHub Actions levanta PostgreSQL real, aplica Flyway V1 → V2 → V3 sin errores de checksum, valida JPA (ddl-auto=validate) y ejecuta pruebas de integración.
• Validación Técnica:
	• Workflow legado .github/workflows/ci-cd.yml eliminado.
	• V3__chain_serialization_and_state_guards.sql promovido sin tocar V1 ni V2.
	• AuthorizationProofEntity mapea authorization_id como nullable = true.
• Validación Funcional de Negocio:
	• Todo rechazo sin autorización válida queda registrado como DENY en authorization_proofs sin perder evidencia de auditoría.
	• Cualquier intento de alterar un estado terminal (CONFIRMED o FAILED) en execution_state es bloqueado directamente por trigger en PostgreSQL.

Prompt Específico — Bloque 0 (Gate F0)

text
Actúa como un Staff Backend Engineer especialista en Java 21, Spring Boot 3.2, Flyway y PostgreSQL. Ejecuta el Gate F0 para lograr un pipeline de integración reproducible sobre PostgreSQL real:

1. Elimina el archivo obsoleto `.github/workflows/ci-cd.yml` (que referencia `./finguard-agentic-core`). Revisa `.github/workflows/ci.yml` y asegúrate de que ejecute `mvn -B verify` levantando el servicio PostgreSQL para todos los tests de integración (`*IT.java`).
2. NO modifiques bajo ningún concepto `V1__init_authorization_tables.sql` ni `V2__execution_state.sql` (protege los checksums de Flyway).
3. Copia `finguard-backend/docs/drafts/V3__draft.sql` hacia `finguard-backend/src/main/resources/db/migration/V3__chain_serialization_and_state_guards.sql`.
4. Actualiza `AuthorizationProofEntity.java` para que el campo/columna `authorization_id` tenga `nullable = true`, garantizando compatibilidad con `spring.jpa.hibernate.ddl-auto=validate`.
5. Actualiza `AuthorizationProofIT.java` para probar contra PostgreSQL real que:
   a) Insertar dos proofs con el mismo `previous_proof_hash` lanza `DataIntegrityViolationException`.
   b) Se puede persistir un `AuthorizationProofEntity` con `decision = DENY` y `authorization_id = null`.
   c) El trigger `trg_execution_state_transition` impide modificar campos inmutables (`authorization_id`, `action_hash`, `idempotency_key`) o salir de estados terminales (`CONFIRMED`, `FAILED`).
Usa el código con precaución.

BLOQUE 1 — GATE F1: Invariantes Financieras y Concurrencia (ADR-001 a ADR-004)

• Propósito: Blindar AuthorizationService y TreasuryExecutionGateway contra TOCTOU, deadlocks, pérdida de evidencia DENY y colisiones de cadena criptográfica.
• Validación Técnica:
	• Orden estricto de bloqueo pesimista: Account (findByAccountIdForUpdate) → AuthorizationEntity (findByIdWithLock).
	• Reserva en Tramo A (EXECUTING / UNKNOWN), débito real únicamente en Tramo C (CONFIRMED).
	• Reintento acotado (máx. 3) ante colisión UNIQUE(previous_proof_hash) y persistencia de LOCK_TIMEOUT en transacción REQUIRES_NEW.
• Validación Funcional de Negocio:
	• Escenario Doble Gasto Concurrente: Cuenta con saldo inicial de $100.00 USD recibe 2 autorizaciones concurrentes de $60.00 USD cada una → exactamente 1 es aprobada/debitada (saldo final $40.00 USD) y 1 es denegada (Insufficient available balance after reservations) con su proof DENY firmado en la cadena.
	• Escenario Contención Extrema: 50 hilos concurrentes sobre la misma cuenta producen 0 sobregiros, 0 deadlocks y continuidad intacta de la cadena previous_proof_hash → proof_hash.

Prompt Específico — Bloque 1 (Gate F1)

text
Actúa como un Arquitecto de Sistemas Financieros en Java/Spring Boot. Implementa las invariantes de concurrencia y fondos (ADR-001, ADR-002, ADR-003 y ADR-004) en el núcleo de autorización y ejecución:

1. **Soporte de Reservas en `ExecutionState` (ADR-001):**
   - Crea `finguard-backend/src/main/resources/db/migration/V4__execution_state_reservation_fields.sql` añadiendo `source_account_id VARCHAR(100)` y `amount NUMERIC(19, 4)` a `execution_state` con índice `(source_account_id, status)`.
   - Actualiza `ExecutionState.java` con ambos campos y sobrecarga el constructor manteniendo compatibilidad con el constructor de 3 parámetros.
   - Añade en `ExecutionStateRepository.java` una consulta `@Query` que sume `amount` por `sourceAccountId` para estados `EXECUTING` y `UNKNOWN`.

2. **Orden de Locks y Manejo de Timeout en `AuthorizationService.java` (ADR-002 & ADR-004):**
   - En `verify()`, adquiere SIEMPRE bloqueo pesimista primero sobre `Account` (`accountRepository.findByAccountIdForUpdate`) y luego sobre `AuthorizationEntity` (`authorizationRepository.findByIdWithLock`).
   - Captura `PessimisticLockException`, `LockTimeoutException` y `PessimisticLockingFailureException` y persiste en una transacción independiente (`PROPAGATION_REQUIRES_NEW`) un `AuthorizationProof` con `decision = DENY`, `authorization_id = null` y razón `LOCK_TIMEOUT`.
   - Si `authorizationId` no existe en BD o su formato UUID es inválido, persiste el proof `DENY` con `authorization_id = null` sin lanzar excepción antes de guardar.

3. **Reserva en Tramo A vs Débito en Tramo C (ADR-001):**
   - En `AuthorizationService.verify()`, calcula `effectiveAvailable = account.getBalance() - reservedFunds(EXECUTING, UNKNOWN)` y valida solvencia sin modificar el saldo de la cuenta.
   - En `TreasuryExecutionGateway.verifyAndPrepare()` (Tramo A), guarda `ExecutionState` en estado `EXECUTING` con `sourceAccountId` y `amount` antes de liberar los locks.
   - En `TreasuryExecutionGateway.closeExecution()` (Tramo C), debita el saldo real (`accountRepository.debitBalance`) únicamente cuando `result.success()` sea true (`CONFIRMED`).

4. **Serialización de Cadena con Reintento Acotado (ADR-003):**
   - Implementa un bucle de hasta 3 reintentos al guardar `AuthorizationProofEntity`: si ocurre `DataIntegrityViolationException` por colisión en `previous_proof_hash`, relee la última cabeza de cadena, recalcula `proofHash` + firma Ed25519 y reintenta.

5. **Validación Técnica y de Negocio en `AuthorizationConcurrencyIT`:**
   - Implementa un test de negocio explícito: cuenta con $100.00 USD y 2 solicitudes concurrentes de $60.00 USD -> verifica que exactamente 1 termina en ALLOW/CONFIRMED (saldo final $40.00) y 1 en DENY por saldo insuficiente con su proof persistido.
   - Implementa el test de estrés de 50 hilos concurrentes verificando 0 sobregiros, 0 deadlocks y continuidad intacta de la cadena `previous_proof_hash -> proof_hash`.
Usa el código con precaución.

BLOQUE 2 — GATE F2: Eliminación de Bypasses, Idempotencia Real y Suite Web Activa

• Propósito: Eliminar cualquier ruta que rodee AuthorizationService o TreasuryExecutionGateway, persistir la idempotencia en PostgreSQL y reactivar TreasuryControllerWebLayerTest.
• Validación Técnica:
	• IdempotencyService respaldado por la tabla idempotency_keys (V1), sin ConcurrentHashMap.
	• TreasuryControllerService sin @Transactional envolviendo llamadas HTTP externas, bug de monto 0.00 en CONVERT_FX corregido y POST /accounts restringido a @Profile("!prod").
	• TreasuryControllerWebLayerTest sin @Disabled (0 tests deshabilitados en todo el repositorio).
• Validación Funcional de Negocio:
	• Reenviar exactamente la misma petición con el mismo X-Request-ID ejecuta la operación una sola vez sin doble débito.
	• Llamar a /api/v1/treasury/fx/convert produce una única conversión (eliminando la doble llamada detectada) y devuelve 403 FORBIDDEN ante autorizaciones expiradas o alteradas.

Prompt Específico — Bloque 2 (Gate F2)

text
Actúa como un Ingeniero Backend Senior en Spring Boot. Elimina los bypasses arquitectónicos, persiste la idempotencia en PostgreSQL y reactiva la suite web:

1. **Idempotencia Persistente en PostgreSQL:**
   - Crea `IdempotencyKeyEntity.java` y `IdempotencyKeyRepository.java` mapeados a la tabla `idempotency_keys` de `V1__init_authorization_tables.sql`.
   - Refactoriza `IdempotencyService.java` para eliminar `ConcurrentHashMap` y utilizar adquisición atómica en PostgreSQL (`tryAcquire`, `isDuplicate`, `registerRequest` con `PROPAGATION_REQUIRES_NEW` y captura de `DataIntegrityViolationException`).

2. **Alineación de `TreasuryControllerService.java` (Fixes D4 y D8):**
   - Elimina `@Transactional` del método orquestador `evaluateTreasury(...)` para que Tramo B (HTTP externo) ocurra fuera de transacciones de BD.
   - Corrige `AccountDecision.getRecommendedActions()` para que cuando `action == TreasuryActionType.CONVERT_FX` utilice `amount` en lugar de `amountNeeded` (que quedaba en `0.00`).
   - Reemplaza todos los `Long.valueOf(action.getAccountId())` + `findById(...)` por `accountRepository.findByAccountId(action.getAccountId())`.
   - Cablea `executeConvertFX(...)` para crear la autorización con `AuthorizationService.createAuthorization(...)` y delegar la ejecución completa a `TreasuryExecutionGateway.executeFxConversion(...)` (eliminando llamadas directas a `airwallexAPIService.executeFxConversion`).

3. **Hardening de `TreasuryController.java`:**
   - En `POST /api/v1/treasury/fx/convert`, elimina la segunda llamada redundante a `airwallexAPIService.executeFxConversion(...)` posterior a `executionGateway.executeFxConversion(...)` para evitar ejecuciones dobles ante el proveedor.
   - Anota `POST /api/v1/treasury/accounts` con `@Profile("!prod")` para prohibir la creación arbitraria de saldos en producción.

4. **Reactivación de `TreasuryControllerWebLayerTest.java` y Validación de Negocio:**
   - Elimina `@Disabled` de `TreasuryControllerWebLayerTest.java`, importa `ZeroHallucinationValidator.class` para probar las validaciones reales en la capa HTTP, alinea las aserciones JSON con `TreasuryEvaluationResponse` y agrega tests explícitos para `/api/v1/treasury/fx/convert` (HTTP 403 `DENIED` y HTTP 200 `CONFIRMED`).
   - Agrega un test de integración que demuestre que repetir una solicitud con el mismo `X-Request-ID` no genera un segundo débito ni segunda ejecución.
   - Actualiza `docs/KNOWN_FAILURES.md` marcando los fallos como resueltos.
Usa el código con precaución.

BLOQUE 3 — GATE F3: Resiliencia de Frontera Externa (REJECTED vs AMBIGUOUS)

• Propósito: Blindar la comunicación con Airwallex para distinguir fallos deterministas (4xx → REJECTED) de incertidumbre de red (Timeout / 5xx → AMBIGUOUS), proteger precisión decimal y refrescar tokens de forma thread-safe.
• Validación Técnica:
	• Timeouts explícitos (connectTimeout = 3s, readTimeout = 8s) en RestClient.
	• AirwallexTokenService con ReentrantLock, double-checked locking e invalidateToken() ante 401.
	• AirwallexAPIService enviando BigDecimal puro (sin .doubleValue()) y bloqueos pesimistas en AccountService.
• Validación Funcional de Negocio:
	• Escenario Rechazo Definitivo (422): La reserva en Tramo A se libera (FAILED) y los fondos vuelven a estar disponibles inmediatamente.
	• Escenario Timeout de Red en Tramo B: La ejecución pasa a UNKNOWN, los fondos permanecen bloqueados/reservados y un segundo intento de gastar ese saldo es denegado hasta que exista conciliación explícita.

Prompt Específico — Bloque 3 (Gate F3)

text
Actúa como un Staff SRE y Especialista en Integraciones Bancarias en Java. Endurece la integración con Airwallex y el manejo de fallos de red:

1. **Timeouts en `RestClient`:**
   - En la clase de configuración que define el bean `RestClient` para Airwallex, configura timeouts explícitos (`connectTimeout = 3s`, `readTimeout = 8s`) para evitar hilos bloqueados indefinidamente en Tramo B.

2. **Refresco Concurrente e Invalidación de Token en `AirwallexTokenService.java`:**
   - Reemplaza `synchronized` por `ReentrantLock` con double-checked locking, implementa `invalidateToken()` para limpiar credenciales ante HTTP 401, y soporta tanto el contrato oficial de Airwallex (`token` y `expires_at` ISO-8601) como `access_token` y `expires_in`.

3. **Clasificación Estricta `CONFIRMED` / `REJECTED` / `AMBIGUOUS` en `AirwallexAPIService.java`:**
   - Envía `source_amount` y `target_amount` como `BigDecimal` (elimina `.doubleValue()`).
   - Clasifica las respuestas de `POST /api/v1/fx/conversions` en `ExecutionResult` con `ExecutionOutcome`:
     * HTTP `2xx` con `status = SUCCESS|SETTLED` -> `CONFIRMED`.
     * HTTP `4xx` (`HttpClientErrorException`) -> `REJECTED` (invalidando token si es `401`), permitiendo a Tramo C marcar `FAILED` y liberar reserva.
     * `ResourceAccessException` (timeouts de conexión/lectura) o HTTP `5xx` (`HttpServerErrorException`) -> `AMBIGUOUS`, obligando a Tramo C a marcar `UNKNOWN` y retener la reserva para conciliación manual.
   - Conecta `TreasuryExecutionGateway.callProvider(...)` a este método estricto.
   - Agrega tests automatizados que demuestren ambos casos de negocio: (a) ante HTTP 422, `execution_state` pasa a `FAILED` y la reserva se libera; (b) ante `SocketTimeoutException` o HTTP 503, `execution_state` pasa a `UNKNOWN` y la reserva sigue bloqueando el saldo ante nuevos intentos.

4. **Protección TOCTOU en `AccountService.java`:**
   - Actualiza `updateBalance`, `reserveFunds` y `releaseReservedFunds` para leer la cuenta con `accountRepository.findByAccountIdForUpdate(accountId)` dentro de `@Transactional`.
Usa el código con precaución.

BLOQUE 3.5 — GATE F3.5: Demo Operativa End-to-End y Conciliación de UNKNOWN

• Propósito: Demostrar de punta a punta el ciclo de vida completo de una operación ambigua y su posterior resolución, evitando que el sistema pase tests unitarios pero falle ante una demostración o incidente operativo real.
• Validación Funcional y Operativa (La Demo Central de FinGuard):
	• Ejecución end-to-end contra PostgreSQL real demostrando:
Dinero disponible ($100) → Create Authorization ($60) → ALLOW (Reserva activa) → Timeout proveedor → UNKNOWN (Segundo intento de $60 es DENY) → Reconciliación → CONFIRMED (Debita a $40) / FAILED (Libera a $100).

Prompt Específico — Bloque 3.5 (Gate F3.5)

text
Actúa como un Principal Financial Systems Engineer. Implementa el flujo de conciliación de ejecuciones ambiguas (`UNKNOWN`) y la prueba de demostración operativa end-to-end (Gate F3.5):

1. **Servicio de Conciliación de Estados `UNKNOWN`:**
   - Añade en `TreasuryExecutionGateway.java` un método transaccional `reconcileUnknownExecution(String authorizationId, boolean settledAtProvider, String providerReference, String operatorReason)`:
     * Verifica que el `ExecutionState` actual esté estrictamente en estado `UNKNOWN` (si no lo está, rechaza con `IllegalStateException`).
     * Si `settledAtProvider == true`: bloquea la cuenta (`findByAccountIdForUpdate`), debita `state.getAmount()`, marca `state.confirm(providerReference)` y persiste auditoría.
     * Si `settledAtProvider == false`: marca `state.fail(operatorReason)` liberando automáticamente la reserva de fondos sin debitar la cuenta.
   - Expón un endpoint administrativo `POST /api/v1/treasury/executions/{authorizationId}/reconcile` en `TreasuryController.java` restringido a operadores autorizados.

2. **Prueba End-to-End de Ciclo Completo (`EndToEndReconciliationIT`):**
   - Implementa un test de integración contra PostgreSQL real que ejecute sin mocks internos la secuencia completa:
     1) Crear cuenta con $100.00 USD y crear `Authorization` por $60.00 USD.
     2) Ejecutar Tramo A (`ALLOW` + reserva activa) y simular timeout del proveedor en Tramo B -> verificar que `execution_state = UNKNOWN` y que una segunda solicitud concurrente de $60.00 USD es denegada (`DENY`) porque los $60.00 siguen retenidos.
     3) Ejecutar conciliación `settledAtProvider = true` -> verificar transición `UNKNOWN -> CONFIRMED` (permitida por trigger V3) y saldo final de cuenta en $40.00 USD.
     4) Repetir el flujo con una segunda cuenta de $100.00 USD donde la conciliación resuelve `settledAtProvider = false` -> verificar transición `UNKNOWN -> FAILED` y saldo disponible restaurado a $100.00 USD.
Usa el código con precaución.

BLOQUE 4 — GATE F4: Contrato MCP, Seguridad Zero-Trust y Observabilidad (Production Candidate)

• Propósito: Sincronizar eros-mcp-agent/server.py con el backend Java, reemplazar DevCallerContext por autenticación real en producción y habilitar métricas, logs estructurados y contenedores endurecidos para alcanzar el estatus de Production Candidate.
• Validación Técnica y Funcional:
	• eros-mcp-agent/server.py usa params, exige authorization_id en convert_fx, genera UUID RFC 4122 puro, envía Authorization: Bearer y devuelve AUTHORIZATION_DENIED ante HTTP 403.
	• DevCallerContext aislado en @Profile({"dev", "test", "demo"}); SecurityCallerContext activo en prod.
	• Micrometer Prometheus exponiendo finguard.authorization.decisions y finguard.execution.outcomes.
	• Contenedores non-root con healthcheck operativos en docker-compose.yml.

Prompt Específico — Bloque 4 (Gate F4)

text
Actúa como un Principal Platform & Security Engineer. Completa el cierre técnico y operativo para alcanzar el estatus de Production Candidate en `eros-mcp-agent` y `finguard-backend`:

1. **Alineación de Contrato HTTP en `eros-mcp-agent/server.py`:**
   - Actualiza `FinGuardClient.post(...)` para aceptar `params` de query string, enviar header `Authorization: Bearer ${FINGUARD_AGENT_TOKEN}` si la variable de entorno existe, y traducir HTTP `403` a `ToolError("AUTHORIZATION_DENIED", ...)` y HTTP `400` a `ToolError("POLICY_VALIDATION_FAILED", ...)` (en lugar de `INTERNAL_ERROR`).
   - En `convert_fx`, exige `authorization_id` (UUID validado) como argumento obligatorio y envía `authorizationId`, `sourceAccountId`, `targetCurrency` y `amount` vía `params` a `/api/v1/treasury/fx/convert`.
   - En `handle_create_account`, envía los parámetros vía `params` en lugar de `json_body`.
   - En `handle_evaluate_treasury`, genera `str(uuid.uuid4())` sin prefijos para cumplir estrictamente RFC 4122.

2. **Seguridad Zero-Trust y Secretos en `finguard-backend`:**
   - Restringe `DevCallerContext.java` con `@Profile({"dev", "test", "demo"})`. Implementa `SecurityCallerContext` para producción extrayendo identidad de agente/tenant desde `SecurityContextHolder` (Spring Security JWT/mTLS) y rechazando llamadores anónimos.
   - En `application.yml`, elimina valores por defecto inseguros en las propiedades críticas (`finguard.crypto.ed25519.private-key`, `airwallex.api-key`, `airwallex.client-id`) exigiendo variables de entorno con validación fail-fast al arrancar en perfil `prod`.

3. **Observabilidad (Micrometer + Prometheus + Auditoría):**
   - Añade `spring-boot-starter-actuator` y `micrometer-registry-prometheus` en `pom.xml`.
   - Registra métricas personalizadas en `AuthorizationService` (`finguard.authorization.decisions` con tags `decision` y `reason`) y en `TreasuryExecutionGateway` (`finguard.execution.outcomes` con tag `outcome`, destacando alertas para `AMBIGUOUS`/`UNKNOWN`).
   - Configura logging estructurado incluyendo `requestId`, `authorizationId` y `proofId` en el contexto MDC.

4. **Hardening de Contenedores y Prueba Integrada:**
   - Configura `finguard-backend/Dockerfile` y `eros-mcp-agent/Dockerfile` con usuario sin privilegios (`non-root`) y añade `healthcheck` en `docker-compose.yml`.
   - Agrega un test automatizado en Python (`pytest`) para `eros-mcp-agent/server.py` verificando que `convert_fx` envía `params` con `authorizationId` y traduce HTTP `403` a `AUTHORIZATION_DENIED`.
Usa el código con precaución.

BLOQUE 5 — GATE F5: Post-Deployment Validation (Staging → Canary → Production Live)

• Propósito: Validar que el Production Candidate sobrevive al despliegue real bajo tráfico controlado, rotación de secretos externos y monitoreo operativo continuo antes de abrir tráfico productivo completo.
• Flujo de Despliegue:
Staging (Sandbox Airwallex Real) → Canary (5 % tráfico / montos acotados) → Controlled Traffic → Production Live
• Criterios Objetivos de Salida a Producción Real (Go-Live SLOs):
	• 0 errores de reconciliación: Toda transacción que entre en UNKNOWN resuelve limpiamente hacia CONFIRMED o FAILED sin intervención directa en BD.
	• 0 inconsistencias de saldo: Auditoría periódica confirma que account.balance == inicial - SUM(execution_state.amount WHERE status = 'CONFIRMED') en el 100 % de las cuentas.
	• 0 UNKNOWN huérfanos: Ninguna ejecución permanece en estado UNKNOWN más allá del SLA operativo definido (ej. > 2 horas) sin disparar alerta crítica.
	• 100 % trazabilidad criptográfica: Cada decisión (ALLOW / DENY) tiene su registro firmado y encadenado verificable en authorization_proofs.
	• Telemetría activa: Endpoints /actuator/prometheus recolectando métricas de latencia, tasas de rechazo y alertas configuradas sobre LOCK_TIMEOUT y AMBIGUOUS.

Prompt Específico — Bloque 5 (Gate F5: Runbook Operativo y Auditoría Automatizada)

text
Actúa como un Staff SRE especialista en sistemas financieros. Prepara los artefactos operativos para el Gate F5 (Post-Deployment Validation) de FinGuard:

1. **Job / Endpoint de Auditoría de Invariantes de Saldo y Cadena:**
   - Implementa un verificador de integridad (`LedgerIntegrityAuditor`) que compruebe en modo solo lectura:
     a) Continuidad criptográfica de la cadena `authorization_proofs` (`previous_proof_hash` -> `proof_hash` y firma Ed25519).
     b) Ausencia de ejecuciones en estado `UNKNOWN` con antigüedad mayor al umbral configurable (`finguard.audit.max-unknown-age-minutes: 120`).
     c) Consistencia entre ejecuciones `CONFIRMED` y saldos de cuenta.
   - Expón un indicador de salud personalizado (`HealthIndicator`) en Spring Boot Actuator que reporte `DOWN` o alerta si detecta estados `UNKNOWN` vencidos o ruptura de cadena.

2. **Runbook Operativo (`docs/OPERATIONAL_RUNBOOK.md`):**
   - Documenta los procedimientos paso a paso para:
     1) Despliegue en Staging y Canary con rotación de llaves Ed25519 y credenciales de Airwallex vía variables de entorno/KMS.
     2) Protocolo de respuesta ante incidentes cuando se dispara una alerta de estado `UNKNOWN` (cómo consultar en Airwallex y ejecutar `POST /api/v1/treasury/executions/{authorizationId}/reconcile`).
     3) Checklist de verificación post-despliegue (SLOs: 0 inconsistencias de saldo, 100 % de proofs firmados, métricas Prometheus activas).
Usa el código con precaución.

Matriz Maestra de Control (Production Candidate → Live Scorecard)


Gate	Validación Técnica	Validación Funcional / Operativa	Hito Alcanzado
Gate F0	CI + PostgreSQL + Flyway V3 + JPA Validate	DENY sin auth persistido + trigger bloquea mutaciones	Base Reproducible
Gate F1	Locks Account → Auth + V4 + Retry cadena	$100 USD vs 2x $60 USD concurrentes → 1 aprobada ($40), 1 DENY	Núcleo Financiero Seguro
Gate F2	Idempotencia BD + Zero bypasses + Web tests activos	Reintento mismo X-Request-ID no duplica débito ni FX	Flujo Único Auditado
Gate F3	Timeouts RestClient + Token lock + BigDecimal	422 libera reserva (FAILED); Timeout retiene reserva (UNKNOWN)	Frontera Externa Resiliente
Gate F3.5	Servicio y endpoint de conciliación UNKNOWN	Demo E2E: ALLOW → Timeout → UNKNOWN → Reconcile → CONFIRMED/FAILED	Demo Operativa Validada
Gate F4	Contrato MCP + Auth Prod + Micrometer + Docker	Flujo completo MCP → Backend → BD → Airwallex endurecido	Production Candidate
Gate F5	LedgerIntegrityAuditor + Actuator + Runbook SRE	Staging → Canary: 0 inconsistencias saldo, 0 UNKNOWN huérfanos	Production Live

Guarda este documento en tu repositorio como docs/PRODUCTION_ROADMAP.md y, en cuanto vuelvas a tu PC, ejecuta el Prompt del Bloque 0 (Gate F0) y comparte aquí la salida de ci.yml en GitHub Actions para validar el primer cierre.
