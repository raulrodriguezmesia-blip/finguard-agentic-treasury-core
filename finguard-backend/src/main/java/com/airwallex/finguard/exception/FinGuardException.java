package com.airwallex.finguard.exception;

import java.math.BigDecimal;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class FinGuardException extends RuntimeException {
    private final String errorCode;
    private final HttpStatus httpStatus;

    public FinGuardException(String message, String errorCode, HttpStatus httpStatus) {
        super(message);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
    }

    public String getErrorCode() { return errorCode; }
    public HttpStatus getHttpStatus() { return httpStatus; }

    public static FinGuardException accountNotFound(String accountId) {
        return new FinGuardException("Account not found: " + accountId, "ACCOUNT_NOT_FOUND", HttpStatus.NOT_FOUND);
    }

    public static FinGuardException insufficientFunds(String currency, BigDecimal available, BigDecimal required) {
        return new FinGuardException(
            String.format("Insufficient funds for %s. Available: %s, Required: %s", currency, available, required),
            "INSUFFICIENT_FUNDS",
            HttpStatus.BAD_REQUEST
        );
    }

    public static FinGuardException accountFrozen(String accountId) {
        return new FinGuardException("Account is frozen: " + accountId, "ACCOUNT_FROZEN", HttpStatus.FORBIDDEN);
    }

    public static FinGuardException duplicateTransaction(String transactionId) {
        return new FinGuardException("Duplicate transaction detected: " + transactionId, "DUPLICATE_TRANSACTION", HttpStatus.CONFLICT);
    }

    public static FinGuardException airwallexApiError(String message) {
        return new FinGuardException("Airwallex API error: " + message, "AIRWALLEX_API_ERROR", HttpStatus.BAD_GATEWAY);
    }
}