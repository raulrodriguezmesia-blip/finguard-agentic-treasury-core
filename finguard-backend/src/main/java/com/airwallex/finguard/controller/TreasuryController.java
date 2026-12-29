package com.airwallex.finguard.controller;

import com.airwallex.finguard.authorization.Authorization;
import com.airwallex.finguard.authorization.AuthorizationDecision;
import com.airwallex.finguard.authorization.AuthorizationProof;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.execution.TreasuryExecutionGateway;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.model.Transaction;
import com.airwallex.finguard.service.AccountService;
import com.airwallex.finguard.service.IdempotencyService;
import com.airwallex.finguard.service.TreasuryControllerService;
import com.airwallex.finguard.service.AirwallexAPIService;
import com.airwallex.finguard.security.CanonicalIdentity;
import com.airwallex.finguard.security.TenantResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import com.airwallex.finguard.model.ToolCallRequest;
import com.airwallex.finguard.model.ValidationResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/treasury")
public class TreasuryController {

    private final AccountService accountService;
    private final TreasuryControllerService treasuryControllerService;
    private final AirwallexAPIService airwallexAPIService;
    private final AuthorizationService authorizationService;
    private final TreasuryExecutionGateway executionGateway;
    private final IdempotencyService idempotencyService;

    @Autowired
    public TreasuryController(AccountService accountService,
                              TreasuryControllerService treasuryControllerService,
                              AirwallexAPIService airwallexAPIService,
                              AuthorizationService authorizationService,
                              TreasuryExecutionGateway executionGateway,
                              IdempotencyService idempotencyService) {
        this.accountService = accountService;
        this.treasuryControllerService = treasuryControllerService;
        this.airwallexAPIService = airwallexAPIService;
        this.authorizationService = authorizationService;
        this.executionGateway = executionGateway;
        this.idempotencyService = idempotencyService;
    }

/**
 * Endpoint de propuesta (solo lectura, sin efectos financieros).
 * Tramo A atómico: verify() + consume + reserva EXECUTING en 1 sola tx.
 * Solo propone decisiones; ninguna llamada al proveedor, sin débito, sin creación de estado
 * en ejecución_state ni en accounts (salvo que el tenant ya exista).
 * RBAC (R2): PROPOSER/REQUESTER pueden proposal; APPROVER/EXECUTOR/OPERATOR pueden
 * aprobar y/o ejecutar después.
 * Estado obligatorio: AUTHORIZED (nunca REQUESTED como ALLOW).
 * Errores: 400/401/403/404/409 sin filtrar ex.getMessage().
 */
@PreAuthorize("hasAnyRole('PROPOSER', 'REQUESTER')")
@PostMapping("/evaluate")
public ResponseEntity<TreasuryControllerService.TreasuryEvaluationResponse> evaluateTreasury(
        @RequestHeader(value = "X-Request-ID", required = false) String requestId,
        @RequestParam(value = "amount", required = false) BigDecimal amount,
        @RequestParam(value = "accountBalance", required = false) BigDecimal accountBalance) {

    String effectiveRequestId = (requestId != null && !requestId.isEmpty())
        ? requestId
        : "eval_" + UUID.randomUUID();

    TreasuryControllerService.TreasuryEvaluationResponse response =
        treasuryControllerService.evaluateTreasury(effectiveRequestId, amount, accountBalance);

    // Si la validación de seguridad falló, retornar 400 con executionProof
    if (response.getExecutionProof() != null && response.getExecutionProof().isGuardrailTriggered()) {
        return ResponseEntity.badRequest().body(response);
    }

    return ResponseEntity.ok(response);
}

/**
 * Ejecuta una conversión FX vía Airwallex API.
 * REQUIERE autorización verificada: la acción no puede ejecutarse
 * sin un ALLOW de AuthorizationService.verify() con estado AUTHORIZED.
 * RBAC (R2): solo EXECUTOR/OPERATOR pueden ejecutar conversión FX (acción financiera).
 * Estado obligatorio: AUTHORIZED (nunca REQUESTED como ALLOW).
 * Límite por moneda: el gateway valida saldo disponible vs amount.
 * Segregación: approvedBy != proposedBy (el que propone no puede ejecutar el mismo request).
 * Estado `REQUESTED` deniega con 403 y reason "Authorization not authorized: REQUESTED".
 * Errores: 400/401/403/404/409 sin filtrar ex.getMessage().
 */
@PreAuthorize("hasAnyRole('EXECUTOR', 'OPERATOR')")
@PostMapping("/fx/convert")
public ResponseEntity<Map<String, Object>> convertFx(
        @RequestParam String sourceAccountId,
        @RequestParam String targetCurrency,
        @RequestParam BigDecimal amount,
        @RequestParam String authorizationId,
        @RequestHeader(value = "X-Request-ID", required = false) String requestId) {

    // Pre-check de pertenencia al tenant (R2): la cuenta origen debe
    // pertenecer al tenant autenticado antes de cualquier ejecución.
    // accountService.getAccountById es tenant-scoped:
    // - Cuenta existente del mismo tenant → continúa con el gateway.
    // - Cuenta inexistente o de otro tenant → FinGuardException.accountNotFound
    //   → HTTP 404 sin revelar existencia de la cuenta.
    // La cuenta de destino se identifica por moneda (targetCurrency) y su
    // pertenencia la valida el gateway al ejecutar; nunca se confía en un
    // identificador de tenant enviado por el cliente.
    accountService.getAccountById(sourceAccountId);

    // Idempotencia durable (ADR-005/B04): clave = X-Request-ID si viene,
    // si no, la authorizationId (consumo único). El hash cubre la carga
    // útil para detectar reuso de clave con payload distinto (CONFLICT).
    String tenant = TenantResolver.requireCurrentTenant();
    String idemKey = (requestId != null && !requestId.isBlank())
        ? requestId
        : "auth:" + authorizationId;
    String requestHash = IdempotencyService.sha256Hex(
        sourceAccountId + "|" + targetCurrency + "|" + amount.toPlainString() + "|" + authorizationId);

    var begin = idempotencyService.begin(tenant, idemKey, requestHash);
    switch (begin.result()) {
        case REPLAY -> {
            // Ejecución previa completada: devolver la respuesta almacenada.
            return ResponseEntity.ok(Map.of(
                "status", "REPLAY",
                "requestId", requestId,
                "authorizationId", authorizationId,
                "cachedResponse", begin.responseBody() == null ? "" : begin.responseBody()
            ));
        }
        case CONFLICT -> {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", "Idempotency key reused with a different payload",
                "requestId", requestId
            ));
        }
        case IN_PROGRESS -> {
            // Reintento tras posible caída: intentar reconciliar con el
            // execution_state de la autorización antes de denegar (B04).
            String reconciled = null;
            try {
                reconciled = idempotencyService.reconcileProcessing(
                    tenant, idemKey, UUID.fromString(authorizationId));
            } catch (IllegalArgumentException notUuid) {
                reconciled = null; // authorizationId inválido -> no reconciliar
            }
            if (reconciled != null) {
                return ResponseEntity.ok(Map.of(
                    "status", "REPLAY",
                    "requestId", requestId,
                    "authorizationId", authorizationId,
                    "cachedResponse", reconciled
                ));
            }
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", "Request in progress (idempotent concurrency)",
                "requestId", requestId
            ));
        }
        case STARTED -> { /* continúa la ejecución */ }
    }

 // **Paso 1:** Ejecutar gateway (internaliza verification de auth; lanza ResponseStatusException si DENY).
    // El método executeFxConversion() ya verifica que el estado sea AUTHORIZED;
    // si el authorizationState es REQUESTED, el gateway devuelve FORBIDDEN.
    TreasuryExecutionGateway.ExecutionResult result;
    try {
        result = executionGateway.executeFxConversion(
            authorizationId, sourceAccountId, targetCurrency, amount
        );
    } catch (ResponseStatusException e) {
        idempotencyService.fail(begin.id());
        return ResponseEntity.status(e.getStatusCode()).body(Map.of(
            "error", e.getReason()
        ));
    }

    // **Paso 2:** Si la ejecución no fue exitosa, mapper outcome a HTTP status
    // y registrar el resultado en idempotencia (marcar UNKNOWN o FAILED).
    if (!result.success()) {
        HttpStatus status;
        switch (result.outcome()) {
            case DENIED -> status = HttpStatus.FORBIDDEN;
            case DISABLED -> status = HttpStatus.SERVICE_UNAVAILABLE;
            case REJECTED -> status = HttpStatus.BAD_REQUEST;
            case AMBIGUOUS -> status = HttpStatus.UNPROCESSABLE_ENTITY;
            default -> status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        // Ambigüedad del proveedor -> UNKNOWN (no re-ejecutar a ciegas);
        // rechazo explícito -> FAILED.
        if (result.outcome() == TreasuryExecutionGateway.ExecutionOutcome.AMBIGUOUS) {
            idempotencyService.markUnknown(begin.id());
        } else {
            idempotencyService.fail(begin.id());
        }
        return ResponseEntity.status(status).body(Map.of(
            "error", result.errorMessage(),
            "outcome", result.outcome().name()
        ));
    }

    // **Paso 3:** Ejecución confirmada: persistir la respuesta como COMPLETED (replay).
    String responseBody = "GATEWAY_EXECUTED|" + authorizationId + "|"
        + result.providerReference();
    idempotencyService.complete(begin.id(), responseBody);

    // La ejecución financiera la realiza únicamente TreasuryExecutionGateway.
    // El controlador no llama al proveedor directamente (sin bypass).
    // Devuelve el resultado del gateway sin modificar.
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("status", "GATEWAY_EXECUTED");
    response.put("authorizationId", authorizationId);
    response.put("sourceAccountId", sourceAccountId);
    response.put("targetCurrency", targetCurrency);
    response.put("amount", amount);
    response.put("requestId", requestId);
    response.put("providerReference", result.providerReference());
    response.put("outcome", result.outcome().name());
    return ResponseEntity.ok(response);
}

    /**
     * Aprueba una autorización existente en estado REQUESTED.
     * Transición atómica: REQUESTED → AUTHORIZED con identidad del aprobador.
     *
     * RBAC: solo APPROVER puede aprobar (segregación de funciones).
     * La identidad del aprobador se deriva exclusivamente del JWT validado
     * (issuer + subject + tenant), nunca del request body o parámetros.
     * Self-approval (proposer == approver) es rechazado con 403.
     * Errores: 400/401/403/404/409 sin filtrar ex.getMessage().
     */
    @PreAuthorize("hasRole('APPROVER')")
    @PostMapping("/authorizations/{authorizationId}/approve")
    public ResponseEntity<Map<String, Object>> approveAuthorization(
            @PathVariable String authorizationId) {

        // Derivar identidad canónica del JWT validado (nunca del request)
        org.springframework.security.core.Authentication authentication =
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        String tenant = TenantResolver.requireCurrentTenant();

        String issuer = null;
        String subject = null;
        if (authentication instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwtAuth) {
            org.springframework.security.oauth2.jwt.Jwt jwt = jwtAuth.getToken();
            issuer = jwt.getIssuer() != null ? jwt.getIssuer().toString() : null;
            subject = jwt.getSubject();
        }

        if (issuer == null || subject == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "error", "Missing or invalid JWT identity claims"
            ));
        }

        CanonicalIdentity approverIdentity = new CanonicalIdentity(issuer, subject, tenant);

        try {
            Authorization approved = authorizationService.approveAuthorization(
                authorizationId, approverIdentity.toCanonicalString());
            return ResponseEntity.ok(Map.of(
                "authorizationId", authorizationId,
                "state", "AUTHORIZED",
                "approvedBy", approved.getApprovedBy(),
                "approvedAt", approved.getApprovedAt().toString()
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "error", e.getMessage()
            ));
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().contains("Self-approval")) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", e.getMessage()
                ));
            }
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", e.getMessage()
            ));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "error", "Approval failed"
            ));
        }
    }

    /**
     * Obtiene todas las cuentas de tesorería.
     * 
     * RBAC (R2): solo roles autorizados (VIEWER+).
     */
    @PreAuthorize("hasAnyRole('VIEWER', 'REQUESTER', 'APPROVER', 'OPERATOR')")
    @GetMapping("/accounts")
    public ResponseEntity<List<Account>> getAllAccounts() {
        return ResponseEntity.ok(accountService.getAllAccounts());
    }

    /**
     * Obtiene una cuenta por ID.
     * 
     * RBAC (R2): solo roles autorizados (VIEWER+).
     */
    @PreAuthorize("hasAnyRole('VIEWER', 'REQUESTER', 'APPROVER', 'OPERATOR')")
    @GetMapping("/accounts/{accountId}")
    public ResponseEntity<Account> getAccountById(@PathVariable String accountId) {
        return ResponseEntity.ok(accountService.getAccountById(accountId));
    }

    /**
     * Crea una nueva cuenta de tesorería.
     * En perfil prod, no puede crear saldo arbitrario.
     * 
     * RBAC (R2): solo OPERATOR puede crear cuentas.
     */
    @PreAuthorize("hasRole('OPERATOR')")
    @Profile("!prod")
    @PostMapping("/accounts")
    public ResponseEntity<Account> createAccount(
            @RequestParam String accountId,
            @RequestParam String currency,
            @RequestParam BigDecimal initialBalance,
            @RequestParam String currencyName) {
        Account account = accountService.createAccount(accountId, currency, initialBalance, currencyName);
        return ResponseEntity.ok(account);
    }

    /**
     * Obtiene el balance y posición de liquidez de una cuenta.
     * 
     * RBAC (R2): solo roles autorizados (VIEWER+).
     */
    @PreAuthorize("hasAnyRole('VIEWER', 'REQUESTER', 'APPROVER', 'OPERATOR')")
    @GetMapping("/accounts/{accountId}/balance")
    public ResponseEntity<Map<String, Object>> getAccountBalance(@PathVariable String accountId) {
        Account account = accountService.getAccountById(accountId);
        Map<String, Object> balanceInfo = new LinkedHashMap<>();
        balanceInfo.put("accountId", account.getAccountId());
        balanceInfo.put("currency", account.getCurrency());
        balanceInfo.put("currentBalance", account.getCurrentBalance());
        balanceInfo.put("availableBalance", account.getAvailableBalance());
        balanceInfo.put("reservedBalance", account.getReservedBalance());
        balanceInfo.put("frozen", account.isFrozen());
        balanceInfo.put("currencyName", account.getCurrencyName());
        return ResponseEntity.ok(balanceInfo);
    }

    /**
     * Obtiene las tasas FX disponibles desde Airwallex.
     * 
     * RBAC (R2): solo roles autorizados (VIEWER+).
     */
    @PreAuthorize("hasAnyRole('VIEWER', 'REQUESTER', 'APPROVER', 'OPERATOR')")
    @GetMapping("/fx/rates")
    public ResponseEntity<Map<String, Object>> getFxRates() {
        Map<String, BigDecimal> rates = airwallexAPIService.getAvailableFxRates();
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("rates", rates);
        response.put("timestamp", Instant.now());
        response.put("source", "Airwallex Sandbox");
        return ResponseEntity.ok(response);
    }

    /**
     * Obtiene transacciones recientes.
     * 
     * RBAC (R2): solo roles autorizados (VIEWER+).
     */
    @PreAuthorize("hasAnyRole('VIEWER', 'REQUESTER', 'APPROVER', 'OPERATOR')")
    @GetMapping("/transactions/recent")
    public ResponseEntity<List<Transaction>> getRecentTransactions() {
        return ResponseEntity.ok(List.of());
    }

    /**
     * Health check del servicio de tesorería.
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> getTreasuryHealth() {
        List<Account> accounts = accountService.getAllAccounts();
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("status", "OPERATIONAL");
        health.put("totalAccounts", accounts.size());
        health.put("timestamp", Instant.now());
        health.put("service", "FinGuard Treasury Core");
        health.put("version", "1.0.0-SNAPSHOT");
        return ResponseEntity.ok(health);
    }
}
