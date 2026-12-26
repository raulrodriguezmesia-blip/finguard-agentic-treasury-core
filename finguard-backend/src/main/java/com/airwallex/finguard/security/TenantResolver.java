package com.airwallex.finguard.security;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Resolves the tenant identifier of the current call.
 *
 * Rules (fail-closed, no silent fallback):
 *   - The tenant is read ONLY from the tenant claim of the authenticated
 *     JWT. The claim is mandatory: FinGuardJwtTokenValidator rejects tokens
 *     without a tenant claim, so a token that reaches here always has one.
 *   - If there is no authenticated JWT (internal calls, tests without a
 *     security context), {@link #requireCurrentTenant()} throws
 *     AccessDeniedException instead of guessing a tenant.
 *
 * The tenant is NEVER taken from request parameters or headers.
 */
public final class TenantResolver {

    private TenantResolver() {
    }

    /**
     * Returns the tenant of the current authenticated JWT.
     *
     * @throws AccessDeniedException if there is no authenticated JWT
     *         or the JWT has no non-blank tenant claim.
     */
    public static String requireCurrentTenant() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication instanceof JwtAuthenticationToken jwtAuth) {
            Object tenantClaim = jwtAuth.getToken().getClaim("tenant");
            if (tenantClaim instanceof String tenant && !tenant.isBlank()) {
                return tenant;
            }
        }

        // Fail closed: never assume a default tenant.
        throw new AccessDeniedException("No authenticated tenant identity available");
    }
}