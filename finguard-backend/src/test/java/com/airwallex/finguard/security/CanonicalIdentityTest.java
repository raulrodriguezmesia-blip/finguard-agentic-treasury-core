package com.airwallex.finguard.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class CanonicalIdentityTest {

    private static final String ISSUER = "https://issuer.internal.finguard";
    private static final String SUBJECT = "test-user";
    private static final String TENANT = "tenant-a";

    @Test
    void sameSubjectProducesSameIdentity() {
        CanonicalIdentity id1 = new CanonicalIdentity(ISSUER, SUBJECT, TENANT);
        CanonicalIdentity id2 = new CanonicalIdentity(ISSUER, SUBJECT, TENANT);
        assertEquals(id1, id2);
        assertEquals(id1.toCanonicalString(), id2.toCanonicalString());
    }

    @Test
    void differentSubjectProducesDifferentIdentity() {
        CanonicalIdentity id1 = new CanonicalIdentity(ISSUER, "user-1", TENANT);
        CanonicalIdentity id2 = new CanonicalIdentity(ISSUER, "user-2", TENANT);
        assertNotEquals(id1, id2);
        assertNotEquals(id1.toCanonicalString(), id2.toCanonicalString());
    }

    @Test
    void differentTenantProducesDifferentIdentity() {
        CanonicalIdentity id1 = new CanonicalIdentity(ISSUER, SUBJECT, "tenant-a");
        CanonicalIdentity id2 = new CanonicalIdentity(ISSUER, SUBJECT, "tenant-b");
        assertNotEquals(id1, id2);
        assertNotEquals(id1.toCanonicalString(), id2.toCanonicalString());
    }

    @Test
    void differentIssuerProducesDifferentIdentity() {
        CanonicalIdentity id1 = new CanonicalIdentity("https://issuer-a.com", SUBJECT, TENANT);
        CanonicalIdentity id2 = new CanonicalIdentity("https://issuer-b.com", SUBJECT, TENANT);
        assertNotEquals(id1, id2);
        assertNotEquals(id1.toCanonicalString(), id2.toCanonicalString());
    }

    @Test
    void canonicalStringIsUnambiguous() {
        // Ensure that concatenation without delimiters would cause collision
        // but our format prevents it
        CanonicalIdentity id1 = new CanonicalIdentity("a", "bc", "d");
        CanonicalIdentity id2 = new CanonicalIdentity("ab", "c", "d");
        assertNotEquals(id1.toCanonicalString(), id2.toCanonicalString());
    }

    @Test
    void nullIssuerThrows() {
        assertThrows(NullPointerException.class, () -> new CanonicalIdentity(null, SUBJECT, TENANT));
    }

    @Test
    void nullSubjectThrows() {
        assertThrows(NullPointerException.class, () -> new CanonicalIdentity(ISSUER, null, TENANT));
    }

    @Test
    void nullTenantThrows() {
        assertThrows(NullPointerException.class, () -> new CanonicalIdentity(ISSUER, SUBJECT, null));
    }

    @Test
    void blankIssuerThrows() {
        assertThrows(IllegalArgumentException.class, () -> new CanonicalIdentity("", SUBJECT, TENANT));
    }

    @Test
    void blankSubjectThrows() {
        assertThrows(IllegalArgumentException.class, () -> new CanonicalIdentity(ISSUER, "", TENANT));
    }

    @Test
    void blankTenantThrows() {
        assertThrows(IllegalArgumentException.class, () -> new CanonicalIdentity(ISSUER, SUBJECT, ""));
    }

    @Test
    void fromJwtExtractsClaims() {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "HS256")
                .issuer(ISSUER)
                .subject(SUBJECT)
                .claim("tenant", TENANT)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();
        CanonicalIdentity identity = CanonicalIdentity.fromJwt(jwt);
        assertEquals(ISSUER, identity.issuer());
        assertEquals(SUBJECT, identity.subject());
        assertEquals(TENANT, identity.tenant());
    }

    @Test
    void toCanonicalStringUsesBase64() {
        CanonicalIdentity identity = new CanonicalIdentity(ISSUER, SUBJECT, TENANT);
        String canonical = identity.toCanonicalString();
        assertNotNull(canonical);
        assertTrue(canonical.contains("."));
        // Should have 3 parts separated by dots
        String[] parts = canonical.split("\\.");
        assertEquals(3, parts.length);
    }
}