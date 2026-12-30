package com.airwallex.finguard.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "accounts")
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false, length = 100)
    @NotBlank(message = "Account ID cannot be blank")
    private String accountId;

    @Column(nullable = false, length = 3)
    @NotNull(message = "Currency is required")
    @Size(min = 3, max = 3, message = "Currency must be a 3-letter ISO 4217 code")
    private String currency;

    @Column(precision = 19, scale = 2, nullable = false)
    @DecimalMin(value = "0", message = "Balance cannot be negative")
    private BigDecimal currentBalance = BigDecimal.ZERO;

    @Column(precision = 19, scale = 2, nullable = false)
    @DecimalMin(value = "0", message = "Available balance cannot be negative")
    private BigDecimal availableBalance = BigDecimal.ZERO;

    @Column(name = "reserved_balance", precision = 19, scale = 2, nullable = false)
    @DecimalMin(value = "0", message = "Reserved balance cannot be negative")
    private BigDecimal reservedBalance = BigDecimal.ZERO;

    @Column(name = "currency_name", length = 200)
    private String currencyName;

    // tenant_id: NULL significa "sin tenant asignado" (fail-closed).
    // El tenant SOLO se establece desde el JWT validado (ver TenantResolver).
    @Column(name = "tenant_id", length = 64)
    private String tenant;

    @Column(name = "is_frozen", nullable = false)
    private boolean frozen = false;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    public Account() {}

    /**
     * Constructor legacy sin tenant. La cuenta queda SIN tenant (null);
     * las consultas con alcance de tenant no la encontrarán (fail-closed).
     * Usar exclusivamente en migraciones/tests que deban representar
     * datos históricos sin asignar.
     */
    public Account(String accountId, String currency, BigDecimal currentBalance, String currencyName) {
        this(accountId, currency, currentBalance, currencyName, null);
    }

    /**
     * Constructor con tenant explícito. El tenant debe provenir SIEMPRE
     * de la identidad autenticada (JWT validado), nunca del request.
     */
    public Account(String accountId, String currency, BigDecimal currentBalance, String currencyName, String tenant) {
        this.accountId = accountId;
        this.currency = currency;
        this.currentBalance = currentBalance;
        this.availableBalance = currentBalance;
        this.currencyName = currencyName;
        this.tenant = tenant;
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getAccountId() { return accountId; }
    public void setAccountId(String accountId) { this.accountId = accountId; }

    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }

    public BigDecimal getCurrentBalance() { return currentBalance; }
    public void setCurrentBalance(BigDecimal currentBalance) { this.currentBalance = currentBalance; }

    public BigDecimal getAvailableBalance() { return availableBalance; }
    public void setAvailableBalance(BigDecimal availableBalance) { this.availableBalance = availableBalance; }

    public BigDecimal getReservedBalance() { return reservedBalance; }
    public void setReservedBalance(BigDecimal reservedBalance) { this.reservedBalance = reservedBalance; }

    public String getCurrencyName() { return currencyName; }
    public void setCurrencyName(String currencyName) { this.currencyName = currencyName; }

    public String getTenant() { return tenant; }
    public void setTenant(String tenant) { this.tenant = tenant; }

    public boolean isFrozen() { return frozen; }
    public void setFrozen(boolean frozen) { this.frozen = frozen; }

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
        Account account = (Account) o;
        return Objects.equals(accountId, account.accountId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(accountId);
    }
}
