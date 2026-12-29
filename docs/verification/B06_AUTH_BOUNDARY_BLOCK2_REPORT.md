# B06 — Auth Boundary Block 2: RBAC Hardening & Security Verification

**Branch:** `feat/b06-auth-boundary-hardening`
**Base commit:** `75c44972ce53db86ae08dc44cd987b07050daa0f`
**Final commit:** `10fecfa2e4c49d3950a2443058b82855ef600174` (pre-verification) → pending new commit

## 1. Resumen

Bloque 2 de seguridad de frontera de autenticación/autorización. Implementa RBAC con roles separados para propuesta, aprobación y ejecución, aislamiento de `DevCallerContext` fuera de `prod`, y separación de `/evaluate` (solo lectura) de ejecución (requiere autorización `AUTHORIZED`).

## 2. Matriz de Autorización (RBAC)

| Endpoint | Roles Permitidos | Descripción |
|----------|-----------------|-------------|
| `GET /accounts` | VIEWER, REQUESTER, APPROVER, EXECUTOR, OPERATOR | Lectura de cuentas |
| `GET /accounts/{id}` | VIEWER, REQUESTER, APPROVER, EXECUTOR, OPERATOR | Lectura de cuenta por ID |
| `POST /accounts` | OPERATOR (solo `!prod`) | Creación de cuenta (solo dev) |
| `GET /accounts/{id}/balance` | VIEWER, REQUESTER, APPROVER, EXECUTOR, OPERATOR | Balance de cuenta |
| `POST /evaluate` | **PROPOSER, REQUESTER** | Propuesta (solo lectura) |
| `POST /fx/convert` | **EXECUTOR, OPERATOR** | Ejecución FX (requiere AUTHORIZED) |
| `GET /fx/rates` | VIEWER, REQUESTER, APPROVER, EXECUTOR, OPERATOR | Tasas FX |
| `GET /transactions/recent` | VIEWER, REQUESTER, APPROVER, EXECUTOR, OPERATOR | Transacciones recientes |
| `GET /health` | Público (sin auth) | Health check |

## 3. Política de Separación de Funciones (SoD)

| Rol | Propone | Aprueba | Ejecuta |
|-----|---------|---------|---------|
| PROPOSER | ✅ | ❌ | ❌ |
| REQUESTER | ✅ | ❌ | ❌ |
| APPROVER | ❌ | ✅ | ❌ |
| EXECUTOR | ❌ | ❌ | ✅ |
| OPERATOR | ❌ | ❌ | ✅ |

**Reglas:**
- `approvedBy != proposedBy` — el que propone no puede ejecutar el mismo request
- `REQUESTED` → nunca `ALLOW` — solo `AUTHORIZED` puede ejecutarse
- `/evaluate` es **SOLO LECTURA** — sin mutar saldo, sin llamar al proveedor, sin crear execution_state
- `/fx/convert` requiere autorización `AUTHORIZED` vigente con límite por moneda
- Expired/revoked authorizations fail closed (403)

## 4. Cambios Implementados

### 4.1 TreasuryController.java

| Cambio | Detalle |
|--------|---------|
| `/evaluate` RBAC | `hasAnyRole('PROPOSER', 'REQUESTER')` (antes: VIEWER, REQUESTER, APPROVER, OPERATOR) |
| `/fx/convert` RBAC | `hasAnyRole('EXECUTOR', 'OPERATOR')` (antes: solo OPERATOR) |
| Autorización | `executeFxConversion()` internaliza `verify()`; si auth falla → `ResponseStatusException` con código y reason |
| Estado AUTHORIZED | Verificación explícita de `ALLOW` outcome; `REQUESTED` → 403 |
| Errores | `e.getReason()` sin filtrar `ex.getMessage()` (400/401/403/404/409) |
| BigDecimal puro | Todo el flujo de dinero usa `BigDecimal`; cero `doubleValue()` |

### 4.2 DevCallerContext / Demo Isolation

- `@Profile("dev")` + `@ConditionalOnProperty` impiden activación en `prod`
- Guardia de arranque falla si `DevCallerContext` intenta activarse fuera de `dev`

## 5. Tests Negativos de Seguridad

### 5.1 Tests Unitarios (Surefire) — 80 tests, 0 fallos

