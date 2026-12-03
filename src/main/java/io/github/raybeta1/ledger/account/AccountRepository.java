package io.github.raybeta1.ledger.account;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    /** SELECT ... FOR UPDATE: blocks concurrent writers of this row until commit. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") UUID id);

    Optional<Account> findByOwnerAndCurrencyAndType(String owner, String currency, AccountType type);

    // Projections for checks made before locking. Loading the Account entity
    // there would put it in the persistence context, and the later
    // SELECT ... FOR UPDATE would hand back that stale instance (Hibernate does
    // not refresh managed entities from query results): a lost update.

    @Query("select a.owner from Account a where a.id = :id")
    Optional<String> findOwnerById(@Param("id") UUID id);

    @Query("select a.currency from Account a where a.id = :id")
    Optional<String> findCurrencyById(@Param("id") UUID id);

    @Query("select a.id from Account a where a.owner = :owner and a.currency = :currency and a.type = :type")
    Optional<UUID> findIdByOwnerAndCurrencyAndType(@Param("owner") String owner, @Param("currency") String currency,
                                                   @Param("type") AccountType type);

    List<Account> findByOwnerOrderByCreatedAt(String owner);
}
