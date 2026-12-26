package com.airwallex.finguard.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Decodificador JWT de producción (perfil distinto de test): clave pública vía
 * JWKS (https://issuer/.well-known/jwks.json) con validación real de firma.
 *
 * Algoritmos admitidos: RS256 únicamente (restringido explícitamente).
 * La startup falla si falta la configuración JWT obligatoria (@Value sin default).
 */
@Configuration
@Profile("!test")
public class JwtDecoderProductionConfig {

    @Value("${finguard.security.jwt.jwk-set-uri}")
    private String jwkSetUri;

    @Value("${finguard.security.jwt.issuer}")
    private String issuer;

    @Value("${finguard.security.jwt.audience}")
    private String audience;

    @Bean
    public JwtDecoder jwtDecoder() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        FinGuardJwtDecoders.configureValidation(decoder, issuer, audience);
        return decoder;
    }
}