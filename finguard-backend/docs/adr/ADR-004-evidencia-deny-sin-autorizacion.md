# ADR-004: Evidencia de DENY sin autorización — nunca lanzar antes de persistir

## Estado
Aceptado (decisión de diseño para F1, no implementado aún)

## Contexto
Cuando una solicitud llega sin autorización válida (authorizationId nulo, FK inexistente, acción no encontrada), el sistema debe devolver DENY. El diseño actual puede lanzar una excepción antes de persistir evidencia, lo que pierde el registro de auditoría del intento denegado.

## Decisión
Nunca lanzar una excepción antes de persistir un `AuthorizationProof` con decisión DENY. Las opciones:

1. **FK nullable en `authorization_proofs.authorization_id`**: permite persistir un proof incluso cuando no existe una autorización asociada. El `authorization_id` es NULL y se registra el motivo de denegación en `reason`.
2. **Tabla de decisiones separada**: tabla adicional para registrar intentos denegados sin autorización. Más compleja, requiere join para consultas de auditoría.

Opción 1 seleccionada: `authorization_proofs.authorization_id` nullable, con `reason` describiendo por qué se denegó (ej. "Authorization not found", "targetCurrency null", "amount invalid").

## Alternativas consideradas
1. **Lanzar excepción antes de persistir**: simple pero pierde evidencia de auditoría; no cumple con requisitos de trazabilidad.
2. **Tabla de decisiones separada**: más normalizada pero más compleja de consultar y mantener.
3. **FK nullable + reason (seleccionado)**: simple, mantiene toda la evidencia en una tabla, permite consultas unificadas de proofs.

## Consecuencias
- `authorization_proofs.authorization_id` debe ser nullable (ajuste en V3 o en la entidad JPA).
- Todos los paths de DENY persisten un proof antes de retornar.
- El controlador puede confiar en que siempre hay un proof persistido para cualquier decisión DENY.
