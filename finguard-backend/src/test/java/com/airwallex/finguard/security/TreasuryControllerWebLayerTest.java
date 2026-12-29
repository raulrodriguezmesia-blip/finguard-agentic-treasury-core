package com.airwallex.finguard.security;

import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.controller.TreasuryController;
import com.airwallex.finguard.execution.TreasuryExecutionGateway;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.security.test.TestJwtFactory;
import com.airwallex.finguard.service.AccountService;
import com.airwallex.finguard.service.AirwallexAPIService;
import com.airwallex.finguard.service.IdempotencyService;
import com.airwallex.finguard.service.TreasuryControllerService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * R2 Security Integration Tests for TreasuryController.
 *
 * All requests traverse the real SecurityFilterChain (deny-by-default) and
 * the test-profile JwtDecoder (HS256 with the shared test secret), so
 * cryptographic validation (signature, exp, iss, aud, tenant) is exercised.
 *
 * RBAC cases use tokens with specific role claims mapped by
 * FinGuardJwtGrantedAuthoritiesConverter.
 */
@WebMvcTest(TreasuryController.class)
@ActiveProfiles("test")
@Import({SecurityConfig.class, JwtDecoderTestConfig.class})
@DisplayName("R2 Security Tests - JWT, RBAC and Tenant Isolation")
class TreasuryControllerWebLayerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private TreasuryControllerService treasuryControllerService;

    @MockBean
    private AccountService accountService;

    @MockBean
    private AirwallexAPIService airwallexAPIService;

    @MockBean
    private AuthorizationService authorizationService;

    @MockBean
    private TreasuryExecutionGateway treasuryExecutionGateway;

    @MockBean
    private IdempotencyService idempotencyService;

    private static final String ACCOUNTS_ENDPOINT = "/api/v1/treasury/accounts";
    private static final String EVALUATE_ENDPOINT = "/api/v1/treasury/evaluate";
    private static final String FX_CONVERT_ENDPOINT = "/api/v1/treasury/fx/convert";
    private static final String HEALTH_ENDPOINT = "/api/v1/treasury/health";

    // =========================================================================
    // NESTED: JWT VALIDATION (through the real test-profile decoder)
    // =========================================================================
    @Nested
    @DisplayName("JWT Validation - cryptographic and claim validation via real decoder")
    class JwtValidationTests {

        @Test
        @DisplayName("Missing JWT -> 401")
        void missingJwtReturns401() throws Exception {
            mockMvc.perform(get(ACCOUNTS_ENDPOINT))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Invalid signature -> 401")
        void invalidSignatureReturns401() throws Exception {
            String jwt = TestJwtFactory.invalidSignatureJwt("tenant-a", "OPERATOR");
            mockMvc.perform(get(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Expired JWT -> 401")
        void expiredJwtReturns401() throws Exception {
            String jwt = TestJwtFactory.expiredJwt("tenant-a", "OPERATOR");
            mockMvc.perform(get(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Invalid issuer -> 401")
        void invalidIssuerReturns401() throws Exception {
            String jwt = TestJwtFactory.invalidIssuerJwt("tenant-a", "OPERATOR");
            mockMvc.perform(get(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Invalid audience -> 401")
        void invalidAudienceReturns401() throws Exception {
            String jwt = TestJwtFactory.invalidAudienceJwt("tenant-a", "OPERATOR");
            mockMvc.perform(get(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Missing tenant claim -> 401")
        void missingTenantReturns401() throws Exception {
            String jwt = TestJwtFactory.missingTenantJwt("OPERATOR");
            mockMvc.perform(get(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Garbage token -> 401")
        void garbageTokenReturns401() throws Exception {
            mockMvc.perform(get(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer this-is-not-a-jwt"))
                    .andExpect(status().isUnauthorized());
        }
    }

    // =========================================================================
    // NESTED: RBAC - Role-based access control
    // =========================================================================
    @Nested
    @DisplayName("RBAC - Role enforcement per endpoint")
    class RbacTests {

        @Test
        @DisplayName("VIEWER can read accounts -> 200")
        void viewerCanReadAccounts() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "VIEWER");
            when(accountService.getAllAccounts()).thenReturn(List.of());
            mockMvc.perform(get(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("VIEWER cannot create account -> 403")
        void viewerCannotCreateAccount() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "VIEWER");
            mockMvc.perform(post(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt)
                            .param("accountId", "ACC_TEST")
                            .param("currency", "USD")
                            .param("initialBalance", "100")
                            .param("currencyName", "US Dollar"))
                    .andExpect(status().isForbidden());
        }

        @Test
        @DisplayName("OPERATOR can create account -> documented success response")
        void operatorCanCreateAccount() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "OPERATOR");
            Account mockAccount = new Account("ACC_TEST", "USD", new BigDecimal("100"), "US Dollar", "tenant-a");
            when(accountService.createAccount(anyString(), anyString(), any(BigDecimal.class), anyString()))
                    .thenReturn(mockAccount);
            mockMvc.perform(post(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt)
                            .param("accountId", "ACC_TEST")
                            .param("currency", "USD")
                            .param("initialBalance", "100")
                            .param("currencyName", "US Dollar"))
                    .andExpect(status().isOk()); // Controller returns 200 (existing contract)
        }

        @Test
        @DisplayName("VIEWER cannot execute FX conversion -> 403")
        void viewerCannotExecuteFx() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "VIEWER");
            mockMvc.perform(post(FX_CONVERT_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt)
                            .param("sourceAccountId", "ACC_TEST")
                            .param("targetCurrency", "EUR")
                            .param("amount", "100")
                            .param("authorizationId", "auth-123"))
                    .andExpect(status().isForbidden());
        }

        @Test
        @DisplayName("OPERATOR cannot access evaluate -> 403 (RBAC restrictivo)")
        void operatorCannotEvaluate() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "OPERATOR");
            mockMvc.perform(post(EVALUATE_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt)
                            .header("X-Request-ID", "eval-123"))
                    .andExpect(status().isForbidden());
        }

        @Test
        @DisplayName("PROPOSER can access evaluate -> reaches controller (mocked service)")
        void proposerCanEvaluate() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "PROPOSER");
            when(treasuryControllerService.evaluateTreasury(anyString(), any(), any()))
                    .thenReturn(TreasuryControllerService.TreasuryEvaluationResponse.builder()
                            .requestId("eval-123").build());
            mockMvc.perform(post(EVALUATE_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt)
                            .header("X-Request-ID", "eval-123"))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("REQUESTER can access evaluate -> reaches controller (mocked service)")
        void requesterCanEvaluate() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "REQUESTER");
            when(treasuryControllerService.evaluateTreasury(anyString(), any(), any()))
                    .thenReturn(TreasuryControllerService.TreasuryEvaluationResponse.builder()
                            .requestId("eval-123").build());
            mockMvc.perform(post(EVALUATE_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt)
                            .header("X-Request-ID", "eval-123"))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("Unknown role gets no authority -> 403 on protected endpoints")
        void unknownRoleGets403() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "SUPERADMIN");
            mockMvc.perform(get(ACCOUNTS_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isForbidden());
        }
    }

    // =========================================================================
    // NESTED: TENANT ISOLATION - cross-tenant access denial
    // =========================================================================
    @Nested
    @DisplayName("Tenant Isolation - cross-tenant resource access")
    class TenantIsolationTests {

        @Test
        @DisplayName("Cross-tenant account read -> 404 (AccountService scoped)")
        void crossTenantAccountReadReturns404() throws Exception {
            // Token from tenant-a; AccountService.getAllAccounts() is scoped
            // by TenantResolver to tenant-a. Service mock returns tenant-a
            // accounts only (simulating that a tenant-b account is not found
            // in tenant-a scope). A tenant-b account ID lookup must 404.
            String jwt = TestJwtFactory.validJwt("tenant-a", "OPERATOR");
            when(accountService.getAccountById("ACC_TENANT_B"))
                    .thenThrow(new com.airwallex.finguard.exception.FinGuardException(
                            "Account not found: ACC_TENANT_B", "ACCOUNT_NOT_FOUND",
                            org.springframework.http.HttpStatus.NOT_FOUND));
            mockMvc.perform(get(ACCOUNTS_ENDPOINT + "/ACC_TENANT_B")
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isNotFound());
        }

        @Test
        @DisplayName("Cross-tenant financial execution -> 404 (account not in tenant)")
        void crossTenantFxExecutionFails() throws Exception {
            // Token from tenant-a requesting conversion on tenant-b account:
            // the controller resolves the source account via tenant-scoped
            // AccountService, which throws ACCOUNT_NOT_FOUND -> 404.
            String jwt = TestJwtFactory.validJwt("tenant-a", "OPERATOR");
            when(accountService.getAccountById("ACC_TENANT_B"))
                    .thenThrow(new com.airwallex.finguard.exception.FinGuardException(
                            "Account not found: ACC_TENANT_B", "ACCOUNT_NOT_FOUND",
                            org.springframework.http.HttpStatus.NOT_FOUND));
            mockMvc.perform(post(FX_CONVERT_ENDPOINT)
                            .header("Authorization", "Bearer " + jwt)
                            .param("sourceAccountId", "ACC_TENANT_B")
                            .param("targetCurrency", "EUR")
                            .param("amount", "100")
                            .param("authorizationId", "auth-123"))
                    .andExpect(status().isNotFound());
        }
    }

    // =========================================================================
    // NESTED: ADMINISTRATIVE ENDPOINTS & DEFAULT DENY
    // =========================================================================
    @Nested
    @DisplayName("Administrative endpoints and default deny")
    class AdminAndDefaultDenyTests {

        @Test
        @DisplayName("Health endpoint stays public (monitoring contract)")
        void healthEndpointIsPublic() throws Exception {
            mockMvc.perform(get(HEALTH_ENDPOINT))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("Unknown endpoint without auth -> 401 (default deny)")
        void unknownEndpointReturns401WithoutAuth() throws Exception {
            mockMvc.perform(get("/api/v1/treasury/nonexistent"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Unknown endpoint with valid auth -> 404 (route not found)")
        void unknownEndpointReturns404WithAuth() throws Exception {
            String jwt = TestJwtFactory.validJwt("tenant-a", "OPERATOR");
            mockMvc.perform(get("/api/v1/treasury/nonexistent")
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isNotFound());
        }

        @Test
        @DisplayName("Actuator health permite acceso sin autenticación (permiso)")
        void actuatorHealthPermitsUnauthenticatedAccess() throws Exception {
            // @WebMvcTest no carga el endpoint /actuator/health (no hay
            // HealthContributor en el slice). Si Spring Security lo bloqueara
            // con deny-by-default, el resultado sería 401 ANTES del routing.
            // Un 404 demuestra que SecurityFilterChain dejó pasar la petición
            // (permitAll) y que el 404 proviene del routing, no de la seguridad.
            mockMvc.perform(get("/actuator/health"))
                    .andExpect(status().isNotFound());
        }
    }
}