package com.airwallex.finguard.repository;

import com.airwallex.finguard.model.Account;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Repository
public interface AccountRepository extends JpaRepository<Account, Long> {
    Optional<Account> findByAccountId(String accountId);
    List<Account> findByCurrency(String currency);
    boolean existsByAccountId(String accountId);
    List<Account> findByFrozen(boolean frozen);

    @Modifying
    @Transactional
    @Query("UPDATE Account a SET a.currentBalance = a.currentBalance - :amount, a.availableBalance = a.availableBalance - :amount WHERE a.accountId = :accountId")
    void updateBalance(String accountId, BigDecimal amount, boolean add);

    @Modifying
    @Transactional
    @Query("UPDATE Account a SET a.availableBalance = a.availableBalance + :amount WHERE a.accountId = :accountId")
    void addBalance(String accountId, BigDecimal amount);
}