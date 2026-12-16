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
        CanonicalAction a = new CanonicalAction("X", "A|B", "C", new BigDecimal("1"), "USD", "EUR");
        CanonicalAction b = new CanonicalAction("X", "A", "B|C", new BigDecimal("1"), "USD", "EUR");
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
    void nullCurrencyThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100"), null, "EUR"));
        assertEquals("CURRENCY_NULL", ex.getReasonCode());
    }

    @Test
    void blankCurrencyThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100"), "  ", "EUR"));
        assertEquals("CURRENCY_NULL", ex.getReasonCode());
    }

    @Test
    void nullAmountThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        null, "USD", "EUR"));
        assertEquals("AMOUNT_NULL", ex.getReasonCode());
    }

    @Test
    void zeroAmountThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        BigDecimal.ZERO, "USD", "EUR"));
        assertEquals("AMOUNT_INVALID", ex.getReasonCode());
    }

    @Test
    void negativeAmountThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("-1"), "USD", "EUR"));
        assertEquals("AMOUNT_INVALID", ex.getReasonCode());
    }

    @Test
    void unknownCurrencyThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100"), "ZZZ", "EUR"));
        assertEquals("CURRENCY_UNKNOWN", ex.getReasonCode());
    }

    @Test
    void excessDecimalsUsdThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100.123"), "USD", "EUR"));
        assertEquals("AMOUNT_SCALE_EXCEEDED", ex.getReasonCode());
    }

    @Test
    void jpyZeroDecimalsValid() {
        CanonicalAction a = new CanonicalAction("CONVERT_FX", "src", "tgt",
                new BigDecimal("100"), "JPY", "EUR");
        assertNotNull(a.getActionHash());
    }

    @Test
    void jpyWithDecimalsThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100.5"), "JPY", "EUR"));
        assertEquals("AMOUNT_SCALE_EXCEEDED", ex.getReasonCode());
    }

    @Test
    void kwdThreeDecimalsValid() {
        CanonicalAction a = new CanonicalAction("CONVERT_FX", "src", "tgt",
                new BigDecimal("1.234"), "KWD", "EUR");
        assertNotNull(a.getActionHash());
    }

    @Test
    void nullSourceAccountIdThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", null, "tgt",
                        new BigDecimal("100"), "USD", "EUR"));
        assertEquals("ACCOUNT_NULL", ex.getReasonCode());
    }

    @Test
    void blankSourceAccountIdThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "  ", "tgt",
                        new BigDecimal("100"), "USD", "EUR"));
        assertEquals("ACCOUNT_NULL", ex.getReasonCode());
    }

    @Test
    void nullTargetCurrencyThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100"), "USD", null));
        assertEquals("TARGET_CURRENCY_NULL", ex.getReasonCode());
    }

    @Test
    void unknownTargetCurrencyThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100"), "USD", "ZZZ"));
        assertEquals("TARGET_CURRENCY_UNKNOWN", ex.getReasonCode());
    }

    @Test
    void sameCurrencyThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("100"), "USD", "USD"));
        assertEquals("SAME_CURRENCY", ex.getReasonCode());
    }

    @Test
    void amountExceedsSanityCapThrowsTyped() {
        InvalidCanonicalActionException ex = assertThrows(InvalidCanonicalActionException.class, () ->
                new CanonicalAction("CONVERT_FX", "src", "tgt",
                        new BigDecimal("2000000000001.00"), "USD", "EUR"));
        assertEquals("AMOUNT_EXCEEDS_SANITY_CAP", ex.getReasonCode());
    }
}