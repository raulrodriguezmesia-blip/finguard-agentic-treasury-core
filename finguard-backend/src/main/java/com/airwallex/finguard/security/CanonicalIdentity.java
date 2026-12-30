package com.airwallex.finguard.security;

import org.springframework.security.oauth2.jwt.Jwt;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

/**
 * Identidad canónica derivada del JWT validado.
 *
 * Representación estable y no ambigua basada en issuer, subject y tenant.
 * Formato: Base64(issuer) + "." + Base64(subject) + "." + Base64(tenant)
 *
 * Este formato previene colisiones por concatenación simple porque:
 * - Base64 no contiene el delimitador "."
 * - Cada componente se codifica independientemente
 * - Dos identidades distintas siempre producen representaciones distintas
 *
 * La identidad es estable entre sesiones JWT del mismo usuario:
 * dos tokens con el mismo issuer, subject y tenant producen la misma identidad.
 */
public record CanonicalIdentity(String issuer, String subject, String tenant) {

    public CanonicalIdentity {
        Objects.requireNonNull(issuer, "issuer must not be null");
        Objects.requireNonNull(subject, "subject must not be null");
        Objects.requireNonNull(tenant, "tenant must not be null");
        if (issuer.isBlank()) throw new IllegalArgumentException("issuer must not be blank");
        if (subject.isBlank()) throw new IllegalArgumentException("subject must not be blank");
        if (tenant.isBlank()) throw new IllegalArgumentException("tenant must not be blank");
        // Verificar que la identidad canónica cabe en VARCHAR(512)
        String canonical = b64(issuer) + "." + b64(subject) + "." + b64(tenant);
        if (canonical.length() > 512) {
            throw new IllegalArgumentException("Canonical identity exceeds maximum length of 512 characters: " + canonical.length());
        }
    }

    /**
     * Deriva la identidad canónica de un JWT validado.
     */
    public static CanonicalIdentity fromJwt(Jwt jwt) {
        String issuer = jwt.getIssuer() != null ? jwt.getIssuer().toString() : null;
        String subject = jwt.getSubject();
        Object tenantClaim = jwt.getClaim("tenant");
        String tenant = tenantClaim instanceof String t ? t : null;
        return new CanonicalIdentity(issuer, subject, tenant);
    }

    /**
     * Reconstruye una identidad canónica desde su representación canónica.
     * Formato: Base64(issuer) + "." + Base64(subject) + "." + Base64(tenant)
     */
    public static CanonicalIdentity fromCanonicalString(String canonical) {
        if (canonical == null || canonical.isBlank()) {
            throw new IllegalArgumentException("Canonical identity string must not be null or blank");
        }
        String[] parts = canonical.split("\\.", 3);
        if (parts.length != 3) {
            throw new IllegalArgumentException("Invalid canonical identity format: expected 3 parts separated by '.'");
        }
        String issuer = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
        String subject = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String tenant = new String(Base64.getUrlDecoder().decode(parts[2]), StandardCharsets.UTF_8);
        return new CanonicalIdentity(issuer, subject, tenant);
    }

    /**
     * Representación canónica estable y no ambigua.
     * Formato: Base64(issuer) + "." + Base64(subject) + "." + Base64(tenant)
     */
    public String toCanonicalString() {
        return b64(issuer) + "." + b64(subject) + "." + b64(tenant);
    }

    private static String b64(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public String toString() {
        return "CanonicalIdentity[iss=" + issuer + ",sub=" + subject + ",tenant=" + tenant + "]";
    }
}