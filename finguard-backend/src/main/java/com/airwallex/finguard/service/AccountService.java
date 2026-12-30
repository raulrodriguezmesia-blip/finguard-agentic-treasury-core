package com.airwallex.finguard.service;

import com.airwallex.finguard.exception.FinGuardException;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.model.Transaction;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.repository.TransactionRepository;
import com.airwallex.finguard.security.TenantResolver;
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

    /**
     * Tenant de la petición actual, extraído del JWT autenticado.
     * El tenant nunca se infiere del request; proviene únicamente del token.
     */
    private String currentTenant() {
        return TenantResolver.requireCurrentTenant();
    }

    @Transactional
    public Account createAccount(String accountId, String currency, BigDecimal initialBalance, String currencyName) {
        String tenant = currentTenant();

        if (accountRepository.existsByAccountIdAndTenant(accountId, tenant)) {
            throw FinGuardException.duplicateTransaction("Account " + accountId + " already exists in tenant " + tenant);
        }

        Account account = new Account(accountId, currency, initialBalance, currencyName, tenant);
        return accountRepository.save(account);
    }

    public Account getAccountById(String accountId) {
        String tenant = currentTenant();
        return accountRepository.findByAccountIdAndTenant(accountId, tenant)
            .orElseThrow(() -> FinGuardException.accountNotFound(accountId));
    }

    public List<Account> getAllAccounts() {
        String tenant = currentTenant();
        return accountRepository.findAllByTenant(tenant);
    }

    public List<Account> getAccountsByCurrency(String currency) {
        String tenant = currentTenant();
        return accountRepository.findByCurrencyAndTenant(currency, tenant);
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