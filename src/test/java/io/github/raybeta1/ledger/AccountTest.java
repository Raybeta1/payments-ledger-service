package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raybeta1.ledger.account.Account;
import io.github.raybeta1.ledger.account.AccountType;
import io.github.raybeta1.ledger.account.InsufficientFundsException;
import io.github.raybeta1.ledger.account.BalanceLimitExceededException;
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

    @Test
    void nonPositiveAmountsCannotBypassTheAccountInvariants() {
        for (AccountType type : AccountType.values()) {
            Account a = new Account(UUID.randomUUID(), "owner", "USD", type);
            a.credit(10);
            for (long amount : new long[] {0, -1, Long.MIN_VALUE}) {
                assertThatThrownBy(() -> a.debit(amount)).isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> a.credit(amount)).isInstanceOf(IllegalArgumentException.class);
            }
            assertThat(a.getBalance()).isEqualTo(10);
        }
    }

    @Test
    void balanceNeverWrapsAtLongBoundaries() {
        Account user = new Account(UUID.randomUUID(), "owner", "USD", AccountType.USER);
        user.credit(Long.MAX_VALUE);
        assertThatThrownBy(() -> user.credit(1)).isInstanceOf(BalanceLimitExceededException.class);
        assertThat(user.getBalance()).isEqualTo(Long.MAX_VALUE);

        Account funding = new Account(UUID.randomUUID(), "funding", "USD", AccountType.SYSTEM);
        funding.debit(Long.MAX_VALUE);
        funding.debit(1);
        assertThatThrownBy(() -> funding.debit(1)).isInstanceOf(BalanceLimitExceededException.class);
        assertThat(funding.getBalance()).isEqualTo(Long.MIN_VALUE);
    }
}
