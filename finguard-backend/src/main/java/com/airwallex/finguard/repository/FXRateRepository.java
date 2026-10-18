package com.airwallex.finguard.repository;

import com.airwallex.finguard.model.FXRate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.Optional;

@Repository
public interface FXRateRepository extends JpaRepository<FXRate, Long> {
    Optional<FXRate> findByBaseCurrencyAndQuoteCurrency(String baseCurrency, String quoteCurrency);
    Optional<FXRate> findByAirwallexRateId(String airwallexRateId);
}