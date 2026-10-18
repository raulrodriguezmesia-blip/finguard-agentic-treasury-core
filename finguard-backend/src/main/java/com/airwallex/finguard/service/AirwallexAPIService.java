package com.airwallex.finguard.service;

import com.airwallex.finguard.exception.FinGuardException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@Service
public class AirwallexAPIService {

    private static final Logger log = LoggerFactory.getLogger(AirwallexAPIService.class);

    private final RestClient restClient;
    private final AirwallexTokenService tokenService;

    @Value("${airwallex.api-base-url:https://api.sandbox.airwallex.com}")
    private String apiBaseUrl;

    public AirwallexAPIService(RestClient restClient, AirwallexTokenService tokenService) {
        this.restClient = restClient;
        this.tokenService = tokenService;
    }

    /**
     * Obtiene las tasas de cambio (FX) desde Airwallex Sandbox API.
     */
    public BigDecimal getFxRate(String baseCurrency, String quoteCurrency) {
        try {
            String token = tokenService.getValidToken();
            Map<String, Object> response = restClient.get()
                .uri("/api/v1/fx/rates?base={base}&quote={quote}", baseCurrency, quoteCurrency)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(Map.class);

            if (response != null && response.containsKey("rate")) {
                return new BigDecimal(response.get("rate").toString());
            }
            return null;
        } catch (Exception e) {
            log.warn("No se pudo obtener tasa FX de Airwallex para {}/{}", baseCurrency, quoteCurrency, e.getMessage());
            return null;
        }
    }

    /**
     * Obtiene la tasa media del mercado para validación de spread.
     */
    public BigDecimal getMidRate(String baseCurrency, String quoteCurrency) {
        // En producción, consultaría el endpoint de mid-rate de Airwallex
        return getFxRate(baseCurrency, quoteCurrency);
    }

    /**
     * Ejecuta una conversión FX vía Airwallex Sandbox API.
     */
    public Map<String, Object> executeFxConversion(String requestId,
                                                   String sourceCurrency,
                                                   String targetCurrency,
                                                   BigDecimal amount,
                                                   BigDecimal convertedAmount) {
        try {
            String token = tokenService.getValidToken();

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("request_id", requestId);
            body.put("source_currency", sourceCurrency);
            body.put("target_currency", targetCurrency);
            body.put("source_amount", amount.doubleValue());
            body.put("target_amount", convertedAmount.doubleValue());
            body.put("type", "CONVERSION");

            Map<String, Object> response = restClient.post()
                .uri("/api/v1/fx/conversions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Map.class);

            if (response != null && "SUCCESS".equals(response.get("status"))) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("success", true);
                result.put("reference_id", response.getOrDefault("conversion_id", requestId));
                result.put("rate", response.getOrDefault("rate", null));
                result.put("executed_amount", convertedAmount);
                result.put("target_currency", targetCurrency);
                return result;
            }

            Map<String, Object> errorResult = new LinkedHashMap<>();
            errorResult.put("success", false);
            errorResult.put("error", response != null ? response.get("error") : "Unknown error");
            return errorResult;

        } catch (Exception e) {
            log.error("Error ejecutando conversión FX en Airwallex: {}", e.getMessage(), e);
            Map<String, Object> errorResult = new LinkedHashMap<>();
            errorResult.put("success", false);
            errorResult.put("error", e.getMessage());
            return errorResult;
        }
    }

    /**
     * Obtiene los balances de todas las cuentas desde Airwallex Sandbox.
     */
    public Map<String, Object> getBalances() {
        try {
            String token = tokenService.getValidToken();
            Map<String, Object> response = restClient.get()
                .uri("/api/v1/accounts/balances")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(Map.class);
            return response != null ? response : Collections.emptyMap();
        } catch (Exception e) {
            log.warn("No se pudieron obtener balances de Airwallex: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    /**
     * Obtiene las tasas FX disponibles desde Airwallex.
     */
    public Map<String, BigDecimal> getAvailableFxRates() {
        Map<String, BigDecimal> rates = new HashMap<>();
        // Tasas de ejemplo para las principales pares (en producción vendrían de la API)
        rates.put("USD_EUR", new BigDecimal("0.93"));
        rates.put("EUR_USD", new BigDecimal("1.08"));
        rates.put("USD_GBP", new BigDecimal("0.79"));
        rates.put("GBP_USD", new BigDecimal("1.27"));
        rates.put("USD_MXN", new BigDecimal("17.50"));
        rates.put("MXN_USD", new BigDecimal("0.057"));
        return rates;
    }
}
