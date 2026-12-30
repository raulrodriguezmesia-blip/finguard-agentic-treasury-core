package com.airwallex.finguard.authorization;

public class InvalidCanonicalActionException extends RuntimeException {
    private final String reasonCode;

    public InvalidCanonicalActionException(String reasonCode, String message) {
        super(message);
        this.reasonCode = reasonCode;
    }

    public String getReasonCode() {
        return reasonCode;
    }
}