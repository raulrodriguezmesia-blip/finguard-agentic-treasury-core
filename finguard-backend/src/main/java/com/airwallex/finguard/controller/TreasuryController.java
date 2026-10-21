package com.airwallex.finguard.controller;

import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.model.Transaction;
import com.airwallex.finguard.service.AccountService;
import com.airwallex.finguard.service.TreasuryControllerService;
import com.airwallex.finguard.service.AirwallexAPIService;
import com.airwallex.finguard.exception.FinGuardException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import com.airwallex.finguard.model.ToolCallRequest;
import com.airwallex.finguard.model.ValidationResult;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/treasury")
public class TreasuryController {

    private final AccountService accountService;
    private final TreasuryControllerService treasuryControllerService;
    private final AirwallexAPIService airwallexAPIService;

    @Autowired
    public TreasuryController(AccountService accountService,
                              TreasuryControllerService treasuryControllerService,
                              AirwallexAPIService airwallexAPIService) {
        this.accountService = accountService;
        this.treasuryControllerService = treasuryControllerService;
        this.airwallexAPIService = airwallexAPIService;
    }

    /**
     * Endpoint principal para el agente MCP/EROS.
     * Evalúa todas las posiciones de tesorería y ejecuta decisiones deterministas.
     * 
     * Header: X-Request-ID: identificador único para idempotencia
     * Parámetros opcionales para validación de seguridad (track SECURE):
     *   - amount: monto de la tool call
     *   - accountBalance: balance de la cuenta para validación de solvencia
     */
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
     * Obtiene todas las cuentas de tesorería.
     */
    @GetMapping("/accounts")
    public ResponseEntity<List<Account>> getAllAccounts() {
        return ResponseEntity.ok(accountService.getAllAccounts());
    }

    /**
     * Obtiene una cuenta por ID.
     */
    @GetMapping("/accounts/{accountId}")
    public ResponseEntity<Account> getAccountById(@PathVariable String accountId) {
        return ResponseEntity.ok(accountService.getAccountById(accountId));
    }

    /**
     * Crea una nueva cuenta de tesorería.
     */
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
     */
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
     * Ejecuta una conversión FX vía Airwallex API.
     */
    @PostMapping("/fx/convert")
    public ResponseEntity<Map<String, Object>> convertFx(
            @RequestParam String sourceAccountId,
            @RequestParam String targetCurrency,
            @RequestParam BigDecimal amount,
            @RequestHeader(value = "X-Request-ID", required = false) String requestId) {

        String effectiveRequestId = (requestId != null && !requestId.isEmpty()) 
            ? requestId 
            : "fx_" + UUID.randomUUID();

        Account sourceAccount = accountService.getAccountById(sourceAccountId);
        BigDecimal fxRate = airwallexAPIService.getFxRate(sourceAccount.getCurrency(), targetCurrency);

        if (fxRate == null) {
            throw FinGuardException.airwallexApiError(
                "No se pudo obtener tasa FX para " + sourceAccount.getCurrency() + "->" + targetCurrency
            );
        }

        BigDecimal convertedAmount = amount.multiply(fxRate).setScale(2, RoundingMode.HALF_UP);

        Map<String, Object> fxResponse = airwallexAPIService.executeFxConversion(
            effectiveRequestId,
            sourceAccount.getCurrency(),
            targetCurrency,
            amount,
            convertedAmount
        );

        return ResponseEntity.ok(fxResponse);
    }

    /**
     * Obtiene las tasas FX disponibles desde Airwallex.
     */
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
     */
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
