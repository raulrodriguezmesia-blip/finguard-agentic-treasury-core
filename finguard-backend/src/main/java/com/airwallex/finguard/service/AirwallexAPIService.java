package com.airwallex.finguard.service;

import com.airwallex.finguard.service.ProviderResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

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
                .header("Authorization", "Bearer " + token)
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
     * <p>
     * Clasificación estricta de la respuesta:
     * - 2xx + "SUCCESS" en el cuerpo → {@link ProviderResult#confirmed}(referenceId, rate)
     * - 4xx → {@link ProviderResult#rejected}(errorMessage)
     * - Error de servidor / timeout → {@link ProviderResult#ambiguous}(errorMessage)
     * </p>
     */
    public ProviderResult executeFxConversionResult(String requestId,
                                                    String sourceCurrency,
                                                    String targetCurrency,
                                                    BigDecimal amount,
                                                    BigDecimal convertedAmount) {
        try {
            String token = tokenService.getValidToken();

            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("request_id", requestId);
            body.put("source_currency", sourceCurrency);
            body.put("target_currency", targetCurrency);
            body.put("source_amount", amount.doubleValue());
            body.put("target_amount", convertedAmount.doubleValue());
            body.put("type", "CONVERSION");

            // Llamada al proveedor FUERA de transacción de BD (H5: no ACID distribuido)
            Map<String, Object> response = restClient.post()
                .uri("/api/v1/fx/conversions")
                .header("Authorization", "Bearer " + token)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .accept(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Map.class);

            // Clasificación estricta basada en el contenido de la respuesta
            if (response != null && response.containsKey("status")
                && "SUCCESS".equals(response.get("status"))) {
                String referenceId = (String) response.getOrDefault("conversion_id", requestId);
                BigDecimal rate = (response != null && response.containsKey("rate"))
                    ? new BigDecimal(response.get("rate").toString())
                    : null;
                return ProviderResult.confirmed(referenceId, rate);
            }

            // No fue SUCCESS con 2xx → determinar clase HTTP
            HttpStatus httpStatus = HttpStatus.valueOf(
                response != null && response.containsKey("status")
                    ? (Integer) response.get("status")
                    : 500);

            if (httpStatus.is4xxClientError()) {
                String errorMsg = httpStatus.getReasonPhrase();
                if (response != null && response.containsKey("error")) {
                    errorMsg = (String) response.get("error");
                }
                return ProviderResult.rejected(errorMsg);
            }

            // Error de servidor o timeout
            String errorMsg = httpStatus != null ? httpStatus.getReasonPhrase() : "Timeout communicating with provider";
            return ProviderResult.ambiguous(errorMsg);

        } catch (Exception e) {
            log.error("Error ejecutando conversión FX en Airwallex: {}", e.getMessage(), e);
            return ProviderResult.ambiguous(e.getMessage());
        }
    }

    /**
     * Método legado mantenido para compatibilidad con pruebas unitarias y rutas
     * que aún no han sido migradas a la nueva clasificación ProviderResult.
     * Delega en executeFxConversionResult internamente para evitar duplicidad
     * de lógica de llamada al proveedor y clasificación.
     */
    public Map<String, Object> executeFxConversion(String requestId,
                                                   String sourceCurrency,
                                                   String targetCurrency,
                                                   BigDecimal amount,
                                                   BigDecimal convertedAmount) {
        ProviderResult result = executeFxConversionResult(requestId, sourceCurrency, targetCurrency, amount, convertedAmount);
        Map<String, Object> legacy = new java.util.LinkedHashMap<>();
        legacy.put("success", result.success());
        legacy.put("reference_id", result.referenceId());
        legacy.put("outcome", result.outcome());
        if (result.rate() != null) {
            legacy.put("rate", result.rate());
        }
        if (result.errorMessage() != null) {
            legacy.put("error", result.errorMessage());
        }
        return legacy;
    }

    /**
     * Obtiene los balances de todas las cuentas desde Airwallex Sandbox.
     */
    public Map<String, Object> getBalances() {
        try {
            String token = tokenService.getValidToken();
            Map<String, Object> response = restClient.get()
                .uri("/api/v1/accounts/balances")
                .header("Authorization", "Bearer " + token)
                .accept(org.springframework.http.MediaType.APPLICATION_JSON)
                .retrieve()
                .body(Map.class);
            return response != null ? response : java.util.Collections.emptyMap();
        } catch (Exception e) {
            log.warn("No se pudieron obtener balances de Airwallex: {}", e.getMessage());
            return java.util.Collections.emptyMap();
        }
    }

    /**
     * Obtiene las tasas FX disponibles desde Airwallex.
     * (Versión simplificada para F3 - las tasas reales vienen del provider).
     */
    public Map<String, BigDecimal> getAvailableFxRates() {
        Map<String, BigDecimal> rates = new java.util.HashMap<>();
        // En F3 las tasas vienen del provider real; aquí valores placeholder
        rates.put("USD_EUR", new BigDecimal("0.93"));
        rates.put("EUR_USD", new BigDecimal("1.08"));
        rates.put("USD_GBP", new BigDecimal("0.79"));
        rates.put("GBP_USD", new BigDecimal("1.27"));
        rates.put("USD_MXN", new BigDecimal("17.50"));
        rates.put("MXN_USD", new BigDecimal("0.057"));
        return rates;
    }
}