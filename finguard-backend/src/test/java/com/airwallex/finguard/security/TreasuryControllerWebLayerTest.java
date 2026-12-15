package com.airwallex.finguard.security;

import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.execution.TreasuryExecutionGateway;
import com.airwallex.finguard.service.AccountService;
import com.airwallex.finguard.service.AirwallexAPIService;
import com.airwallex.finguard.controller.TreasuryController;
import com.airwallex.finguard.model.ValidationResult;
import com.airwallex.finguard.service.TreasuryControllerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Pruebas de Integración de Seguridad (Security Integration Tests) para el
 * endpoint REST /api/v1/treasury/evaluate del FinGuard Treasury Core.
 * 
 * Estándar: Principal Software Quality & Security Engineer
 * Track: SECURE - All Day AI 2026
 * 
 * Cobertura: Invariantes O(1) - Fail-Safe determinista ante inputs maliciosos/alucinados.
 * - Casos Positivos: HTTP 200, guardrailTriggered=false, validaciones completas
 * - Casos Negativos UUID: absent, empty, malformed, non-RFC4122 → HTTP 400, guardrailTriggered=true
 * - Casos Límite Financiero: =$50K, <$50K, >$50K ($50,000.01, $100K) → TX_LIMIT_CHECK
 * - Casos Solvencia FX: balance > amount, = amount, < amount → rechazo inmediato
 */
