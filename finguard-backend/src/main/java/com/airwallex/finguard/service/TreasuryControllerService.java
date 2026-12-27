package com.airwallex.finguard.service;

import com.airwallex.finguard.exception.FinGuardException;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.model.ToolCallRequest;
import com.airwallex.finguard.model.Transaction;
import com.airwallex.finguard.model.Transaction.TransactionType;
import com.airwallex.finguard.model.Transaction.Status;
import com.airwallex.finguard.model.Transaction.Direction;
import com.airwallex.finguard.model.ValidationResult;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.repository.TransactionRepository;
import com.airwallex.finguard.security.TenantResolver;
import com.airwallex.finguard.service.security.ZeroHallucinationValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Servicio principal de control de tesorería adaptativo (Adaptive Treasury Controller).
 * 
 * Implementa la lógica de decisión EROS para el track "Adaptive Treasury Controller"
 * del Airwallex Agentic Banking Hackathon.
 * 
 * Decisiones soportadas:
 *   - FUND_RESERVE: Reforzar reservas de liquidez
 *   - CONVERT_FX:   Convertir divisas vía Airwallex FX API
 *   - DEFER_PAYMENTS: Diferir obligaciones de pago
 *   - ESCALATE:     Escalar a supervisión humana por déficit crítico
 * 
 * Características:
 *   - Idempotencia completa vía request_id
 *   - Integración con Airwallex Sandbox API
 *   - Validación determinística de esquemas
 *   - Trazabilidad de auditoría inmutable
 *   - Configuración por entorno (sandbox/prod)
 */
@Service
public class TreasuryControllerService {

    private static final Logger log = LoggerFactory.getLogger(TreasuryControllerService.class);

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;
    private final AirwallexAPIService airwallexAPIService;
    private final IdempotencyService idempotencyService;
    private final ZeroHallucinationValidator zeroHallucinationValidator;

    // Umbral de reserva mínima (10% del balance disponible)
    @Value("${finguard.treasury.minimum-reserve-ratio:0.10}")
    private BigDecimal minimumReserveRatio;

    // Máximo spread FX aceptable (5%)
    @Value("${finguard.treasury.max-fx-spread:0.05}")
    private BigDecimal maxFxSpread;

    // Límite de escalado automático (100,000 USD equivalente)
    @Value("${finguard.treasury.escalation-threshold:100000.00}")
    private BigDecimal escalationThreshold;

