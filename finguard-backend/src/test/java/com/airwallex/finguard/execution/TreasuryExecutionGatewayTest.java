package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AuthorizationDecision;
import com.airwallex.finguard.authorization.AuthorizationProof;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.authorization.InvalidCanonicalActionException;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.times;

/**
 * Tests de unidad del gateway de ejecución (sin Spring, sin base de datos).
 * Tramo B (llamar al proveedor) está simulado; el foco es que Tramo A y Tramo C
 * acoplen correctamente al repositorio de estado de ejecución.
 */
class TreasuryExecutionGatewayTest {

    private final AuthorizationService authorizationService = mock(AuthorizationService.class);
    private final ExecutionStateRepository executionStateRepository = mock(ExecutionStateRepository.class);
    private final AccountRepository accountRepository = mock(AccountRepository.class);

    // Gateway para validaciones y flujo completo: ejecución HABILITADA explícitamente
    // (el comportamiento fail-closed por defecto se verifica en el disabledGateway).
    private final TreasuryExecutionGateway gateway =
        new TreasuryExecutionGateway(authorizationService, executionStateRepository, accountRepository, true);

    // Gateway deshabilitado por defecto (fail-closed): se usa para verificar
    // que la ejecución queda bloqueada sin efectos.
    private final TreasuryExecutionGateway disabledGateway =
        new TreasuryExecutionGateway(authorizationService, executionStateRepository, accountRepository, false);

