package com.airwallex.finguard.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "fx_rates", uniqueConstraints = @UniqueConstraint(columnNames = {"base_currency", "quote_currency"}))
public class FXRate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "base_currency", nullable = false, length = 3)
    @NotBlank(message = "Base currency is required")
    @Size(min = 3, max = 3, message = "Currency must be 3-letter ISO 4217 code")
    private String baseCurrency;

    @Column(name = "quote_currency", nullable = false, length = 3)
    @NotBlank(message = "Quote currency is required")
    @Size(min = 3, max = 3, message = "Currency must be 3-letter ISO 4217 code")
    private String quoteCurrency;

    @Column(precision = 19, scale = 6, nullable = false)
    @NotNull(message = "Rate is required")
    private BigDecimal rate;

    @Column(name = "airwallex_rate_id", length = 100)
    private String airwallexRateId;

    @Column(name = "fetched_at")
    private Instant fetchedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    public FXRate() {
        this.fetchedAt = Instant.now();
    }

    public FXRate(String baseCurrency, String quoteCurrency, BigDecimal rate, String airwallexRateId) {
        this();
        this.baseCurrency = baseCurrency;
        this.quoteCurrency = quoteCurrency;
        this.rate = rate;
        this.airwallexRateId = airwallexRateId;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getBaseCurrency() { return baseCurrency; }
    public void setBaseCurrency(String baseCurrency) { this.baseCurrency = baseCurrency; }

    public String getQuoteCurrency() { return quoteCurrency; }
    public void setQuoteCurrency(String quoteCurrency) { this.quoteCurrency = quoteCurrency; }

    public BigDecimal getRate() { return rate; }
    public void setRate(BigDecimal rate) { this.rate = rate; }

    public String getAirwallexRateId() { return airwallexRateId; }
    public void setAirwallexRateId(String airwallexRateId) { this.airwallexRateId = airwallexRateId; }

    public Instant getFetchedAt() { return fetchedAt; }
    public void setFetchedAt(Instant fetchedAt) { this.fetchedAt = fetchedAt; }

    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        FXRate fxRate = (FXRate) o;
        return Objects.equals(baseCurrency, fxRate.baseCurrency) &&
               Objects.equals(quoteCurrency, fxRate.quoteCurrency);
    }

    @Override
    public int hashCode() {
        return Objects.hash(baseCurrency, quoteCurrency);
    }
}
