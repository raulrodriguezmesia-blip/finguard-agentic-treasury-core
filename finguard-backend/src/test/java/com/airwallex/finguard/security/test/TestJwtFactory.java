package com.airwallex.finguard.security.test;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Date;

/**
 * Factory para crear JWTs firmados con HS256 usando el secreto de perfil test.
 * Cada token se construye una sola vez y se firma exactamente una vez:
 *   - Tokens válidos/expirados/issuer-audience incorrectos se firman con el
 *     secreto CORRECTO (el defecto está en los claims, no en la firma).
 *   - El token de firma inválida se firma con un secreto INCORRECTO
 *     (el defecto está en la firma; el decoder debe rechazarlo con 401).
 * No se debilita la validación de firma del decoder.
 */
public final class TestJwtFactory {

    private static final String SECRET = "finguard-test-secret-key-at-least-32-bytes!!";
    private static final String ISSUER = "https://issuer.internal.finguard";
    private static final String AUDIENCE = "finguard-treasury-core";

    private TestJwtFactory() {
    }

    private static String sign(JWTClaimsSet claims, String secret) throws JOSEException {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    /**
     * Token válido con tenant y rol dados (firma correcta, claims correctos).
     */
    public static String validJwt(String tenant, String role) throws JOSEException {
        return sign(baseClaims(ISSUER, AUDIENCE, tenant, role), SECRET);
    }

    /**
     * Token con firma inválida: claims correctos pero secreto incorrecto -> 401.
     */
    public static String invalidSignatureJwt(String tenant, String role) throws JOSEException {
        return sign(baseClaims(ISSUER, AUDIENCE, tenant, role),
                "wrong-secret-key-with-at-least-32-bytes!!");
    }

    /**
     * Token expirado: firma correcta, exp en el pasado -> 401.
     */
    public static String expiredJwt(String tenant, String role) throws JOSEException {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(Collections.singletonList(AUDIENCE))
                .subject("test-user")
                .claim("tenant", tenant)
                .claim("role", role)
                .expirationTime(new Date(System.currentTimeMillis() - 100_000L))
                .build();
        return sign(claims, SECRET);
    }

    /**
     * Token con issuer incorrecto: firma correcta, iss de atacante -> 401.
     */
    public static String invalidIssuerJwt(String tenant, String role) throws JOSEException {
        return sign(baseClaims("https://evil.attacker.com", AUDIENCE, tenant, role), SECRET);
    }

    /**
     * Token con audience incorrecta: firma correcta, aud ajena -> 401.
     */
    public static String invalidAudienceJwt(String tenant, String role) throws JOSEException {
        return sign(baseClaims(ISSUER, "evil-audience", tenant, role), SECRET);
    }

    /**
     * Token sin claim tenant: firma correcta, tenant ausente -> 401.
     */
    public static String missingTenantJwt(String role) throws JOSEException {
        return sign(baseClaims(ISSUER, AUDIENCE, null, role), SECRET);
    }

    private static JWTClaimsSet baseClaims(String issuer, String audience, String tenant, String role) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(Collections.singletonList(audience))
                .subject("test-user")
                .expirationTime(new Date(System.currentTimeMillis() + 3600_000L));
        if (tenant != null) {
            builder.claim("tenant", tenant);
        }
        if (role != null) {
            builder.claim("role", role);
        }
        return builder.build();
    }
}