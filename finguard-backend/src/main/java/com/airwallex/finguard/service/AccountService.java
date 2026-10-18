package com.airwallex.finguard.service;

import com.airwallex.finguard.exception.FinGuardException;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.model.Transaction;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.repository.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;
    private final RestClient airwallexClient;

    @Value("${airwallex.api-key}")
    private String airwallexApiKey;

    @Value("${airwallex.client-id}")
    private String airwallexClientId;

    public AccountService(AccountRepository accountRepository,
                          TransactionRepository transactionRepository,
                          RestClient airwallexClient) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.airwallexClient = airwallexClient;
    }

    @Transactional
    public Account createAccount(String accountId, String currency, BigDecimal initialBalance, String currencyName) {
        if (accountRepository.existsByAccountId(accountId)) {
            throw FinGuardException.duplicateTransaction("Account " + accountId + " already exists");
        }

        Account account = new Account(accountId, currency, initialBalance, currencyName);
        return accountRepository.save(account);
    }

    public Account getAccountById(String accountId) {
        return accountRepository.findByAccountId(accountId)
            .orElseThrow(() -> FinGuardException.accountNotFound(accountId));
    }

    public List<Account> getAllAccounts() {
        return accountRepository.findAll();
    }

    public List<Account> getAccountsByCurrency(String currency) {
        return accountRepository.findByCurrency(currency);
    }

    @Transactional
    public Account updateBalance(String accountId, BigDecimal amount, boolean add) {
        Account account = getAccountById(accountId);

        if (account.isFrozen()) {
            throw FinGuardException.accountFrozen(accountId);
        }

        BigDecimal newBalance = add
            ? account.getCurrentBalance().add(amount)
            : account.getCurrentBalance().subtract(amount);

        if (newBalance.compareTo(BigDecimal.ZERO) < 0) {
            throw FinGuardException.insufficientFunds(
                account.getCurrency(), account.getAvailableBalance(), amount);
        }

        account.setCurrentBalance(newBalance);
        account.setAvailableBalance(newBalance.subtract(account.getReservedBalance()));
        return accountRepository.save(account);
    }

    @Transactional
    public Account freezeAccount(String accountId) {
        Account account = getAccountById(accountId);
        account.setFrozen(true);
        return accountRepository.save(account);
    }

    @Transactional
    public Account unfreezeAccount(String accountId) {
        Account account = getAccountById(accountId);
        account.setFrozen(false);
        return accountRepository.save(account);
    }

    public void reserveFunds(String accountId, BigDecimal amount) {
        Account account = getAccountById(accountId);
        BigDecimal available = account.getAvailableBalance();
        if (available.compareTo(amount) < 0) {
            throw FinGuardException.insufficientFunds(account.getCurrency(), available, amount);
        }
        account.setReservedBalance(account.getReservedBalance().add(amount));
        account.setAvailableBalance(available.subtract(amount));
        accountRepository.save(account);
    }

    public void releaseReservedFunds(String accountId, BigDecimal amount) {
        Account account = getAccountById(accountId);
        account.setReservedBalance(account.getReservedBalance().subtract(amount));
        account.setAvailableBalance(account.getAvailableBalance().add(amount));
        accountRepository.save(account);
    }
}
