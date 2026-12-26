package com.airwallex.finguard.security;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Cadena de validación de tokens de FinGuard, compartida por todos los
 * decodificadores (producción JWKS y test HS256).
 *
 * Valida en orden:
 *   1. exp / nbf (JwtTimestampValidator)
 *   2. issuer exacto, audience, tenant obligatorio (FinGuardJwtTokenValidator)
 *
 * La firma la valida el decodificador subyacente (JWKS o secreto de test).
 */
public final class FinGuardJwtDecoders {

    private FinGuardJwtDecoders() {
    }

    public static void configureValidation(NimbusJwtDecoder decoder, String issuer, String audience) {
        OAuth2TokenValidator<Jwt> timestampValidator = new JwtTimestampValidator();
        OAuth2TokenValidator<Jwt> finGuardValidator = new FinGuardJwtTokenValidator(issuer, audience);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestampValidator, finGuardValidator));
    }
}