# ADR-001: Modelo de fondos — Tramo A RESERVA, Tramo C DEBITA

## Estado
Aceptado (decisión de diseño para F1, no implementado aún)

## Contexto
La verificación de autorización (`AuthorizationService.verify()`) debe proteger contra dobles gastos (TOCTOU) sin consumir fondos antes de que el proveedor confirme. El flujo de tres tramos es:

- **Tramo A**: `verify()` + marcar estado `EXECUTING` + reservar fondos (bloqueo pesimista)
- **Tramo B**: llamada al proveedor (fuera de transacción de BD)
- **Tramo C**: cerrar estado → `CONFIRMED` (débito real) / `FAILED` / `UNKNOWN` (sin débito, liberación de reserva)

## Decisión
El Tramo A **reserva** fondos (bloquea la cuenta y verifica saldo suficiente), pero **no debita** el saldo. El débito real ocurre solo en el Tramo C cuando el proveedor confirma (`CONFIRMED`).

El saldo disponible para una cuenta se define como:
```
disponible = saldo − Σ importes de execution_state EXECUTING y UNKNOWN de esa cuenta
```

Justificación:
- Si se debitara en el Tramo A y el proveedor fallara (timeout, error 500), el libro perdería dinero que nunca salió.
- Si el Tramo C también debitara, el cargo sería doble.
- Con el modelo de reserva, el débito del Tramo C nunca puede quedar sin fondos porque la reserva ya los contó y los mantuvo bloqueados durante el Tramo B.
- El Tramo A no necesita revertir la reserva si el Tramo B falla: el estado queda en `EXECUTING`/`UNKNOWN` y la reserva sigue contando para el saldo disponible, evitando que otra autorización gaste esos fondos.

## Alternativas consideradas
1. **Débito en Tramo A, reversión en caso de fallo**: compleja, propensa a fugas si el proceso muere entre el débito y la reversión.
2. **Sin reserva, solo chequeo de saldo en Tramo A**: permite dobles gastos bajo concurrencia (TOCTOU).
3. **Reserva en Tramo A + débito en Tramo C (seleccionado)**: correcto, simple, idempotente.

## Consecuencias
- `verify()` nunca modifica `currentBalance` ni `availableBalance` de la cuenta.
- `verify()` solo cambia el estado de `AuthorizationEntity` a `CONSUMED` y persiste el `AuthorizationProof`.
- El Tramo C (`closeExecution`) es responsable del débito real vía `accountRepository.debitBalance()`.
- Una autorización `EXECUTING` o `UNKNOWN` nunca se libera automáticamente; requiere intervención manual o un proceso de limpieza separado.
