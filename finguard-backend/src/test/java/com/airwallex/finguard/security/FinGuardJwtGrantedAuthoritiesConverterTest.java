package com.airwallex.finguard.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * R2 Unit Tests for FinGuardJwtGrantedAuthoritiesConverter.
 *
 * Validates that role/roles claims are converted into ROLE_ prefixed
 * authorities, and that missing or empty claims result in an empty
 * authority set (deny by default).
 */
@DisplayName("Unit Tests - FinGuardJwtGrantedAuthoritiesConverter")
class FinGuardJwtGrantedAuthoritiesConverterTest {

    private Jwt jwtWithClaims(String role, List<String> roles) {
        Jwt jwt = mock(Jwt.class);
        when(jwt.getClaims()).thenReturn(java.util.Map.of(
                "sub", "user-123",
                "role", role != null ? role : "",
                "roles", roles != null ? roles : Collections.emptyList()));
        return jwt;
    }

    @Test
    @DisplayName("Single role claim 'OPERATOR' -> authority ROLE_OPERATOR")
    void singleRoleMapsToAuthority() {
        FinGuardJwtGrantedAuthoritiesConverter converter =
                new FinGuardJwtGrantedAuthoritiesConverter();

        Collection<GrantedAuthority> authorities = converter.convert(
                jwtWithClaims("OPERATOR", null));

        assertThat(authorities).containsExactly(new SimpleGrantedAuthority("ROLE_OPERATOR"));
    }

    @Test
    @DisplayName("Roles claim list -> multiple ROLE_ authorities")
    void rolesListMapsToMultipleAuthorities() {
        FinGuardJwtGrantedAuthoritiesConverter converter =
                new FinGuardJwtGrantedAuthoritiesConverter();

        Collection<GrantedAuthority> authorities = converter.convert(
                jwtWithClaims(null, List.of("VIEWER", "REQUESTER")));

        assertThat(authorities).containsExactlyInAnyOrder(
                new SimpleGrantedAuthority("ROLE_VIEWER"),
                new SimpleGrantedAuthority("ROLE_REQUESTER"));
    }

    @Test
    @DisplayName("Missing role and roles -> empty authorities (deny by default)")
    void missingRolesYieldsEmptyAuthorities() {
        FinGuardJwtGrantedAuthoritiesConverter converter =
                new FinGuardJwtGrantedAuthoritiesConverter();

        Collection<GrantedAuthority> authorities = converter.convert(
                jwtWithClaims(null, null));

        assertThat(authorities).isEmpty();
    }

    @Test
    @DisplayName("Blank role string -> ignored")
    void blankRoleIgnored() {
        FinGuardJwtGrantedAuthoritiesConverter converter =
                new FinGuardJwtGrantedAuthoritiesConverter();

        Collection<GrantedAuthority> authorities = converter.convert(
                jwtWithClaims("  ", null));

        assertThat(authorities).isEmpty();
    }

    @Test
    @DisplayName("Roles list with blank entries -> only non-blank entries mapped")
    void rolesListWithBlankEntriesFiltersBlanks() {
        FinGuardJwtGrantedAuthoritiesConverter converter =
                new FinGuardJwtGrantedAuthoritiesConverter();

        Collection<GrantedAuthority> authorities = converter.convert(
                jwtWithClaims(null, List.of("VIEWER", "  ", "OPERATOR")));

        assertThat(authorities).containsExactlyInAnyOrder(
                new SimpleGrantedAuthority("ROLE_VIEWER"),
                new SimpleGrantedAuthority("ROLE_OPERATOR"));
    }

    @Test
    @DisplayName("Role claim with whitespace trimmed and uppercase")
    void roleClaimIsTrimmedAndUppercased() {
        FinGuardJwtGrantedAuthoritiesConverter converter =
                new FinGuardJwtGrantedAuthoritiesConverter();

        Collection<GrantedAuthority> authorities = converter.convert(
                jwtWithClaims(" operator ", null));

        assertThat(authorities).containsExactly(new SimpleGrantedAuthority("ROLE_OPERATOR"));
    }

    @Test
    @DisplayName("Unknown role 'SUPERADMIN' -> maps to ROLE_SUPERADMIN (method security denies)")
    void unknownRoleMapsToAuthorityButDeniedByMethodSecurity() {
        FinGuardJwtGrantedAuthoritiesConverter converter =
                new FinGuardJwtGrantedAuthoritiesConverter();

        Collection<GrantedAuthority> authorities = converter.convert(
                jwtWithClaims("SUPERADMIN", null));

        // The converter maps the role faithfully; method-level security
        // (hasRole/hasAnyRole) is responsible for whitelisting known roles.
        assertThat(authorities).containsExactly(new SimpleGrantedAuthority("ROLE_SUPERADMIN"));
    }
}