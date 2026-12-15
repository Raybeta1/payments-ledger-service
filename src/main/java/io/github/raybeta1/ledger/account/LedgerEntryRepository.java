package io.github.raybeta1.ledger.account;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

    List<LedgerEntry> findByAccountIdOrderByIdDesc(UUID accountId, Limit limit);

    List<LedgerEntry> findByAccountIdAndIdLessThanOrderByIdDesc(UUID accountId, long beforeId, Limit limit);

    List<LedgerEntry> findByTransferId(UUID transferId);
}
