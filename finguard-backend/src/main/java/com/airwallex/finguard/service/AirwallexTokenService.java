package com.airwallex.finguard.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class AirwallexTokenService {

    private static final Logger log = LoggerFactory.getLogger(AirwallexTokenService.class);

    @Value("${airwallex.api-base-url:https://api.sandbox.airwallex.com}")
    private String apiBaseUrl;

    @Value("${airwallex.client-id}")
    private String clientId;

    @Value("${airwallex.api-key}")
    private String apiKey;

    private volatile String accessToken;
    private volatile Instant expiry;

    private final RestClient restClient;

    public AirwallexTokenService(RestClient airwallexClient) {
        this.restClient = airwallexClient;
    }

    public synchronized String getValidToken() {
        if (accessToken == null || (expiry != null && Instant.now().isAfter(expiry))) {
            refresh();
        }
        return accessToken;
    }

    private void refresh() {
        log.info("Requesting new Airwallex access token...");
        Map<String, Object> response = restClient
            .post()
            .uri("/api/v1/authentication/login")
            .header("x-api-key", apiKey)
            .header("x-client-id", clientId)
            .header("Content-Type", "application/json")
            .body(new LinkedHashMap<>(Map.of("api_key", apiKey, "client_id", clientId)))
            .retrieve()
            .body(Map.class);

        if (response != null && response.get("access_token") != null) {
            accessToken = (String) response.get("access_token");
            Number expiresIn = (Number) response.get("expires_in");
            expiry = Instant.now().plusSeconds(expiresIn.longValue() - 60); // 60s buffer
            log.info("Airwallex access token obtained, expires in {}s", expiresIn);
        } else {
            throw new IllegalStateException("Failed to obtain Airwallex access token");
        }
    }
}
