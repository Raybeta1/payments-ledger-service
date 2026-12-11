package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class AccountDirectoryTest extends IntegrationTest {
    @Test
    void adminCanOnboardForAnotherOwnerButListsStayPrincipalScoped() {
        String owner = uniqueUser("onboard");
        String admin = adminToken();
        var account = call(HttpMethod.POST, "/api/accounts", admin,
                Map.of("owner", owner, "currency", "GBP"), null);
        assertThat(account.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(account.getBody().get("owner")).isEqualTo(owner);

        var ownerList = http.exchange("/api/accounts", HttpMethod.GET, new HttpEntity<>(headers(token(owner))), List.class);
        assertThat(ownerList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ownerList.getBody()).hasSize(1);
        assertThat(((Map<?, ?>) ownerList.getBody().getFirst()).get("id")).isEqualTo(account.getBody().get("id"));

        var adminList = http.exchange("/api/accounts", HttpMethod.GET, new HttpEntity<>(headers(admin)), List.class);
        assertThat(adminList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(adminList.getBody()).isEmpty();
    }
}
