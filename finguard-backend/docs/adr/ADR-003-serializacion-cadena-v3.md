# ADR-003: Serialización de la cadena de proofs — migración V3 nueva (nunca editar V1/V2)

## Estado
Aceptado (decisión de diseño para F1, no implementado aún)

## Contexto
La tabla `authorization_proofs` (V1) tiene una columna `previous_proof_hash` para formar una cadena append-only de proofs. Se necesita una restricción `UNIQUE` sobre `previous_proof_hash` para garantizar que cada proof apunte a una única cabeza de cadena.

Sin embargo, V1 y V2 ya están aplicadas en bases de datos existentes (incluida la de CI si cachea el esquema). Editar una migración ya aplicada cambia su checksum de Flyway, lo que provoca `checksum mismatch` en cualquier base de datos que la haya ejecutado.

## Decisión
**Nunca editar V1 ni V2.** Los cambios van en una migración nueva, **V3**, que:

1. Añade `UNIQUE (previous_proof_hash)` a `authorization_proofs`.
2. Mientras la cadena sea global (sin `tenant_id`), `UNIQUE (previous_proof_hash)` es suficiente: el valor génesis `GENESIS` aparece una sola vez.
3. Plan futuro: cuando se añada `tenant_id`, cambiar a `UNIQUE (tenant_id, previous_proof_hash)`.
4. Un `UNIQUE` por sí solo convierte la carrera de escritura en un error 500 para el perdedor (violación de restricción). Hace falta **reintento acotado** ante conflicto: al fallar por `UNIQUE` en `previous_proof_hash`, leer la nueva cabeza de cadena y reintentar el proof con el nuevo `previous_proof_hash`, con un número máximo de reintentos (ej. 3).

## Alternativas consideradas
1. **Editar V1 y añadir UNIQUE directamente**: rompería Flyway checksum en todas las bases existentes.
2. **Sin UNIQUE, solo aplicación**: la carrera de escritura permite dos proofs con el mismo `previous_proof_hash`, rompiendo la invariante de cadena única.
3. **V3 con UNIQUE + reintento (seleccionado)**: correcto, compatible con Flyway, maneja concurrencia.

## Consecuencias
- Cualquier base de datos existente aplica V3 sin problemas de checksum.
- El valor `GENESIS` solo puede usarse una vez (primer proof de la cadena).
- Bajo concurrencia alta, el perdedor de la carrera en `UNIQUE` debe reintentar con la nueva cabeza.