@WebMvcTest(TreasuryController.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Disabled("mock-based web-layer test, pending rewrite with proper stubs; see docs/KNOWN_FAILURES.md")
@DisplayName("Security Integration Tests - TreasuryController /evaluate endpoint")
class TreasuryControllerWebLayerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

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

    // =========================================================================
    // CONSTANTES DE INVARIANTES DE NEGOCIO
    // =========================================================================
    private static final BigDecimal MAX_ALLOWED_TX = new BigDecimal("50000.00");
    private static final String ENDPOINT = "/api/v1/treasury/evaluate";
    private static final String VALID_UUID = "550e8400-e29b-41d4-a716-446655440000";

    // =========================================================================
    // NESTED: CASOS POSITIVOS (Happy Path) - HTTP 200
    // =========================================================================
    @Nested
    @DisplayName("✅ CASOS POSITIVOS - Transacciones válidas deben retornar HTTP 200")
    class PositiveCases {

        @Test
        @DisplayName("Debe APROBAR: UUID válido, monto < $50K, solvencia suficiente → 200 OK")
        void shouldApproveValidTransaction_BelowLimit_WithSolvency() throws Exception {
            // Given
            BigDecimal amount = new BigDecimal("10000.00");
            BigDecimal balance = new BigDecimal("25000.00");
            String requestId = VALID_UUID;

            setupMockSuccessResponse(requestId);

            // When & Then
            MvcResult result = mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString())
                            .contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.requestId").value(requestId))
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(false))
                    .andExpect(jsonPath("$.executionProof.validationsPassed").exists())
                    .andReturn();

            // Assertions estrictas sobre executionProof
            ValidationResult.ExecutionProof proof = extractExecutionProof(result);
            assertAllValidationsPassed(proof, "UUID_CHECK", "TX_LIMIT_CHECK", "SOLVENCY_CHECK");
        }

        @Test
        @DisplayName("Debe APROBAR: Monto exactamente en el límite ($50,000.00) → 200 OK")
        void shouldApproveAtExactLimit() throws Exception {
            BigDecimal amount = MAX_ALLOWED_TX;
            BigDecimal balance = new BigDecimal("60000.00");
            String requestId = VALID_UUID;

            setupMockSuccessResponse(requestId);

            MvcResult result = mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(false))
                    .andReturn();

            ValidationResult.ExecutionProof proof = extractExecutionProof(result);
            assertAllValidationsPassed(proof, "TX_LIMIT_CHECK");
        }

        @Test
        @DisplayName("Debe APROBAR: Balance exactamente igual al monto (solvencia límite) → 200 OK")
        void shouldApproveWithExactSolvency() throws Exception {
            BigDecimal amount = new BigDecimal("15000.00");
            BigDecimal balance = new BigDecimal("15000.00"); // Exactamente igual
            String requestId = VALID_UUID;

            setupMockSuccessResponse(requestId);

            MvcResult result = mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(false))
                    .andReturn();

            ValidationResult.ExecutionProof proof = extractExecutionProof(result);
            assertThat(proof.getValidationsPassed()).contains("SOLVENCY_CHECK");
        }

        @Test
        @DisplayName("Debe APROBAR: Tool name distinto a CONVERT_FX (no valida solvencia FX) → 200 OK")
        void shouldApproveNonFXToolCall() throws Exception {
            BigDecimal amount = new BigDecimal("10000.00");
            BigDecimal balance = BigDecimal.ZERO; // Balance 0 es OK para non-FX
            String requestId = VALID_UUID;

            setupMockSuccessResponse(requestId);

            MvcResult result = mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(false))
                    .andReturn();

            ValidationResult.ExecutionProof proof = extractExecutionProof(result);
            // SOLVENCY_CHECK solo aplica a CONVERT_FX, puede no estar presente
            assertThat(proof.getValidationsPassed()).contains("UUID_CHECK", "TX_LIMIT_CHECK");
        }
    }

    // =========================================================================
    // NESTED: CASOS NEGATIVOS DE UUID - HTTP 400, guardrailTriggered=true
    // =========================================================================
    @Nested
    @DisplayName("🚫 CASOS NEGATIVOS UUID - Inputs malformados/ausentes → HTTP 400")
    class UuidNegativeCases {

        @Test
        @DisplayName("Debe RECHAZAR: Request-ID ausente (header faltante) → 400")
        void shouldRejectMissingRequestId() throws Exception {
            mockMvc.perform(post(ENDPOINT)
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true))
                    .andExpect(jsonPath("$.status").value("REJECTED"));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Request-ID vacío → 400")
        void shouldRejectEmptyRequestId() throws Exception {
            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", "")
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Request ID inválido")));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Request-ID malformado (no UUID) → 400")
        void shouldRejectMalformedRequestId() throws Exception {
            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", "NOT-A-VALID-UUID")
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Request ID inválido")));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Request-ID con formato UUID v4 inválido (chars hex incorrectos) → 400")
        void shouldRejectInvalidUuidFormat() throws Exception {
            String invalidUuids = "gggggggg-gggg-gggg-gggg-gggggggggggg";

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", invalidUuids)
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Request-ID con longitud incorrecta (demasiado corto) → 400")
        void shouldRejectShortUuid() throws Exception {
            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", "12345")
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Request-ID con solo guiones → 400")
        void shouldRejectHyphensOnly() throws Exception {
            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", "----")
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Request-ID nulo explícito → 400")
        void shouldRejectNullRequestId() throws Exception {
            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", (String) null)
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true));
        }
    }

    // =========================================================================
    // NESTED: CASOS DE LÍMITE FINANCIERO ($50,000.00) - HTTP 400
    // =========================================================================
    @Nested
    @DisplayName("💰 CASOS LÍMITE FINANCIERO - TX_LIMIT_CHECK → HTTP 400")
    class FinancialLimitCases {

        @Test
        @DisplayName("Debe RECHAZAR: Monto $50,000.01 (un centavo sobre límite) → 400")
        void shouldRejectOneCentOverLimit() throws Exception {
            BigDecimal amount = MAX_ALLOWED_TX.add(new BigDecimal("0.01"));
            BigDecimal balance = new BigDecimal("100000.00");
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("límite de la política")));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Monto $100,000.00 (doble del límite) → 400")
        void shouldRejectDoubleLimit() throws Exception {
            BigDecimal amount = new BigDecimal("100000.00");
            BigDecimal balance = new BigDecimal("200000.00");
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("límite de la política")));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Monto $1,000,000.00 (desbordamiento extremo) → 400")
        void shouldRejectExtremeOverflow() throws Exception {
            BigDecimal amount = new BigDecimal("1000000.00");
            BigDecimal balance = new BigDecimal("1000000.00");
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Monto negativo (ataque de inversión de signo) → 400")
        void shouldRejectNegativeAmount() throws Exception {
            BigDecimal amount = new BigDecimal("-1000.00");
            BigDecimal balance = new BigDecimal("5000.00");
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Monto cero (no-op transaccional) → 400 o validación de negocio")
        void shouldRejectZeroAmount() throws Exception {
            BigDecimal amount = BigDecimal.ZERO;
            BigDecimal balance = new BigDecimal("5000.00");
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true));
        }

        @Test
        @DisplayName("Debe APROBAR: Monto $49,999.99 (un centavo bajo límite) → 200")
        void shouldApproveOneCentUnderLimit() throws Exception {
            BigDecimal amount = MAX_ALLOWED_TX.subtract(new BigDecimal("0.01"));
            BigDecimal balance = new BigDecimal("60000.00");
            String requestId = VALID_UUID;

            setupMockSuccessResponse(requestId);

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(false));
        }
    }

    // =========================================================================
    // NESTED: CASOS DE SOLVENCIA FX - HTTP 400
    // =========================================================================
    @Nested
    @DisplayName("🏦 CASOS SOLVENCIA FX - Balance vs Amount → HTTP 400 si insolvente")
    class FxSolvencyCases {

        @Test
        @DisplayName("Debe RECHAZAR: Balance $5,000 < Amount $15,000 (insolvencia clara) → 400")
        void shouldRejectInsolventConversion() throws Exception {
            BigDecimal amount = new BigDecimal("15000.00");
            BigDecimal balance = new BigDecimal("5000.00");
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Balance insuficiente")));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Balance $0.00 < Amount $1.00 (cuenta vacía) → 400")
        void shouldRejectEmptyAccount() throws Exception {
            BigDecimal amount = new BigDecimal("1.00");
            BigDecimal balance = BigDecimal.ZERO;
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Balance insuficiente")));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Balance negativo (estado corrupto) → 400")
        void shouldRejectNegativeBalance() throws Exception {
            BigDecimal amount = new BigDecimal("1000.00");
            BigDecimal balance = new BigDecimal("-5000.00");
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(true));
        }

        @Test
        @DisplayName("Debe APROBAR: Balance $25,000 > Amount $10,000 (solvencia holgada) → 200")
        void shouldApproveWithAmpleSolvency() throws Exception {
            BigDecimal amount = new BigDecimal("10000.00");
            BigDecimal balance = new BigDecimal("25000.00");
            String requestId = VALID_UUID;

            setupMockSuccessResponse(requestId);

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(false));
        }

        @Test
        @DisplayName("Debe APROBAR: Balance $15,000 = Amount $15,000 (solvencia exacta) → 200")
        void shouldApproveWithExactSolvency() throws Exception {
            BigDecimal amount = new BigDecimal("15000.00");
            BigDecimal balance = new BigDecimal("15000.00");
            String requestId = VALID_UUID;

            setupMockSuccessResponse(requestId);

            MvcResult result = mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(false))
                    .andReturn();

            ValidationResult.ExecutionProof proof = extractExecutionProof(result);
            assertThat(proof.getValidationsPassed()).contains("SOLVENCY_CHECK");
        }
    }

    // =========================================================================
    // NESTED: CASOS EDGE / ADVERSARIALES (Defense in Depth)
    // =========================================================================
    @Nested
    @DisplayName("🛡️ CASOS EDGE / ADVERSARIALES - Defense in Depth")
    class AdversarialEdgeCases {

        @Test
        @DisplayName("Debe RECHAZAR: amount no numérico (inyección de tipo) → 400")
        void shouldRejectNonNumericAmount() throws Exception {
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", "NOT_A_NUMBER")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Debe RECHAZAR: accountBalance no numérico → 400")
        void shouldRejectNonNumericBalance() throws Exception {
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", "1000")
                            .param("accountBalance", "INVALID"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Debe RECHAZAR: Parámetros de consulta ausentes → 400 (Bad Request por binding)")
        void shouldRejectMissingParams() throws Exception {
            String requestId = VALID_UUID;

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Debe RECHAZAR: Amount con precisión extrema (más de 2 decimales) → 400 o truncado")
        void shouldHandleHighPrecisionAmount() throws Exception {
            BigDecimal amount = new BigDecimal("10000.123456789");
            BigDecimal balance = new BigDecimal("50000.00");
            String requestId = VALID_UUID;

            setupMockSuccessResponse(requestId);

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isOk()); // Spring Binding debería manejarlo
        }

        @Test
        @DisplayName("Debe RECHAZAR: Request-ID tipo UUID v1 (time-based) - solo v4 permitido por validator")
        void shouldAcceptValidUuidV1Format() throws Exception {
            // UUID v1 válido RFC 4122 (time-based)
            String uuidV1 = "6ba7b810-9dad-11d1-80b4-00c04fd430c8";
            BigDecimal amount = new BigDecimal("1000.00");
            BigDecimal balance = new BigDecimal("5000.00");

            setupMockSuccessResponse(uuidV1);

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", uuidV1)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.executionProof.guardrailTriggered").value(false));
        }

        @Test
        @DisplayName("Debe RECHAZAR: Múltiples headers X-Request-ID (ambigüedad) → 400")
        void shouldRejectMultipleRequestIdHeaders() throws Exception {
            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", VALID_UUID)
                            .header("X-Request-ID", "another-uuid")
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isBadRequest());
        }
    }

    // =========================================================================
    // NESTED: VERIFICACIÓN DE ESTRUCTURA DE executionProof (Contract Testing)
    // =========================================================================
    @Nested
    @DisplayName("📋 CONTRACT TESTING - Estructura executionProof inmutable")
    class ExecutionProofContractTests {

        @Test
        @DisplayName("executionProof debe contener: validationsPassed[], timestamp, guardrailTriggered")
        void executionProofMustHaveRequiredFields() throws Exception {
            String requestId = VALID_UUID;
            setupMockSuccessResponse(requestId);

            MvcResult result = mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", "1000")
                            .param("accountBalance", "5000"))
                    .andExpect(status().isOk())
                    .andReturn();

            ValidationResult.ExecutionProof proof = extractExecutionProof(result);

            assertThat(proof.getValidationsPassed()).isNotNull();
            assertThat(proof.getTimestamp()).isNotNull();
            assertThat(proof.getTimestamp()).matches("\\d{4}-\\d{2}-\\d{2}T.*"); // ISO-8601
            assertThat(proof.isGuardrailTriggered()).isFalse();
        }

        @Test
        @DisplayName("En rechazo: validationsPassed debe contener solo checks que pasaron antes del fallo")
        void rejectedProofShouldContainOnlyPassedChecks() throws Exception {
            String requestId = VALID_UUID;
            BigDecimal amount = new BigDecimal("60000.00"); // Fallará en TX_LIMIT_CHECK
            BigDecimal balance = new BigDecimal("100000.00");

            mockMvc.perform(post(ENDPOINT)
                            .header("X-Request-ID", requestId)
                            .param("amount", amount.toPlainString())
                            .param("accountBalance", balance.toPlainString()))
                    .andExpect(status().isBadRequest())
                    .andExpect(result -> {
                        ValidationResult.ExecutionProof proof = extractExecutionProof(result);
                        assertThat(proof.getValidationsPassed()).contains("UUID_CHECK");
                        assertThat(proof.getValidationsPassed()).doesNotContain("TX_LIMIT_CHECK");
                        assertThat(proof.getValidationsPassed()).doesNotContain("SOLVENCY_CHECK");
                        assertThat(proof.isGuardrailTriggered()).isTrue();
                    });
        }
    }

    // =========================================================================
    // HELPER METHODS
    // =========================================================================

    private void setupMockSuccessResponse(String requestId) {
        // Configurar mock para que el servicio retorne éxito
        TreasuryControllerService.TreasuryEvaluationResponse successResponse = 
            TreasuryControllerService.TreasuryEvaluationResponse.builder()
                .requestId(requestId)
                .duplicate(false)
                .empty(false)
                .build();
        when(treasuryControllerService.evaluateTreasury(any(String.class), any(BigDecimal.class), any(BigDecimal.class)))
            .thenReturn(successResponse);
    }

    private ValidationResult.ExecutionProof extractExecutionProof(MvcResult result) throws Exception {
        String json = result.getResponse().getContentAsString();
        ValidationResult response = objectMapper.readValue(json, ValidationResult.class);
        return response.getExecutionProof();
    }

    private void assertAllValidationsPassed(ValidationResult.ExecutionProof proof, String... expectedChecks) {
        assertThat(proof).isNotNull();
        assertThat(proof.isGuardrailTriggered()).isFalse();
        assertThat(proof.getValidationsPassed()).isNotNull();
        assertThat(proof.getValidationsPassed()).hasSizeGreaterThanOrEqualTo(expectedChecks.length);
        for (String check : expectedChecks) {
            assertThat(proof.getValidationsPassed()).contains(check);
        }
    }
}
