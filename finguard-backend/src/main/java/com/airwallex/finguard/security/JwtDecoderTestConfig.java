package com.airwallex.finguard.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

/**
 * Decodificador JWT del perfil test: HS256 con secreto de test.
 *
 * NO es un decodificador de producción ni un dummy que acepte cualquier token:
 * aplica exactamente la misma cadena de validación que producción
 * (firma + exp/nbf + issuer + audience + tenant obligatorio). La única
 * diferencia es el origen de la clave de firma (secreto compartido de test
 * en lugar de JWKS), para poder ejecutar los tests sin red.
 *
 * Este bean existe únicamente con el perfil "test"; la startup de producción
 * nunca lo registra.
 */
@Configuration
@Profile("test")
public class JwtDecoderTestConfig {

    /**
     * Secreto de test obligatorio (perfil test). Debe tener al menos 32 bytes.
     */
    @Value("${finguard.security.jwt.test-secret}")
    private String testSecret;

    @Value("${finguard.security.jwt.issuer}")
    private String issuer;

    @Value("${finguard.security.jwt.audience}")
    private String audience;

    @Bean
    public JwtDecoder jwtDecoder() {
        byte[] secretBytes = testSecret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            throw new IllegalStateException(
                    "finguard.security.jwt.test-secret must be at least 32 bytes for HS256");
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(secretBytes, "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        FinGuardJwtDecoders.configureValidation(decoder, issuer, audience);
        return decoder;
    }
}