package io.github.raybeta1.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;

class CallerTest {
    @Test
    void callerKeepsPrincipalNameAndCanOnlyAccessOwnedResources() {
        var caller = Caller.from(new UsernamePasswordAuthenticationToken(
                "alice", "", AuthorityUtils.createAuthorityList("ROLE_USER")));
        assertThat(caller.name()).isEqualTo("alice");
        assertThat(caller.admin()).isFalse();
        assertThat(caller.canAccess("alice")).isTrue();
        assertThat(caller.canAccess("bob")).isFalse();
    }

    @Test
    void onlyTheExactAdminAuthorityGrantsAccessAcrossOwners() {
        var admin = Caller.from(new UsernamePasswordAuthenticationToken(
                "alice", "", AuthorityUtils.createAuthorityList("ROLE_USER", "ROLE_ADMIN")));
        var viewer = Caller.from(new UsernamePasswordAuthenticationToken(
                "alice", "", AuthorityUtils.createAuthorityList("ROLE_ADMIN_READ")));
        assertThat(admin.canAccess("bob")).isTrue();
        assertThat(viewer.canAccess("bob")).isFalse();
    }
}