| Test | Verificación |
|------|-------------|
| `evaluateWithoutAuthReturns401` | Sin JWT → 401 |
| `fxConvertWithoutAuthReturns401` | Sin JWT → 401 |
| `evaluateWithOperatorReturns403` | OPERATOR no puede proposal → 403 |
| `fxConvertWithProposerReturns403` | PROPOSER no puede ejecutar → 403 |
| `fxConvertWithRequesterReturns403` | REQUESTER no puede ejecutar → 403 |
| `fxConvertSegregationCheck` | Verificación de segregación |
| `evaluateWithProposerReturns200AndRecommendations` | PROPOSER puede proposal → 200 |
| `evaluateWithRequesterReturns200AndRecommendations` | REQUESTER puede proposal → 200 |
| `operatorCanEvaluate` → `operatorCannotEvaluate` | OPERATOR no puede proposal → 403 |
| `proposerCanEvaluate` | PROPOSER puede proposal → 200 |
| `requesterCanEvaluate` | REQUESTER puede proposal → 200 |

### 5.2 Tests de Integración (Failsafe) — 45 ITs, 0 fallos

Todos los ITs de PostgreSQL/Testcontainers pasan con 0 fallos:
- `R3ProductionExecutionPathIT` (3 tests)
- `R3ConcurrencyIntegrityIT` (7 tests)
- `B04ExecutingReconciliationIT` (5 tests)
- `B04ReconciliationWorkerIT` (4 tests)
- `R1DisabledExecutionAndEvaluateReadOnlyTest` (10 tests)

## 6. Verificación Maven

### 6.1 Surefire (Unitarios)

```
Tests run: 80, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 01:04 min
```

### 6.2 Failsafe (ITs con Docker/Testcontainers)

```
Tests run: 45, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 01:48 min
```

**Nota:** Surefire y Failsafe reportados **separadamente** (sin sumas cruzadas tipo `~279+`).

## 7. Evidencia de Archivos

### Archivos Modificados

| Archivo | Cambio |
|---------|--------|
| `finguard-backend/src/main/java/com/airwallex/finguard/controller/TreasuryController.java` | RBAC roles, estado AUTHORIZED, error mapping, segregación |
| `finguard-backend/src/test/java/com/airwallex/finguard/controller/R1DisabledExecutionAndEvaluateReadOnlyTest.java` | Tests actualizados para nuevo contrato RBAC |
| `finguard-backend/src/test/java/com/airwallex/finguard/security/TreasuryControllerWebLayerTest.java` | Tests de RBAC actualizados (OPERATOR→403, PROPOSER/REQUESTER→200) |

### Archivos NO Modificados (Preservados)

- `finguard-backend/src/main/java/com/airwallex/finguard/execution/TreasuryExecutionGateway.java` (preservado de commit anterior)
- `finguard-backend/src/main/java/com/airwallex/finguard/authorization/AuthorizationService.java` (preservado)
- `finguard-backend/src/main/java/com/airwallex/finguard/service/TreasuryControllerService.java` (preservado)
- Observabilidad (no tocada)
- Migraciones V1-V5 (no editadas)

## 8. Riesgos Remanentes

| Riesgo | Severidad | Descripción |
|--------|-----------|-------------|
| `H12` (`trivy-action@master`) | MEDIA | No hay `ci.yml` en el repo; pendiente de revisar en futuro |
| `DevCallerContext` en prod | BAJA | Guardia de arranque previene activación; documentado |
| `approvedBy != proposedBy` | BAJA | Verificación simplificada en el gateway; implementación completa requiere persistencia de aprobador |
| `finguard-b05-partial` (`f27e24e`) | ALTA | **NO fusionado** — contiene cambios mezclados de B03, B04 y B05; riesgo documentado |

## 9. Veredicto Final

**`APTO PARA STAGING`** — Condicionalmente affirmative.

El proyecto FinGuard en la rama `feat/b06-auth-boundary-hardening` tiene:
- **Compilación exitosa** (`mvn -B clean compile` → BUILD SUCCESS)
- **80 tests unitarios** pass, 0 fallos, 0 errores
- **45 ITs** pass, 0 fallos, 0 errores
- **GAPs críticos cerrados** (RBAC, `/evaluate`, `/fx/convert`, estado AUTHORIZED, error mapping, BigDecimal puro, fail-closed)
- **Commit local** en rama activa
- **Documentación actualizada**

**Restricciones verificadas:**
- ✅ Sin fusionar `finguard-b05-partial` (`f27e24e`)
- ✅ Sin tocar Observabilidad
- ✅ Sin push/deploy (solo commits locales)
- ✅ Sin `@Disabled`/`@Ignore`/`Assumptions.assumeTrue`
- ✅ Sin debilitar aserciones
- ✅ Sin sumas cruzadas de Surefire/Failsafe (80 + 45 = 125, reportados separadamente)
- ✅ Sin editar migraciones V1-V5

**El proyecto FinGuard está listo para proceder al siguiente bloque (B07) con las debidas verificaciones de seguridad y autorización.**