    // =========================================================================
    // (a) Moneda nula -> DENY, sin llamadas al proveedor ni al servicio de autorización
    // =========================================================================
    @Test
    void nullCurrencyReturnsDenyWithZeroCalls() {
        AuthorizationProof denyProof = mock(AuthorizationProof.class);
        when(denyProof.getDecision()).thenReturn(AuthorizationDecision.DENY);

        TreasuryExecutionGateway.ExecutionResult result = gateway.executeFxConversion(
            "550e8400-e29b-41d4-a716-446655440000", "acc-1", null, new BigDecimal("100")
        );

        assertFalse(result.success());
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.DENIED, result.outcome());
        assertNotNull(result.errorMessage());
        verifyNoInteractions(authorizationService);
        verifyNoInteractions(accountRepository);
    }

    // =========================================================================
    // (b) Importe negativo -> DENY, sin llamadas al proveedor ni al servicio de autorización
    // =========================================================================
    @Test
    void negativeAmountReturnsDenyWithZeroCalls() {
        TreasuryExecutionGateway.ExecutionResult result = gateway.executeFxConversion(
            "550e8400-e29b-41d4-a716-446655440000", "acc-1", "EUR", new BigDecimal("-100")
        );

        assertFalse(result.success());
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.DENIED, result.outcome());
        verifyNoInteractions(authorizationService);
        verifyNoInteractions(accountRepository);
    }

    @Test
    void zeroAmountReturnsDenyWithZeroCalls() {
        TreasuryExecutionGateway.ExecutionResult result = gateway.executeFxConversion(
            "550e8400-e29b-41d4-a716-446655440000", "acc-1", "EUR", BigDecimal.ZERO
        );

        assertFalse(result.success());
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.DENIED, result.outcome());
        verifyNoInteractions(authorizationService);
        verifyNoInteractions(accountRepository);
    }

    @Test
    void excessDecimalsReturnsDenyWithZeroCalls() {
        TreasuryExecutionGateway.ExecutionResult result = gateway.executeFxConversion(
            "550e8400-e29b-41d4-a716-446655440000", "acc-1", "EUR", new BigDecimal("100.123")
        );

        assertFalse(result.success());
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.DENIED, result.outcome());
        // El excess-decimals check ocurre dentro de CanonicalAction, que necesita
        // sourceCurrency del accountRepository, por tanto este repositorio se toca.
        verifyNoInteractions(authorizationService);
        verify(accountRepository, times(1)).findByAccountId("acc-1");
    }

    // =========================================================================
    // (c) Moneda desconocida -> DENY, sin llamadas al proveedor ni al servicio de autorización
    // =========================================================================
    @Test
    void unknownCurrencyReturnsDenyWithZeroCalls() {
        TreasuryExecutionGateway.ExecutionResult result = gateway.executeFxConversion(
            "550e8400-e29b-41d4-a716-446655440000", "acc-1", "ZZZ", new BigDecimal("100")
        );

        assertFalse(result.success());
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.DENIED, result.outcome());
        verifyNoInteractions(authorizationService);
        verifyNoInteractions(accountRepository);
    }

    // =========================================================================
    // (e) R1: Gateway deshabilitado (fail-closed) -> DISABLED, sin efectos
    // =========================================================================
    @Test
    void disabledGatewayReturnsDisabledWithZeroInteractions() {
        TreasuryExecutionGateway.ExecutionResult result = disabledGateway.executeFxConversion(
            "550e8400-e29b-41d4-a716-446655440000", "acc-1", "EUR", new BigDecimal("100")
        );

        assertFalse(result.success(), "Disabled execution must not succeed");
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.DISABLED, result.outcome(),
            "Disabled execution must return DISABLED (HTTP 503), never CONFIRMED");
        assertNull(result.providerReference(), "Disabled execution must not return provider reference");
        assertNotNull(result.errorMessage(), "Disabled execution must include an explanatory error");

        // Fail-closed: no se verificó autorización, no se tocó el repositorio de cuentas,
        // no se creó estado de ejecución, no se llamó al proveedor.
        verifyNoInteractions(authorizationService);
        verifyNoInteractions(accountRepository);
        verifyNoInteractions(executionStateRepository);
    }

    // =========================================================================
    // (f) R1: callProvider deshabilitado -> DISABLED, nunca CONFIRMED
    // =========================================================================
    @Test
    void disabledCallProviderNeverReturnsConfirmed() {
        TreasuryExecutionGateway.ExecutionResult result = disabledGateway.callProvider(
            "550e8400-e29b-41d4-a716-446655440000", BigDecimal.valueOf(100), "USD", "EUR"
        );

        assertFalse(result.success(), "Disabled callProvider must not succeed");
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.DISABLED, result.outcome(),
            "Disabled callProvider must return DISABLED, never CONFIRMED");
        assertNull(result.providerReference(), "Disabled callProvider must not return provider reference");
    }

    // =========================================================================
    // (d) Moneda válida y importe válido -> Tramo A se ejecuta, estado pasa de EXECUTING a CONFIRMED
    // Tramo B está simulado (callProvider siempre devuelve éxito)
    // =========================================================================
    @Test
    void validInputProceedsThroughTramoAAndC_TramoB_Simulated() {
        // El gateway `gateway` ya está habilitado (ver campo de clase).
        AuthorizationProof allowProof = mock(AuthorizationProof.class);
        when(allowProof.getDecision()).thenReturn(AuthorizationDecision.ALLOW);
        when(authorizationService.verify(any(String.class), any(CanonicalAction.class))).thenReturn(allowProof);
        when(accountRepository.findByAccountId("acc-1")).thenReturn(
            java.util.Optional.of(new Account("acc-1", "USD", new BigDecimal("10000"), "US Dollar")));

        // Captura el estado persistido en Tramo A para que Tramo C lo pueda leer
        final ExecutionState[] captured = new ExecutionState[1];
        when(executionStateRepository.save(any(ExecutionState.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });
        when(executionStateRepository.findByAuthorizationId(any(UUID.class))).thenAnswer(inv -> {
            return Optional.ofNullable(captured[0]);
        });

        TreasuryExecutionGateway.ExecutionResult result = gateway.executeFxConversion(
            "550e8400-e29b-41d4-a716-446655440000", "acc-1", "EUR", new BigDecimal("100")
        );

        verify(authorizationService, times(1)).verify(any(String.class), any(CanonicalAction.class));

        // Tramo A persistió un estado EXECUTING; Tramo C lo cerró a CONFIRMED
        assertNotNull(captured[0], "Tramo A debe persistir un estado de ejecución");
        assertEquals(ExecutionState.Status.CONFIRMED, captured[0].getStatus(),
            "Tramo C debe cerrar el estado a CONFIRMED cuando Tramo B tiene éxito (simulado)");

        assertTrue(result.success());
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.CONFIRMED, result.outcome());
    }
}