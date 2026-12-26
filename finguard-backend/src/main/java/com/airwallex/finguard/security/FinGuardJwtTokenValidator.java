package com.airwallex.finguard.security;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Validates the FinGuard token contract beyond signature and expiry:
 *   - iss  must match the configured issuer exactly
 *   - aud  must contain the configured audience (accepts String or Collection)
 *   - tenant claim must be present and non-blank (tenant isolation contract)
 *
 * Expiry (exp) and not-before (nbf) are validated by JwtTimestampValidator
 * which is composed together with this validator at the decoder.
 */
public final class FinGuardJwtTokenValidator implements OAuth2TokenValidator<Jwt> {

    private final String expectedIssuer;
    private final String expectedAudience;

    public FinGuardJwtTokenValidator(String expectedIssuer, String expectedAudience) {
        this.expectedIssuer = expectedIssuer;
        this.expectedAudience = expectedAudience;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        List<OAuth2Error> errors = new ArrayList<>();

        if (!issuerMatches(jwt)) {
            errors.add(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST,
                    "Issuer does not match configured FinGuard issuer", null));
        }

        if (!audienceMatches(jwt)) {
            errors.add(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST,
                    "Audience does not include FinGuard treasury core", null));
        }

        if (!tenantClaimPresent(jwt)) {
            errors.add(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST,
                    "Token is missing the mandatory tenant claim", null));
        }

        return errors.isEmpty()
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(errors);
    }

    private boolean issuerMatches(Jwt jwt) {
        Object issuer = jwt.getClaim("iss");
        return issuer instanceof String value && expectedIssuer.equals(value);
    }

    private boolean audienceMatches(Jwt jwt) {
        Object audience = jwt.getClaim("aud");
        if (audience instanceof String single) {
            return expectedAudience.equals(single);
        }
        if (audience instanceof Collection<?> audiences) {
            return audiences.contains(expectedAudience);
        }
        return false;
    }

    private boolean tenantClaimPresent(Jwt jwt) {
        Object tenant = jwt.getClaim("tenant");
        return tenant instanceof String value && !value.isBlank();
    }
}
