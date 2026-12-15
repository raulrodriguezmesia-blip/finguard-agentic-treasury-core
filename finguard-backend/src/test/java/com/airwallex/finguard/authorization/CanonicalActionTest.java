package com.airwallex.finguard.authorization;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class CanonicalActionTest {

    @Test
    void sameAmountDifferentScaleProducesSameHash() {
        CanonicalAction a = new CanonicalAction("CONVERT_FX", "src", "tgt",
                new BigDecimal("100.0"), "USD", "EUR");
        CanonicalAction b = new CanonicalAction("CONVERT_FX", "src", "tgt",
                new BigDecimal("100.00"), "USD", "EUR");
        assertEquals(a.getActionHash(), b.getActionHash());
    }

    @Test
    void separatorInjectionProducesDifferentHashes() {
        CanonicalAction a = new CanonicalAction("X", "A|B", "C", new BigDecimal("1"), "USD", null);
        CanonicalAction b = new CanonicalAction("X", "A", "B|C", new BigDecimal("1"), "USD", null);
        assertNotEquals(a.getActionHash(), b.getActionHash());
    }

    @Test
    void differentFieldChangesHash() {
        CanonicalAction a = new CanonicalAction("CONVERT_FX", "src", "tgt",
                new BigDecimal("100"), "USD", "EUR");
        CanonicalAction b = new CanonicalAction("CONVERT_FX", "src", "tgt",
                new BigDecimal("200"), "USD", "EUR");
        assertNotEquals(a.getActionHash(), b.getActionHash());
    }

    @Test
    void nullCurrencyThrowsClearException() {
        assertThrows(NullPointerException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100"), null, "EUR"));
    }

    @Test
    void amountWithMoreThan2DecimalsThrows() {
        assertThrows(ArithmeticException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100.123"), "USD", "EUR"));
    }
}