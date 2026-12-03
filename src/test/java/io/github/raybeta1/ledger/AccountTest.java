package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raybeta1.ledger.account.Account;
import io.github.raybeta1.ledger.account.AccountType;
import io.github.raybeta1.ledger.account.InsufficientFundsException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Plain unit tests, no containers. */
class AccountTest {

    @Test
    void customerAccountCannotGoNegative() {
        Account a = new Account(UUID.randomUUID(), "u", "USD", AccountType.USER);
        a.credit(100);
        a.debit(100);
        assertThat(a.getBalance()).isZero();
        assertThatThrownBy(() -> a.debit(1)).isInstanceOf(InsufficientFundsException.class);
        assertThat(a.getBalance()).isZero();
    }

    @Test
    void systemAccountMayGoNegative() {
        Account a = new Account(UUID.randomUUID(), "SYSTEM:FUNDING", "USD", AccountType.SYSTEM);
        a.debit(500);
        assertThat(a.getBalance()).isEqualTo(-500);
    }
}
