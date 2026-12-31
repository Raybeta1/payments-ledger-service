package io.github.raybeta1.ledger.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import io.github.raybeta1.ledger.web.BadRequestException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Makes a write safe to retry. The key is claimed with an INSERT ... ON CONFLICT
 * DO NOTHING on a unique (principal, key) primary key, in the same transaction
 * as the write and the stored response:
 * <ul>
 *   <li>first request: the insert succeeds, the action runs, the response is stored;</li>
 *   <li>retry after commit: the insert is a no-op and the stored response is replayed;</li>
 *   <li>concurrent duplicate: its insert blocks on the uncommitted row until the
 *       first transaction commits (then replays) or rolls back (then runs).</li>
 * </ul>
 * If the action fails, the whole transaction including the key rolls back, so
 * the client may retry the same key.
 */
@Service
public class IdempotencyService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Counter replays;
    private final Counter replayIntegrityFailures;

    public IdempotencyService(JdbcTemplate jdbc, ObjectMapper mapper, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.replays = Counter.builder("ledger.idempotency.replays").register(meters);
        this.replayIntegrityFailures = Counter.builder("ledger.idempotency.replay.integrity.failures")
                .description("Stored response rejected due to an integrity problem")
                .register(meters);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public <T> IdempotentResult<T> execute(String principal, String key, Object request, int status,
                                           Class<T> responseType, Supplier<T> action) {
        return execute(principal, key, request, status, responseType, ignored -> {}, action);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public <T> IdempotentResult<T> execute(String principal, String key, Object request, int status,
                                           Class<T> responseType, Consumer<T> validateReplay, Supplier<T> action) {
        if (key == null || key.isBlank() || key.length() > 128 || key.indexOf(0) >= 0) {
            throw new BadRequestException("Idempotency-Key header must be 1-128 characters without NUL");
        }
        String hash = sha256(toJson(request));
        int claimed = jdbc.update(
                "insert into idempotency_keys (principal, idem_key, request_hash) values (?, ?, ?) on conflict do nothing",
                principal, key, hash);
        if (claimed == 0) {
            try {
                return replay(principal, key, hash, status, responseType, validateReplay);
            } catch (StoredIdempotencyException ex) {
                replayIntegrityFailures.increment();
                throw ex;
            }
        }
        T response = action.get();
        String body = toJson(response);
        int stored = jdbc.update(
                "update idempotency_keys set status_code = ?, response_body = ?, response_digest = ? where principal = ? and idem_key = ?",
                status, body, responseDigest(principal, key, hash, status, body), principal, key);
        if (stored != 1) {
            throw new StoredIdempotencyException("could not store the idempotent response");
        }
        return new IdempotentResult<>(status, response, false);
    }

    private <T> IdempotentResult<T> replay(String principal, String key, String hash, int expectedStatus, Class<T> type,
                                          Consumer<T> validateReplay) {
        return jdbc.queryForObject(
                "select request_hash, status_code, response_body, response_digest from idempotency_keys where principal = ? and idem_key = ?",
                (rs, n) -> {
                    if (!rs.getString("request_hash").equals(hash)) {
                        throw new IdempotencyKeyReusedException(key);
                    }
                    int status = rs.getInt("status_code");
                    String body = rs.getString("response_body");
                    if (status != expectedStatus || body == null || body.isBlank()) {
                        throw new StoredIdempotencyException("incomplete or invalid stored idempotency response");
                    }
                    String digest = rs.getString("response_digest");
                    if (digest != null && !digest.equals(responseDigest(principal, key, hash, status, body))) {
                        throw new StoredIdempotencyException("stored idempotency response digest mismatch");
                    }
                    try {
                        T decoded = mapper.readerFor(type)
                                .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                                .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                                .with(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                                .readValue(body);
                        if (decoded == null) {
                            throw new StoredIdempotencyException("null stored idempotency response");
                        }
                        validateReplay.accept(decoded);
                        var result = new IdempotentResult<>(status, decoded, true);
                        replays.increment();
                        return result;
                    } catch (JsonProcessingException e) {
                        // Stored response and client key can contain sensitive identifiers.
                        throw new StoredIdempotencyException("corrupt stored idempotency response");
                    }
                },
                principal, key);
    }

    private String toJson(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    // Length-prefix variable fields to bind the exact response to this caller,
    // key, request and HTTP status without ambiguous delimiter concatenation.
    static String responseDigest(String principal, String key, String requestHash, int status, String body) {
        return sha256("ledger-response-v1:" + framed(principal) + framed(key)
                + framed(requestHash) + framed(Integer.toString(status)) + framed(body));
    }

    private static String framed(String value) {
        return value.length() + ":" + value;
    }

    static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
