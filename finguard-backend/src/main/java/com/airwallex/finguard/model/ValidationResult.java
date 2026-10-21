package com.airwallex.finguard.model;

import java.time.Instant;
import java.util.List;

public class ValidationResult {
    private String status;
    private String message;
    private ExecutionProof executionProof;

    public ValidationResult() {}

    public ValidationResult(String status, String message, ExecutionProof executionProof) {
        this.status = status;
        this.message = message;
        this.executionProof = executionProof;
    }

    public static ValidationResult approved(List<String> passedChecks) {
        ExecutionProof proof = new ExecutionProof(passedChecks, Instant.now().toString(), false);
        return new ValidationResult("APPROVED", "Transacción verificada por la capa determinista.", proof);
    }

    public static ValidationResult rejected(String reason, List<String> passedChecks) {
        ExecutionProof proof = new ExecutionProof(passedChecks, Instant.now().toString(), true);
        return new ValidationResult("REJECTED", reason, proof);
    }

    public static class ExecutionProof {
        private List<String> validationsPassed;
        private String timestamp;
        private boolean guardrailTriggered;

        public ExecutionProof(List<String> validationsPassed, String timestamp, boolean guardrailTriggered) {
            this.validationsPassed = validationsPassed;
            this.timestamp = timestamp;
            this.guardrailTriggered = guardrailTriggered;
        }

        public List<String> getValidationsPassed() { return validationsPassed; }
        public void setValidationsPassed(List<String> validationsPassed) { this.validationsPassed = validationsPassed; }
        public String getTimestamp() { return timestamp; }
        public void setTimestamp(String timestamp) { this.timestamp = timestamp; }
        public boolean isGuardrailTriggered() { return guardrailTriggered; }
        public void setGuardrailTriggered(boolean guardrailTriggered) { this.guardrailTriggered = guardrailTriggered; }
    }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public ExecutionProof getExecutionProof() { return executionProof; }
    public void setExecutionProof(ExecutionProof executionProof) { this.executionProof = executionProof; }
}