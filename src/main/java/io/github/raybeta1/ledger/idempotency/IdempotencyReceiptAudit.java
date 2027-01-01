package io.github.raybeta1.ledger.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferResponse;
import io.github.raybeta1.ledger.transfer.TransferStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Aggregate receipt-storage diagnostics, without replaying or repairing payments. */
@Component
public class IdempotencyReceiptAudit {
    public record Report(long total, long incomplete, long digestMismatches, long invalidReceipts,
                         long legacyReadable, long verifiedDigests, boolean storageConsistent) {}

    private final JdbcTemplate jdbc;
    private final ObjectReader reader;

    public IdempotencyReceiptAudit(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.reader = IdempotencyService.strictResponseReader(mapper, TransferResponse.class);
    }

    @Transactional(readOnly = true)
    public Report verify() {
        return jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    select principal, idem_key, request_hash, status_code, response_body, response_digest
                    from idempotency_keys
                    """);
            statement.setFetchSize(256);
            return statement;
        }, rs -> {
            long total = 0, incomplete = 0, mismatches = 0, invalid = 0, legacy = 0, verified = 0;
            while (rs.next()) {
                total++;
                switch (classify(rs)) {
                    case INCOMPLETE -> incomplete++;
                    case DIGEST_MISMATCH -> mismatches++;
                    case INVALID -> invalid++;
                    case LEGACY -> legacy++;
                    case VERIFIED -> verified++;
                }
            }
            return new Report(total, incomplete, mismatches, invalid, legacy, verified,
                    incomplete == 0 && mismatches == 0 && invalid == 0);
        });
    }

    private enum Category { INCOMPLETE, DIGEST_MISMATCH, INVALID, LEGACY, VERIFIED }

    private Category classify(ResultSet row) throws SQLException {
        int status = row.getInt("status_code");
        String body = row.getString("response_body");
        // Both ledger write routes return a 201 posting receipt.
        if (status != 201 || body == null || body.isBlank()) {
            return Category.INCOMPLETE;
        }
        String digest = row.getString("response_digest");
        if (digest != null && !digest.equals(IdempotencyService.responseDigest(
                row.getString("principal"), row.getString("idem_key"), row.getString("request_hash"), status, body))) {
            return Category.DIGEST_MISMATCH;
        }
        try {
            TransferResponse receipt = reader.readValue(body);
            if (receipt == null || receipt.kind() == null || receipt.id() == null
                    || receipt.fromAccountId() == null || receipt.toAccountId() == null
                    || receipt.fromAccountId().equals(receipt.toAccountId()) || receipt.amount() <= 0
                    || receipt.currency() == null || !receipt.currency().matches("[A-Z]{3}")
                    || receipt.status() != TransferStatus.POSTED || receipt.createdAt() == null) {
                return Category.INVALID;
            }
        } catch (JsonProcessingException e) {
            return Category.INVALID;
        }
        return digest == null ? Category.LEGACY : Category.VERIFIED;
    }
}
