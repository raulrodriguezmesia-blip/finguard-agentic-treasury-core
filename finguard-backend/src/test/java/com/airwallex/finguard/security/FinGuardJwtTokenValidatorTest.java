package com.airwallex.finguard.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * R2 Unit Tests for FinGuardJwtTokenValidator.
 *
 * Validates issuer exact-match, audience containment, and mandatory tenant
 * claim enforcement. Expiry (exp) / not-before (nbf) are validated by
 * JwtTimestampValidator (tested separately via decoder integration tests).
 */
@DisplayName("Unit Tests - FinGuardJwtTokenValidator")
class FinGuardJwtTokenValidatorTest {

    private static final String ISSUER = "https://issuer.internal.finguard";
    private static final String AUDIENCE = "finguard-treasury-core";

    private Jwt jwt(String issuer, String audience, String tenant) {
        Jwt jwt = mock(Jwt.class);
        when(jwt.getClaim("iss")).thenReturn(issuer);
        when(jwt.getClaim("aud")).thenReturn(audience);
        when(jwt.getClaim("tenant")).thenReturn(tenant);
        return jwt;
    }

    private Jwt jwtNoTenant(String issuer, String audience) {
        Jwt jwt = mock(Jwt.class);
        when(jwt.getClaim("iss")).thenReturn(issuer);
        when(jwt.getClaim("aud")).thenReturn(audience);
        when(jwt.getClaim("tenant")).thenReturn(null);
        return jwt;
    }

    private Jwt jwtBlankTenant(String issuer, String audience) {
        Jwt jwt = mock(Jwt.class);
        when(jwt.getClaim("iss")).thenReturn(issuer);
        when(jwt.getClaim("aud")).thenReturn(audience);
        when(jwt.getClaim("tenant")).thenReturn("   ");
        return jwt;
    }

    private Jwt jwtAudienceCollection(String issuer, List<Object> audience) {
        Jwt jwt = mock(Jwt.class);
        when(jwt.getClaim("iss")).thenReturn(issuer);
        when(jwt.getClaim("aud")).thenReturn(audience);
        when(jwt.getClaim("tenant")).thenReturn("tenant-a");
        return jwt;
    }

    @Test
    @DisplayName("Valid token -> success")
    void validTokenReturnsSuccess() {
        FinGuardJwtTokenValidator validator =
                new FinGuardJwtTokenValidator(ISSUER, AUDIENCE);

        OAuth2TokenValidatorResult result = validator.validate(jwt(ISSUER, AUDIENCE, "tenant-a"));

        assertThat(result).isEqualTo(OAuth2TokenValidatorResult.success());
    }

    @Test
    @DisplayName("Wrong issuer -> failure with INVALID_REQUEST")
    void wrongIssuerReturnsFailure() {
        FinGuardJwtTokenValidator validator =
                new FinGuardJwtTokenValidator(ISSUER, AUDIENCE);

        OAuth2TokenValidatorResult result =
                validator.validate(jwt("https://evil.com", AUDIENCE, "tenant-a"));

        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().iterator().next().getErrorCode())
                .isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST);
    }

    @Test
    @DisplayName("Wrong audience -> failure with INVALID_REQUEST")
    void wrongAudienceReturnsFailure() {
        FinGuardJwtTokenValidator validator =
                new FinGuardJwtTokenValidator(ISSUER, AUDIENCE);

        OAuth2TokenValidatorResult result =
                validator.validate(jwt(ISSUER, "wrong-audience", "tenant-a"));

        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().iterator().next().getErrorCode())
                .isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST);
    }

    @Test
    @DisplayName("Audience containing expected audience -> success")
    void audienceContainingExpectedReturnsSuccess() {
        FinGuardJwtTokenValidator validator =
                new FinGuardJwtTokenValidator(ISSUER, AUDIENCE);

        OAuth2TokenValidatorResult result =
                validator.validate(jwtAudienceCollection(ISSUER, List.of("other", AUDIENCE)));

        assertThat(result).isEqualTo(OAuth2TokenValidatorResult.success());
    }

    @Test
    @DisplayName("Missing tenant claim -> failure")
    void missingTenantClaimReturnsFailure() {
        FinGuardJwtTokenValidator validator =
                new FinGuardJwtTokenValidator(ISSUER, AUDIENCE);

        OAuth2TokenValidatorResult result =
                validator.validate(jwtNoTenant(ISSUER, AUDIENCE));

        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().iterator().next().getErrorCode())
                .isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST);
    }

    @Test
    @DisplayName("Blank tenant claim -> failure")
    void blankTenantClaimReturnsFailure() {
        FinGuardJwtTokenValidator validator =
                new FinGuardJwtTokenValidator(ISSUER, AUDIENCE);

        OAuth2TokenValidatorResult result =
                validator.validate(jwtBlankTenant(ISSUER, AUDIENCE));

        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().iterator().next().getErrorCode())
                .isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST);
    }

    @Test
    @DisplayName("Multiple failures accumulate all errors")
    void multipleFailuresAccumulateAllErrors() {
        FinGuardJwtTokenValidator validator =
                new FinGuardJwtTokenValidator(ISSUER, AUDIENCE);

        Jwt badJwt = mock(Jwt.class);
        when(badJwt.getClaim("iss")).thenReturn("wrong-issuer");
        when(badJwt.getClaim("aud")).thenReturn("wrong-audience");
        when(badJwt.getClaim("tenant")).thenReturn(null);

        OAuth2TokenValidatorResult result = validator.validate(badJwt);

        assertThat(result.getErrors()).hasSize(3);
    }
}