package io.github.raybeta1.ledger.transfer;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {
    long countByStatus(TransferStatus status);
}
