package com.airwallex.finguard.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "transactions", uniqueConstraints = @UniqueConstraint(columnNames = "transaction_id"))
public class Transaction {

    public enum TransactionType {
        TRANSFER_IN, TRANSFER_OUT, FX_CONVERSION, FEE, DEPOSIT, WITHDRAWAL
    }

    public enum Status {
        PENDING, PROCESSING, COMPLETED, FAILED, ROLLBACK
    }

    public enum Direction {
        INCOMING, OUTGOING
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", unique = true, nullable = false, length = 100)
    @NotBlank(message = "Transaction ID cannot be blank")
    private String transactionId;

    @Column(name = "airwallex_reference_id", length = 100)
    private String airwallexReferenceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @NotNull(message = "Transaction type is required")
    private TransactionType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @NotNull(message = "Status is required")
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private Direction direction;

    @Column(precision = 19, scale = 2, nullable = false)
    @DecimalMin(value = "0", message = "Amount cannot be negative")
    private BigDecimal amount;

    @Column(length = 3, nullable = false)
    @NotBlank(message = "Currency is required")
    private String currency;

    @Column(name = "source_account_id")
    private String sourceAccountId;

    @Column(name = "destination_account_id")
    private String destinationAccountId;

    @Column(name = "purpose_code", length = 20)
    private String purposeCode;

    @Column(name = "description", length = 500)
    private String description;

    @Column(name = "airwallex_response", columnDefinition = "TEXT")
    private String airwallexResponse;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    public Transaction() {
        this.status = Status.PENDING;
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public Transaction(TransactionType type, BigDecimal amount, String currency,
                       Status status, Direction direction,
                       String sourceAccountId, String destinationAccountId,
                       String transactionId, String airwallexReferenceId, String description) {
        this();
        this.type = type;
        this.amount = amount;
        this.currency = currency;
        this.status = status;
        this.direction = direction;
        this.sourceAccountId = sourceAccountId;
        this.destinationAccountId = destinationAccountId;
        this.transactionId = transactionId;
        this.airwallexReferenceId = airwallexReferenceId;
        this.description = description;
    }

    // --- Getters & Setters ---
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getTransactionId() { return transactionId; }
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; }

    public String getAirwallexReferenceId() { return airwallexReferenceId; }
    public void setAirwallexReferenceId(String airwallexReferenceId) { this.airwallexReferenceId = airwallexReferenceId; }

    public TransactionType getType() { return type; }
    public void setType(TransactionType type) { this.type = type; }

    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public Direction getDirection() { return direction; }
    public void setDirection(Direction direction) { this.direction = direction; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }

    public String getSourceAccountId() { return sourceAccountId; }
    public void setSourceAccountId(String sourceAccountId) { this.sourceAccountId = sourceAccountId; }

    public String getDestinationAccountId() { return destinationAccountId; }
    public void setDestinationAccountId(String destinationAccountId) { this.destinationAccountId = destinationAccountId; }

    public String getPurposeCode() { return purposeCode; }
    public void setPurposeCode(String purposeCode) { this.purposeCode = purposeCode; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getAirwallexResponse() { return airwallexResponse; }
    public void setAirwallexResponse(String airwallexResponse) { this.airwallexResponse = airwallexResponse; }

    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Transaction that = (Transaction) o;
        return Objects.equals(transactionId, that.transactionId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(transactionId);
    }
}
