package io.github.raybeta1.ledger.security;

import io.github.raybeta1.ledger.account.Account;
import org.springframework.security.core.Authentication;

/** The authenticated principal making a request. */
public record Caller(String name, boolean admin) {

    public static Caller from(Authentication auth) {
        boolean admin = auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
        return new Caller(auth.getName(), admin);
    }

    public boolean canAccess(String owner) {
        return admin || (!Account.FUNDING_OWNER.equals(owner) && name.equals(owner));
    }
}
