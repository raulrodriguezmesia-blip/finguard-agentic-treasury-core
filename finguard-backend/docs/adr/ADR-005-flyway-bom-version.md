# ADR-005: Flyway version managed by Spring Boot BOM

## Estado
Aceptado

## Contexto
El pom.xml fijaba `flyway-core` y `flyway-database-postgresql` en la versión `10.4.1` de forma explícita.
Spring Boot 3.2.0 gestiona Flyway en la serie 9.22.x a través de su BOM (`spring-boot-dependencies`).
Además, el módulo `flyway-database-postgresql` no existe en Flyway 9.x: el soporte para PostgreSQL está incluido en `flyway-core` directamente.

## Decisión
Quitar las versiones explícitas de `flyway-core` y eliminar la dependencia `flyway-database-postgresql`, dejando que el BOM de Spring Boot 3.2.0 gestione la versión de Flyway (9.22.x).

## Alternativas consideradas
1. Mantener `flyway-core` 10.4.1 y `flyway-database-postgresql` 10.4.1: incompatible con el BOM de Spring Boot 3.2.0 y el módulo postgresql no existe en 9.x.
2. Actualizar Spring Boot a una versión que gestione Flyway 10.x: requiere cambiar todo el proyecto, fuera de alcance de F0.
3. Quitar versiones y dejar que el BOM decida (seleccionado): simple, consistente con Spring Boot 3.2.0.

## Consecuencias
- Flyway se instalará en la versión 9.22.x gestionada por Spring Boot.
- `flyway-database-postgresql` ya no es necesaria; el driver de PostgreSQL ya está declarado como dependencia de runtime.
- Si Flyway 9.x tiene incompatibilidades con las migraciones V1/V2, el run de CI lo mostrará.
