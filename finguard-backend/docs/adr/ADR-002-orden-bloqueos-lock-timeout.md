# ADR-002: Orden de bloqueos y lock timeout

## Estado
Aceptado (decisión de diseño para F1, no implementado aún)

## Contexto
`AuthorizationService.verify()` necesita bloquear dos entidades para proteger contra TOCTOU:
1. `AuthorizationEntity` (para verificar estado y marcar `CONSUMED`)
2. `Account` (para verificar saldo disponible y reservar fondos)

Si dos transacciones bloquean estas entidades en orden diferente, puede ocurrir un interbloqueo (deadlock).

## Decisión
Orden fijo de bloqueos: **siempre cuenta primero, autorización después** (`Account` → `AuthorizationEntity`). Todas las transacciones que necesiten ambas deben seguir este orden.

Lock timeout: **3000 ms** (`jakarta.persistence.lock.timeout = 3000`), configurado globalmente en `application.yml`.

Cuando el lock timeout vence:
- La transacción recibe `PessimisticLockException` (o `LockTimeoutException`).
- `verify()` captura la excepción y retorna `AuthorizationDecision.DENY` con reason `LOCK_TIMEOUT`.
- Se persiste un `AuthorizationProof` con la decisión DENY para dejar evidencia (véase ADR-004).
- Nunca se deja una transacción esperando indefinidamente.

## Alternativas consideradas
1. **Autorización primero, cuenta después**: equivalente en corrección, pero inconsistente con el orden usado en `TreasuryExecutionGateway` (que lee la cuenta primero).
2. **Sin lock timeout (espera indefinida)**: riesgo de hilos bloqueados para siempre bajo alta contención.
3. **Optimistic locking (@Version)**: no protege contra lecturas en stale state entre el chequeo y el débito.

## Consecuencias
- Sin deadlocks por orden inconsistente de bloqueos.
- Máximo 3s de espera por lock bajo contención alta; después se deniega con evidencia.
- El orden cuenta→autorización debe respetarse en todo el código que bloquee ambas entidades.
