package com.airwallex.finguard.repository;

import com.airwallex.finguard.model.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.time.Instant;

@Repository
public interface TransactionRepository extends JpaRepository<Transaction, Long> {
    List<Transaction> findBySourceAccountIdOrDestinationAccountId(String sourceAccountId, String destinationAccountId);
    List<Transaction> findByStatus(Transaction.Status status);
    List<Transaction> findByCreatedAtAfter(Instant since);
    List<Transaction> findTop10ByOrderByCreatedAtDesc();
}