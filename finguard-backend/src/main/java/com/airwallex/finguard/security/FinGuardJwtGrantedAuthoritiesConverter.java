package com.airwallex.finguard.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Converts FinGuard JWT claims into Spring Security authorities.
 *
 * Recognized claims (never taken from the HTTP client):
 *   - role    : single role string, e.g. "OPERATOR"
 *   - roles   : array of roles, e.g. ["VIEWER","APPROVER"]
 *   - tenant  : tenant identifier (not an authority; used by services for isolation)
 *
 * Roles are prefixed with ROLE_ so that @PreAuthorize("hasRole('OPERATOR')") matches.
 * Unknown/absent role claims result in an empty authority collection (deny by default).
 */
public final class FinGuardJwtGrantedAuthoritiesConverter implements Converter<Jwt, Collection<GrantedAuthority>> {

    private static final String ROLE_PREFIX = "ROLE_";

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        List<GrantedAuthority> authorities = new ArrayList<>();

        Object roleClaim = jwt.getClaims().get("role");
        if (roleClaim instanceof String single && !single.isBlank()) {
            authorities.add(new SimpleGrantedAuthority(ROLE_PREFIX + sanitize(single)));
        }

        Object rolesClaim = jwt.getClaims().get("roles");
        if (rolesClaim instanceof Collection<?> roles) {
            for (Object role : roles) {
                if (role instanceof String value && !value.isBlank()) {
                    authorities.add(new SimpleGrantedAuthority(ROLE_PREFIX + sanitize(value)));
                }
            }
        }

        return Collections.unmodifiableList(authorities);
    }

    private static String sanitize(String role) {
        return role.trim().toUpperCase(Locale.ROOT);
    }
}
