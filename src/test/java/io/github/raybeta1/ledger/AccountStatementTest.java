package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class AccountStatementTest extends IntegrationTest {
    @Test
    void statementRejectsAnInvalidCursorAndReturnsAnEmptyPageBeforeTheFirstEntry() {
        String owner = token(uniqueUser("statement-boundary"));
        UUID account = openAccount(owner);
        deposit(account, 100);
        String url = "/api/accounts/" + account + "/entries?beforeId=";

        assertThat(call(HttpMethod.GET, url + "0", owner, null, null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        var empty = http.exchange(url + "1", HttpMethod.GET, new HttpEntity<>(headers(owner)), List.class);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(empty.getBody()).isEmpty();
    }

    @Test
    void aNewPostingDoesNotShiftAnOlderPageOrRepeatTheCursorEntry() {
        String owner = token(uniqueUser("statement-paging"));
        UUID from = openAccount(owner), to = openAccount(owner);
        deposit(from, 500);
        var first = transfer(owner, UUID.randomUUID().toString(), from, to, 20);
        var second = transfer(owner, UUID.randomUUID().toString(), from, to, 25);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        String statement = "/api/accounts/" + from + "/entries?limit=1";
        var newest = http.exchange(statement, HttpMethod.GET, new HttpEntity<>(headers(owner)), List.class);
        assertThat(newest.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(newest.getBody()).hasSize(1);
        var cursor = (Map<?, ?>) newest.getBody().getFirst();
        assertThat(cursor.get("transferId")).isEqualTo(second.getBody().get("id"));

        assertThat(transfer(owner, UUID.randomUUID().toString(), from, to, 30).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        var older = http.exchange(statement + "&beforeId=" + cursor.get("id"),
                HttpMethod.GET, new HttpEntity<>(headers(owner)), List.class);
        assertThat(older.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(older.getBody()).hasSize(1);
        assertThat(((Map<?, ?>) older.getBody().getFirst()).get("transferId")).isEqualTo(first.getBody().get("id"));
    }

    @Test
    void aLimitedStatementReturnsMostRecentPostingsInOrder() {
        String owner = token(uniqueUser("statement"));
        UUID from = openAccount(owner);
        UUID to = openAccount(owner);
        deposit(from, 500);
        var transfer = transfer(owner, UUID.randomUUID().toString(), from, to, 75);
        assertThat(transfer.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        var response = http.exchange("/api/accounts/" + from + "/entries?limit=2", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), List.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var entries = response.getBody();
        assertThat(entries).hasSize(2);
        var latest = (Map<?, ?>) entries.get(0);
        var earlier = (Map<?, ?>) entries.get(1);
        assertThat(latest.get("direction")).isEqualTo("DEBIT");
        assertThat(latest.get("transferId")).isEqualTo(transfer.getBody().get("id"));
        assertThat(earlier.get("direction")).isEqualTo("CREDIT");
        assertThat(((Number) latest.get("id")).longValue()).isGreaterThan(((Number) earlier.get("id")).longValue());
    }
}
