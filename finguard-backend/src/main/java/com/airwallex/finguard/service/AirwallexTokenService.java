package com.airwallex.finguard.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Instant;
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

    private final WebClient webClient;

    public AirwallexTokenService(WebClient airwallexClient) {
        this.webClient = airwallexClient;
    }

    public synchronized String getValidToken() {
        if (accessToken == null || (expiry != null && Instant.now().isAfter(expiry))) {
            refresh();
        }
        return accessToken;
    }

    private void refresh() {
        log.info("Requesting new Airwallex access token...");
        Response response = webClient
            .post()
            .uri("/api/v1/authentication/login")
            .header("x-api-key", apiKey)
            .header("x-client-id", clientId)
            .header("Content-Type", "application/json")
            .bodyValue(Map.of("api_key", apiKey, "client_id", clientId))
            .retrieve()
            .bodyToMono(Response.class)
            .block();

        if (response != null && response.access_token() != null) {
            accessToken = response.access_token();
            expiry = Instant.now().plusSeconds(response.expires_in() - 60); // 60s buffer
            log.info("Airwallex access token obtained, expires in {}s", response.expires_in());
        } else {
            throw new IllegalStateException("Failed to obtain Airwallex access token");
        }
    }

    // Simple record for Airwallex auth response in Java 21
    private record Response(String access_token, int expires_in) {}
}
