# B04 — Cierre y handoff a B05 (decisión)

- **Rama:** `b04-idempotency-design` (HEAD `3a4840a` + `686a3d1` + `4e26e39` + `ae73f6d` + `398581e` + `8ebf36d` + `a747c47`).
- **Base R3:** `9e8e04c` (97/97). **B04 verificado: 117/117** en `mvn -B clean verify` desde limpio (Surefire 72 + Failsafe 45).
- **Estado:** B04 IMPLEMENTADO Y VERIFICADO para lo cubierto. Restos de diseño documentados (ADR-006): outbox con clave de provider persistida/replay automático, atomicidad estricta clave↔Tramo A/C, reconciliación automática en schedule (habilitable), T8 `/evaluate` (read-only en R1) y higiene de sobrecargas.

## Cierre de B04 (para lo cubierto)

Se considera **B04 cerrado para su alcance** (idempotencia durable, wiring `/fx/convert`,
reconciliación de PROCESSING y de EXECUTING + worker/relay), con estos restos explícitos:
1. Outbox completo con clave de provider persistida + replay automático (diseño futuro, ADR-006).
2. Atomicidad estricta clave↔Tramo A/C (efecto multi-tramo; outbox/reintento confiable).
3. Reconciliación automática en schedule (habilitable vía `finguard.reconcile.enabled`).
4. Test T8 de `/evaluate` (o exclusión documentada: `/evaluate` es read-only en R1).
5. Higiene de sobrecargas de compatibilidad de `IdempotencyService`.

## Handoff a B05 — hallazgo de auditoría de `f27e24e`

`f27e24e` ("WIP: preserve B03+B04+B05 working changes") contiene mezcla:
B00 baseline (B0_BASELINE_REPORT, BLOCK00/02), B02 gateway (BLOCK02_GATEWAY_REPORT,
`TreasuryControllerGatewayBypassTest`), B03 concurrencia (`BLOCK03_CONCURRENCY_REPORT`,
`AccountBalanceConcurrencyIT`), B04 idempotencia (`IdempotencyKey/Service`,
`BLOCK04_IDEMPOTENCY_REPORT`, `IdempotencyService`), y `TreasuryControllerServiceFxFailClosedTest`.
**No se identificó un conjunto de archivos atribuible solo a B05** en ese commit; por tanto
B05 no es separable de `f27e24e` y **no debe fusionarse** (prohibido). No se reimplementó B05
ni se tocaron las ramas B04/R3.

## Decisión / siguiente paso

- **No se fusiona `finguard-b05-partial`.** No se modifican `finguard-production-hardening`
  ni `b04-idempotency-design` para "avanzar" B05 por inferencia.
- Para iniciar B05 se necesita **definir su alcance/acceptance criteria** (qué bloque es B05:
  reintentos/timeouts/background jobs/provider idempotency/etc.) y su base de cambios
  identificable. Sin eso, cualquier "implementación de B05" sería especulativa.
- Mientras tanto, B04 permanece en `b04-idempotency-design` (rama de trabajo), con `finguard-production-hardening`
  en `9e8e04c` (R3 97/97) intacta para referencia/merge futuro autorizado.

## Reglas mantenidas

- Sin push/deploy. Sin fusionar `finguard-b05-partial`. Sin tocar Observabilidad.
- Commit local por bloque; `mvn -B clean verify` verde por bloque.
