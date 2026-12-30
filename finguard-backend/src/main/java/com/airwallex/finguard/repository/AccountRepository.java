package com.airwallex.finguard.repository;

import com.airwallex.finguard.model.Account;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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

    // =========================================================================
    // Tenant-scoped queries (R2). El tenant SIEMPRE proviene del JWT validado
    // (TenantResolver.requireCurrentTenant()), nunca del request. Una cuenta
    // con tenant_id NULL (histórica sin asignar) no matchea ninguna consulta.
    // =========================================================================
    Optional<Account> findByAccountIdAndTenant(String accountId, String tenant);
    List<Account> findAllByTenant(String tenant);
    boolean existsByAccountIdAndTenant(String accountId, String tenant);
    List<Account> findByCurrencyAndTenant(String currency, String tenant);

    /**
     * Bloqueo pesimista (SELECT ... FOR UPDATE) sobre la cuenta ACOTADA AL TENANT.
     * Usado en la ruta de producción /fx/convert para que la autoridad de saldo
     * y la reserva sean del tenant autenticado (fase 3, aislamiento R2).
     * Lock timeout 3000 ms (global, jakarta.persistence.lock.timeout).
     */
    @Query("SELECT a FROM Account a WHERE a.accountId = :accountId AND a.tenant = :tenant")
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Account> findByAccountIdAndTenantForUpdate(@Param("accountId") String accountId,
                                                       @Param("tenant") String tenant);

    /**
     * Bloqueo pesimista (SELECT ... FOR UPDATE) sobre la cuenta para protección TOCTOU.
     * Debe usarse dentro de una transacción @Transactional.
     * Lock timeout 3000 ms configurado globalmente (spring.jpa.properties.
     * jakarta.persistence.lock.timeout, ADR-002).
     */
    @Query("SELECT a FROM Account a WHERE a.accountId = :accountId")
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Account> findByAccountIdForUpdate(@Param("accountId") String accountId);

    /**
     * Débito atómico y condicionado del saldo ACTUAL para el Tramo C CONFIRMED
     * (ADR-001). Solo decrementa currentBalance (y la caché de availableBalance
     * por igual) cuando currentBalance >= amount; devuelve el nº de filas
     * afectadas (0 => sin fondos, se marca UNKNOWN, nunca se confirma a medias).
     * La reserva (EXECUTING/UNKNOWN) ya está contada en la comprobación del
     * Tramo A; este débito no la duplica porque el importe se cobra una vez.
     */
    @Modifying
    @Transactional
    @Query("UPDATE Account a SET a.currentBalance = a.currentBalance - :amount, " +
           "a.availableBalance = a.availableBalance - :amount " +
           "WHERE a.accountId = :accountId AND a.currentBalance >= :amount")
    int debitCurrentBalanceConditional(@Param("accountId") String accountId,
                                      @Param("amount") BigDecimal amount);

    /**
     * Debita (resta) un monto del saldo de una cuenta.
     * Falla si el saldo resultante sería negativo.
     */
    @Modifying
    @Transactional
    @Query("UPDATE Account a SET a.currentBalance = a.currentBalance - :amount, " +
           "a.availableBalance = a.availableBalance - :amount " +
           "WHERE a.accountId = :accountId AND a.availableBalance >= :amount")
    int debitBalance(@Param("accountId") String accountId, @Param("amount") BigDecimal amount);

    /**
     * Abona (suma) un monto al saldo de una cuenta.
     */
    @Modifying
    @Transactional
    @Query("UPDATE Account a SET a.currentBalance = a.currentBalance + :amount, " +
           "a.availableBalance = a.availableBalance + :amount " +
           "WHERE a.accountId = :accountId")
    int creditBalance(@Param("accountId") String accountId, @Param("amount") BigDecimal amount);
}