    public TreasuryControllerService(AccountRepository accountRepository,
                                      TransactionRepository transactionRepository,
                                      AirwallexAPIService airwallexAPIService,
                                      IdempotencyService idempotencyService,
                                      ZeroHallucinationValidator zeroHallucinationValidator) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.airwallexAPIService = airwallexAPIService;
        this.idempotencyService = idempotencyService;
        this.zeroHallucinationValidator = zeroHallucinationValidator;
    }

    /**
     * Punto de entrada principal para el agente MCP/EROS.
     * Evalúa todas las posiciones de tesorería y ejecuta decisiones deterministas.
     * 
     * @param requestId Identificador único de idempotencia para esta solicitud de evaluación
     * @param amount Amount of the tool call (optional, for security validation)
     * @param accountBalance Account balance (optional, for security validation)
     * @return Resultado completo de decisiones y acciones ejecutadas
     */
    // Not @Transactional: /evaluate es de SOLO LECTURA y no debe envolver
    // llamadas/salidas externas en una transacción de BD (F2: evitar transacciones
    // que envuelvan HTTP externo; aquí no hay efectos financieros ni llamadas al
    // proveedor — las acciones se devuelven como recomendaciones). Las lecturas
    // se ejecutan en su unidad de trabajo de servidor de aplicaciones.
    public TreasuryEvaluationResponse evaluateTreasury(String requestId,
                                                       BigDecimal amount,
                                                       BigDecimal accountBalance) {
        // 0. Validación Zero-Hallucination (guardrail de seguridad determinista)
        ToolCallRequest toolCall = new ToolCallRequest(requestId, "CONVERT_FX", amount, null, accountBalance);
        ValidationResult validation = zeroHallucinationValidator.validateToolCall(toolCall);
        ValidationResult.ExecutionProof executionProof = validation.getExecutionProof();
        
        if (!"APPROVED".equals(validation.getStatus())) {
            log.warn("Validación de seguridad fallida (requestId={}): {} - {}",
                requestId, validation.getStatus(), validation.getMessage());
            // Construir respuesta de error con executionProof incluido
            TreasuryEvaluationResponse errorResponse = TreasuryEvaluationResponse.builder()
                .requestId(requestId)
                .duplicate(false)
                .empty(false)
                .executionProof(executionProof)
                .build();
            return errorResponse;
        }

        log.info("Iniciando evaluación de tesorería (requestId={})", requestId);
        Instant startTime = Instant.now();

        try {
            // 1. Cargar las cuentas de tesorería del tenant autenticado (aislamiento R2).
            //    El tenant proviene del JWT validado; nunca del request. Las cuentas
            //    históricas sin tenant (NULL) nunca aparecen (fail-closed).
            String tenant = TenantResolver.requireCurrentTenant();
            List<Account> accounts = accountRepository.findAllByTenant(tenant);
            if (accounts.isEmpty()) {
                return TreasuryEvaluationResponse.builder()
                    .requestId(requestId)
                    .executionProof(executionProof)
                    .empty(true)
                    .build();
            }

            // 2. Analizar cada cuenta y generar decisiones
            List<AccountDecision> decisions = new ArrayList<>();
            List<TreasuryAction> recommendedActions = new ArrayList<>();

            for (Account account : accounts) {
                AccountDecision decision = analyzeAccountLiquidity(account);
                decisions.add(decision);

                if (decision.getAction() != null) {
                    recommendedActions.addAll(decision.getRecommendedActions());
                }
            }

            // 4. Ordenar acciones por prioridad (HIGH > MEDIUM > LOW)
            recommendedActions.sort(Comparator.comparingInt(TreasuryAction::getPriorityLevel).reversed());

            // R1: /evaluate es de solo lectura. No ejecuta acciones financieras.
            // Las acciones se devuelven como recomendaciones; la ejecución
            // financiera solo ocurre vía TreasuryExecutionGateway (/fx/convert)
            // con autorización verificada.
            List<ExecutedAction> executedActions = List.of();

            // 5. Construir respuesta (sin efectos financieros)
            BigDecimal totalLiquidity = accounts.stream()
                .map(Account::getAvailableBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

            BigDecimal totalReserved = accounts.stream()
                .map(Account::getReservedBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

            boolean liquidityAdequate = totalLiquidity.compareTo(totalReserved) >= 0;

            Instant endTime = Instant.now();
            long executionTimeMs = ChronoUnit.MILLIS.between(startTime, endTime);

            return TreasuryEvaluationResponse.builder()
                .requestId(requestId)
                .timestamp(startTime)
                .executionTimeMs(executionTimeMs)
                .totalAccounts(accounts.size())
                .decisions(decisions)
                .executedActions(executedActions)
                .totalLiquidity(totalLiquidity)
                .totalReserved(totalReserved)
                .liquidityAdequate(liquidityAdequate)
                .executionProof(executionProof)
                .build();

        } catch (Exception e) {
            log.error("Error crítico en evaluación de tesorería (requestId={}): {}", requestId, e.getMessage(), e);
            throw FinGuardException.airwallexApiError("Error en evaluación de tesorería: " + e.getMessage());
        }
    }

    /**
     * Analiza la liquidez de una cuenta individual y determina la acción requerida.
     */
    private AccountDecision analyzeAccountLiquidity(Account account) {
        BigDecimal currentBalance = account.getCurrentBalance();
        BigDecimal availableBalance = account.getAvailableBalance();
        BigDecimal reservedBalance = account.getReservedBalance();

        // Calcular reserva mínima requerida
        BigDecimal minimumReserve = currentBalance.multiply(minimumReserveRatio).setScale(2, RoundingMode.HALF_UP);

        boolean reserveAdequate = reservedBalance.compareTo(minimumReserve) >= 0;
        boolean liquidityAdequate = availableBalance.compareTo(BigDecimal.ZERO) > 0;

        AccountDecision decision = new AccountDecision(account.getAccountId(), account.getCurrency());

        // Regla de decisión determinista
        if (!reserveAdequate) {
            BigDecimal reserveGap = minimumReserve.subtract(reservedBalance);
            decision.setAction(TreasuryActionType.FUND_RESERVE);
            decision.setReason("Reserva insuficiente: requiere " + reserveGap + " " + account.getCurrency());
            decision.setAmountNeeded(reserveGap);
            decision.setPriority(PriorityLevel.HIGH);
        } else if (!liquidityAdequate) {
            // Verificar si hay entradas esperadas
            BigDecimal expectedInflows = calculateExpectedInflows(account.getAccountId());
            if (expectedInflows.compareTo(BigDecimal.ZERO) <= 0) {
                decision.setAction(TreasuryActionType.DEFER_PAYMENTS);
                decision.setReason("Sin liquidez disponible y sin entradas esperadas");
                decision.setAmountNeeded(availableBalance.abs());
                decision.setPriority(PriorityLevel.MEDIUM);
            }
        } else {
            // Verificar oportunidades de optimización FX
            FXOptimizationResult fxOpportunity = checkFXOptimizationOpportunity(account);
            if (fxOpportunity != null && fxOpportunity.isBeneficial()) {
                decision.setAction(TreasuryActionType.CONVERT_FX);
                decision.setReason("Oportunidad de conversión FX detectada");
                decision.setAmount(fxOpportunity.getAmountToConvert());
                decision.setTargetCurrency(fxOpportunity.getTargetCurrency());
                decision.setExpectedSavings(fxOpportunity.getExpectedSavings());
                decision.setPriority(PriorityLevel.LOW);
            }
        }

        return decision;
    }

    /**
     * Ejecuta una acción de tesorería individual.
     */
    private ExecutedAction executeAction(TreasuryAction action, String parentRequestId) {
        // ID de sub-acción DETERMINISTICO (ADR-005/B04): el mismo request padre
        // reintentado debe reutilizar la MISMA identidad de sub-accion, para que
        // la idempotencia se sostenga entre reintentos. Antes se usaba
        // UUID.randomUUID(), que rompia la idempotencia en el reintento.
        String actionRequestId = parentRequestId + "_"
                + action.getType().name() + "_"
                + IdempotencyService.sha256Hex(parentRequestId + "|" + action.getType().name());

        try {
            switch (action.getType()) {
                case FUND_RESERVE:
                    return executeFundReserve(action, actionRequestId);
                case CONVERT_FX:
                    return executeConvertFX(action, actionRequestId);
                case DEFER_PAYMENTS:
                    return executeDeferPayments(action, actionRequestId);
                case ESCALATE:
                    return executeEscalate(action, actionRequestId);
                default:
                    return ExecutedAction.failed(action, "Tipo de acción desconocido: " + action.getType());
            }
        } catch (Exception e) {
            log.error("Error ejecutando acción {}: {}", action.getType(), e.getMessage(), e);
            return ExecutedAction.failed(action, e.getMessage());
        }
    }

    private ExecutedAction executeFundReserve(TreasuryAction action, String requestId) {
        // Verificar idempotencia para esta acción específica
        if (idempotencyService.isDuplicate(requestId)) {
            return ExecutedAction.skipped(action, "Acción duplicada (idempotencia)");
        }

        Long accountIdLong;
        try {
            accountIdLong = Long.valueOf(action.getAccountId());
        } catch (NumberFormatException e) {
            return ExecutedAction.failed(action, "ID de cuenta inválido: " + action.getAccountId());
        }

        Account account = accountRepository.findById(accountIdLong)
            .orElseThrow(() -> FinGuardException.accountNotFound(action.getAccountId()));

        if (account.isFrozen()) {
            throw FinGuardException.accountFrozen(action.getAccountId());
        }

        BigDecimal amountToFund = action.getAmount();
        if (amountToFund == null || amountToFund.compareTo(BigDecimal.ZERO) <= 0) {
            return ExecutedAction.skipped(action, "No se requiere financiamiento");
        }

        // Registrar transacción de financiamiento de reserva
        Transaction txn = new Transaction(
            TransactionType.FEE,
            amountToFund,
            account.getCurrency(),
            Status.PROCESSING,
            Direction.INCOMING,
            null,
            account.getAccountId(),
            requestId,
            requestId,
            "Fortalecimiento de reserva de tesorería"
        );
        transactionRepository.save(txn);

        // Aplicar reserva
        account.setReservedBalance(account.getReservedBalance().add(amountToFund));
        account.setAvailableBalance(account.getAvailableBalance().subtract(amountToFund));
        accountRepository.save(account);

        txn.setStatus(Status.COMPLETED);
        transactionRepository.save(txn);

        idempotencyService.registerRequest(requestId);

        return ExecutedAction.success(action, "Reserva financiada: " + amountToFund + " " + account.getCurrency());
    }

    private ExecutedAction executeConvertFX(TreasuryAction action, String requestId) {
        if (idempotencyService.isDuplicate(requestId)) {
            return ExecutedAction.skipped(action, "Acción duplicada (idempotencia)");
        }

        Long accountIdLong;
        try {
            accountIdLong = Long.valueOf(action.getAccountId());
        } catch (NumberFormatException e) {
            return ExecutedAction.failed(action, "ID de cuenta inválido: " + action.getAccountId());
        }

        Account sourceAccount = accountRepository.findById(accountIdLong)
            .orElseThrow(() -> FinGuardException.accountNotFound(action.getAccountId()));

        String targetCurrency = action.getTargetCurrency();
        BigDecimal amount = action.getAmount();
        BigDecimal fxRate = airwallexAPIService.getFxRate(sourceAccount.getCurrency(), targetCurrency);

        if (fxRate == null) {
            return ExecutedAction.failed(action, "No se pudo obtener tasa FX para " + sourceAccount.getCurrency() + "->" + targetCurrency);
        }

        // Verificar spread máximo
        BigDecimal midRate = airwallexAPIService.getMidRate(sourceAccount.getCurrency(), targetCurrency);
        if (midRate != null) {
            BigDecimal spread = fxRate.subtract(midRate).abs().divide(midRate, 4, RoundingMode.HALF_UP);
            if (spread.compareTo(maxFxSpread) > 0) {
                return ExecutedAction.failed(action, "Spread FX (" + spread + ") excede el máximo permitido (" + maxFxSpread + ")");
            }
        }

        BigDecimal convertedAmount = amount.multiply(fxRate).setScale(2, RoundingMode.HALF_UP);

        // Ejecutar conversión vía Airwallex API
        Map<String, Object> fxResponse = airwallexAPIService.executeFxConversion(
            requestId,
            sourceAccount.getCurrency(),
            targetCurrency,
            amount,
            convertedAmount
        );

        if (!Boolean.TRUE.equals(fxResponse.get("success"))) {
            return ExecutedAction.failed(action, "Conversión FX fallida: " + fxResponse.get("error"));
        }

        // Actualizar balances - usar accountId como String para el repositorio
        accountRepository.debitBalance(sourceAccount.getAccountId(), amount);

        // Buscar o crear cuenta destino
        Optional<Account> targetAccountOpt = accountRepository.findAll().stream()
            .filter(a -> a.getCurrency().equals(targetCurrency))
            .findFirst();

        if (targetAccountOpt.isPresent()) {
            Account targetAccount = targetAccountOpt.get();
            accountRepository.creditBalance(targetAccount.getAccountId(), convertedAmount);
        } else {
            // Crear cuenta destino automáticamente (para demo)
            Account newAccount = new Account(
                "ACC_" + targetCurrency + "_" + UUID.randomUUID().toString().substring(0, 8),
                targetCurrency,
                convertedAmount,
                targetCurrency + " Account"
            );
            accountRepository.save(newAccount);
        }

        // Registrar transacción FX
        Transaction txn = new Transaction(
            TransactionType.FX_CONVERSION,
            amount,
            sourceAccount.getCurrency(),
            Status.COMPLETED,
            Direction.OUTGOING,
            sourceAccount.getAccountId(),
            "ACC_" + targetCurrency,
            requestId,
            (String) fxResponse.getOrDefault("reference_id", requestId),
            String.format("Conversión FX: %s %s -> %s %s", amount, sourceAccount.getCurrency(), convertedAmount, targetCurrency)
        );
        transactionRepository.save(txn);

        idempotencyService.registerRequest(requestId);

        return ExecutedAction.success(action,
            String.format("Conversión FX ejecutada: %s %s -> %s %s (tasa: %s)",
                amount, sourceAccount.getCurrency(), convertedAmount, targetCurrency, fxRate));
    }

    private ExecutedAction executeDeferPayments(TreasuryAction action, String requestId) {
        if (idempotencyService.isDuplicate(requestId)) {
            return ExecutedAction.skipped(action, "Acción duplicada (idempotencia)");
        }

        Long accountIdLong;
        try {
            accountIdLong = Long.valueOf(action.getAccountId());
        } catch (NumberFormatException e) {
            return ExecutedAction.failed(action, "ID de cuenta inválido: " + action.getAccountId());
        }

        Account account = accountRepository.findById(accountIdLong)
            .orElseThrow(() -> FinGuardException.accountNotFound(action.getAccountId()));

        Transaction txn = new Transaction(
            TransactionType.FEE,
            action.getAmount(),
            account.getCurrency(),
            Status.COMPLETED,
            Direction.OUTGOING,
            account.getAccountId(),
            null,
            requestId,
            requestId,
            "Diferimiento de pagos por restricción de liquidez"
        );
        transactionRepository.save(txn);

        idempotencyService.registerRequest(requestId);

        return ExecutedAction.success(action, "Pagos diferificados automáticamente");
    }

    private ExecutedAction executeEscalate(TreasuryAction action, String requestId) {
        log.warn("ESCALACIÓN DE TESORERÍA: {} para cuenta {} - monto: {}",
            action.getReason(), action.getAccountId(), action.getAmount());

        Long accountIdLong;
        try {
            accountIdLong = Long.valueOf(action.getAccountId());
        } catch (NumberFormatException e) {
            return ExecutedAction.failed(action, "ID de cuenta inválido: " + action.getAccountId());
        }

        Account account = accountRepository.findById(accountIdLong)
            .orElseThrow(() -> FinGuardException.accountNotFound(action.getAccountId()));

        Transaction txn = new Transaction(
            TransactionType.FEE,
            action.getAmount(),
            account.getCurrency(),
            Status.COMPLETED,
            Direction.OUTGOING,
            account.getAccountId(),
            null,
            requestId,
            requestId,
            "Escalación de tesorería - requiere intervención humana"
        );
        transactionRepository.save(txn);

        idempotencyService.registerRequest(requestId);

        return ExecutedAction.success(action, "Escalación registrada - requiere aprobación ejecutiva");
    }

    // Helper methods
    
    private BigDecimal calculateMinimumRequiredReserve(String accountId) {
        Long accountIdLong;
        try {
            accountIdLong = Long.valueOf(accountId);
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
        Account account = accountRepository.findById(accountIdLong)
            .orElseThrow(() -> FinGuardException.accountNotFound(accountId));
        return account.getCurrentBalance().multiply(minimumReserveRatio).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Calcula entradas esperadas (receivables, transferencias programadas).
     */
    private BigDecimal calculateExpectedInflows(String accountId) {
        // En producción, consultaría cuentas por cobrar y transferencias programadas
        return BigDecimal.ZERO;
    }

    /**
     * Detecta oportunidades de optimización FX.
     */
    private FXOptimizationResult checkFXOptimizationOpportunity(Account account) {
        // Si tenemos >$10,000 USD y la tasa EUR es favorable, convertir 50% a EUR
        if ("USD".equals(account.getCurrency()) &&
            account.getCurrentBalance().compareTo(BigDecimal.valueOf(10000)) > 0) {

            BigDecimal currentRate = airwallexAPIService.getFxRate("USD", "EUR");
            if (currentRate != null && currentRate.compareTo(BigDecimal.valueOf(0.90)) > 0) {
                BigDecimal amountToConvert = account.getCurrentBalance().multiply(BigDecimal.valueOf(0.5))
                    .setScale(2, RoundingMode.HALF_UP);
                BigDecimal expectedSavings = amountToConvert.multiply(
                    currentRate.subtract(BigDecimal.valueOf(0.88))
                ).setScale(2, RoundingMode.HALF_UP);

                return new FXOptimizationResult(true, amountToConvert, "EUR", expectedSavings, currentRate);
            }
        }

        return null;
    }

    // ==================== CLASES DE MODELO INTERNO ====================

    public static class TreasuryEvaluationResponse {
        private String requestId;
        private Instant timestamp;
        private long executionTimeMs;
        private int totalAccounts;
        private List<AccountDecision> decisions;
        private List<ExecutedAction> executedActions;
        private BigDecimal totalLiquidity;
        private BigDecimal totalReserved;
        private boolean liquidityAdequate;
        private boolean duplicate;
        private boolean empty;
        private ValidationResult.ExecutionProof executionProof;

        private TreasuryEvaluationResponse() {}

        public static Builder builder() {
            return new Builder();
        }

        public static class Builder {
            private String requestId;
            private Instant timestamp;
            private long executionTimeMs;
            private int totalAccounts;
            private List<AccountDecision> decisions = new ArrayList<>();
            private List<ExecutedAction> executedActions = new ArrayList<>();
            private BigDecimal totalLiquidity = BigDecimal.ZERO;
            private BigDecimal totalReserved = BigDecimal.ZERO;
            private boolean liquidityAdequate = false;
            private boolean duplicate = false;
            private boolean empty = false;
            private ValidationResult.ExecutionProof executionProof;

            public Builder requestId(String requestId) { this.requestId = requestId; return this; }
            public Builder timestamp(Instant timestamp) { this.timestamp = timestamp; return this; }
            public Builder executionTimeMs(long executionTimeMs) { this.executionTimeMs = executionTimeMs; return this; }
            public Builder totalAccounts(int totalAccounts) { this.totalAccounts = totalAccounts; return this; }
            public Builder decisions(List<AccountDecision> decisions) { this.decisions = decisions; return this; }
            public Builder executedActions(List<ExecutedAction> executedActions) { this.executedActions = executedActions; return this; }
            public Builder totalLiquidity(BigDecimal totalLiquidity) { this.totalLiquidity = totalLiquidity; return this; }
            public Builder totalReserved(BigDecimal totalReserved) { this.totalReserved = totalReserved; return this; }
            public Builder liquidityAdequate(boolean liquidityAdequate) { this.liquidityAdequate = liquidityAdequate; return this; }
            public Builder duplicate(boolean duplicate) { this.duplicate = duplicate; return this; }
            public Builder empty(boolean empty) { this.empty = empty; return this; }
            public Builder executionProof(ValidationResult.ExecutionProof executionProof) { this.executionProof = executionProof; return this; }

            public TreasuryEvaluationResponse build() {
                TreasuryEvaluationResponse response = new TreasuryEvaluationResponse();
                response.requestId = requestId;
                response.timestamp = timestamp;
                response.executionTimeMs = executionTimeMs;
                response.totalAccounts = totalAccounts;
                response.decisions = Collections.unmodifiableList(new ArrayList<>(decisions));
                response.executedActions = Collections.unmodifiableList(new ArrayList<>(executedActions));
                response.totalLiquidity = totalLiquidity;
                response.totalReserved = totalReserved;
                response.liquidityAdequate = liquidityAdequate;
                response.duplicate = duplicate;
                response.empty = empty;
                response.executionProof = executionProof;
                return response;
            }
        }

        // Getters
        public String getRequestId() { return requestId; }
        public Instant getTimestamp() { return timestamp; }
        public long getExecutionTimeMs() { return executionTimeMs; }
        public int getTotalAccounts() { return totalAccounts; }
        public List<AccountDecision> getDecisions() { return decisions; }
        public List<ExecutedAction> getExecutedActions() { return executedActions; }
        public BigDecimal getTotalLiquidity() { return totalLiquidity; }
        public BigDecimal getTotalReserved() { return totalReserved; }
        public boolean isLiquidityAdequate() { return liquidityAdequate; }
        public boolean isDuplicate() { return duplicate; }
        public boolean isEmpty() { return empty; }
        public ValidationResult.ExecutionProof getExecutionProof() { return executionProof; }
    }

    public static class AccountDecision {
        private String accountId;
        private String currency;
        private TreasuryActionType action;
        private String reason;
        private PriorityLevel priority;
        private BigDecimal amountNeeded;
        private BigDecimal amount;
        private String targetCurrency;
        private BigDecimal expectedSavings;

        public AccountDecision(String accountId, String currency) {
            this.accountId = accountId;
            this.currency = currency;
            this.action = null;
            this.reason = "";
            this.priority = PriorityLevel.LOW;
            this.amountNeeded = BigDecimal.ZERO;
            this.amount = BigDecimal.ZERO;
        }

        public List<TreasuryAction> getRecommendedActions() {
            if (action == null) {
                return List.of();
            }
            return List.of(new TreasuryAction(
                accountId,
                action,
                priority,
                amountNeeded != null ? amountNeeded : BigDecimal.ZERO,
                targetCurrency,
                reason
            ));
        }

        // Getters y setters
        public String getAccountId() { return accountId; }
        public String getCurrency() { return currency; }
        public TreasuryActionType getAction() { return action; }
        public void setAction(TreasuryActionType action) { this.action = action; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
        public PriorityLevel getPriority() { return priority; }
        public void setPriority(PriorityLevel priority) { this.priority = priority; }
        public BigDecimal getAmountNeeded() { return amountNeeded; }
        public void setAmountNeeded(BigDecimal amountNeeded) { this.amountNeeded = amountNeeded; }
        public BigDecimal getAmount() { return amount; }
        public void setAmount(BigDecimal amount) { this.amount = amount; }
        public String getTargetCurrency() { return targetCurrency; }
        public void setTargetCurrency(String targetCurrency) { this.targetCurrency = targetCurrency; }
        public BigDecimal getExpectedSavings() { return expectedSavings; }
        public void setExpectedSavings(BigDecimal expectedSavings) { this.expectedSavings = expectedSavings; }
    }

    public static class TreasuryAction {
        private String accountId;
        private TreasuryActionType type;
        private PriorityLevel priority;
        private BigDecimal amount;
        private String targetCurrency;
        private String reason;

        public TreasuryAction(String accountId, TreasuryActionType type,
                              PriorityLevel priority, BigDecimal amount,
                              String targetCurrency, String reason) {
            this.accountId = accountId;
            this.type = type;
            this.priority = priority;
            this.amount = amount;
            this.targetCurrency = targetCurrency;
            this.reason = reason;
        }

        public String getAccountId() { return accountId; }
        public TreasuryActionType getType() { return type; }
        public PriorityLevel getPriority() { return priority; }
        public BigDecimal getAmount() { return amount; }
        public String getTargetCurrency() { return targetCurrency; }
        public String getReason() { return reason; }
        public int getPriorityLevel() { return priority.getLevel(); }
    }

    public static class ExecutedAction {
        private TreasuryAction action;
        private boolean successful;
        private String message;
        private Instant executedAt;

        private ExecutedAction(TreasuryAction action, boolean successful, String message) {
            this.action = action;
            this.successful = successful;
            this.message = message;
            this.executedAt = Instant.now();
        }

        public static ExecutedAction success(TreasuryAction action, String message) {
            return new ExecutedAction(action, true, message);
        }

        public static ExecutedAction failed(TreasuryAction action, String errorMessage) {
            return new ExecutedAction(action, false, errorMessage);
        }

        public static ExecutedAction skipped(TreasuryAction action, String reason) {
            return new ExecutedAction(action, false, "SKIPPED: " + reason);
        }

        public TreasuryAction getAction() { return action; }
        public boolean isSuccessful() { return successful; }
        public String getMessage() { return message; }
        public Instant getExecutedAt() { return executedAt; }
    }

    public static class FXOptimizationResult {
        private final boolean beneficial;
        private final BigDecimal amountToConvert;
        private final String targetCurrency;
        private final BigDecimal expectedSavings;
        private final BigDecimal fxRate;

        public FXOptimizationResult(boolean beneficial, BigDecimal amountToConvert,
                                    String targetCurrency, BigDecimal expectedSavings,
                                    BigDecimal fxRate) {
            this.beneficial = beneficial;
            this.amountToConvert = amountToConvert;
            this.targetCurrency = targetCurrency;
            this.expectedSavings = expectedSavings;
            this.fxRate = fxRate;
        }

        public boolean isBeneficial() { return beneficial; }
        public BigDecimal getAmountToConvert() { return amountToConvert; }
        public String getTargetCurrency() { return targetCurrency; }
        public BigDecimal getExpectedSavings() { return expectedSavings; }
        public BigDecimal getFxRate() { return fxRate; }
    }

    public enum TreasuryActionType {
        FUND_RESERVE,
        CONVERT_FX,
        DEFER_PAYMENTS,
        ESCALATE
    }

    public enum PriorityLevel {
        HIGH(3), MEDIUM(2), LOW(1);

        private final int level;
        PriorityLevel(int level) { this.level = level; }
        public int getLevel() { return level; }
    }
}
