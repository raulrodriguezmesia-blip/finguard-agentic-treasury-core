package com.airwallex.finguard.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.frameoptions.XFrameOptionsHeaderWriter;

/**
 * FinGuard deny-by-default gateway boundary.
 *
 * - Stateless (no sesiones).
 * - CSRF deshabilitado (API REST sin sesiones de navegador).
 * - Solo health probes sin autenticación (actuador + /api/v1/treasury/health).
 * - Cualquier otra ruta requiere autenticación JWT válida (401 sin token).
 * - La decodificación y validación del JWT se inyectan desde configuraciones
 *   por perfil: {@link JwtDecoderProductionConfig} (JWKS, producción) o
 *   {@link JwtDecoderTestConfig} (HS256 local, solo perfil test).
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
public class SecurityConfig {

    /**
     * Configuración JWT obligatoria. No hay defaults en el código: si la
     * configuración JWT falta (jwk-set-uri, issuer, audience) el arranque
     * falla (fail-closed). application.yml aporta valores por defecto con
     * sobrescritura vía variables de entorno para entornos locales.
     */
    @Value("${finguard.security.jwt.jwk-set-uri}")
    String jwkSetUri;

    @Value("${finguard.security.jwt.issuer}")
    String issuer;

    @Value("${finguard.security.jwt.audience}")
    String audience;

    /**
     * FinGuard deny-by-default gateway boundary.
     * Every request requires authentication unless explicitly permitted.
     * Only health probes are unauthenticated so load balancers / monitors can probe.
     * The tenant identity is always taken from the validated JWT, never from the request.
     */
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/treasury/health").permitAll()
                        .anyRequest().authenticated()
                )
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt
                                .jwtAuthenticationConverter(jwtAuthenticationConverter())
                        )
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(new BearerTokenAuthenticationEntryPoint())
                        .accessDeniedHandler(new BearerTokenAccessDeniedHandler())
                )
                        .headers(h -> h.frameOptions(frameOptions -> frameOptions.sameOrigin()));

        return http.build();
    }

    /**
     * Maps JWT claims to Spring Security authorities.
     * Claims accepted:
     *   role            -> single role string, prefixed with ROLE_
     *   roles           -> array/list of roles, prefixed with ROLE_
     *   tenant          -> tenant identifier exposed as JWT claim for tenant isolation.
     * The client never supplies roles or tenant; they are always read from the token.
     */
    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new FinGuardJwtGrantedAuthoritiesConverter());
        converter.setPrincipalClaimName("sub");
        return converter;
    }
}
