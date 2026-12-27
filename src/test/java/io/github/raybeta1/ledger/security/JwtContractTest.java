package io.github.raybeta1.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raybeta1.ledger.config.LedgerProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;

class JwtContractTest {
    private final LedgerProperties props = new LedgerProperties(new LedgerProperties.Security(
            "test-only-signing-secret-not-a-default-12345", false, Duration.ofHours(1)), null, null, null);
    private final SecurityConfig config = new SecurityConfig();
    private final org.springframework.security.oauth2.jwt.JwtEncoder encoder = config.jwtEncoder(props);
    private final org.springframework.security.oauth2.jwt.JwtDecoder decoder = config.jwtDecoder(props);

    @Test
    void issuerAndExpirationMustBePresentInAdditionToAValidSignature() {
        var service = new TokenService(encoder, props);
        assertThat(decoder.decode(service.issue("alice", List.of("USER"))).getSubject()).isEqualTo("alice");

        for (var claims : List.of(
                base().issuer("other-service").expiresAt(Instant.now().plusSeconds(600)).build(),
                base().expiresAt(Instant.now().plusSeconds(600)).build(),
                base().issuer(TokenService.ISSUER).build(),
                base().issuer(TokenService.ISSUER).issuedAt(Instant.now().minusSeconds(600))
                        .expiresAt(Instant.now().minusSeconds(120)).build())) {
            assertThatThrownBy(() -> decoder.decode(sign(claims))).isInstanceOf(JwtException.class);
        }
    }

    @Test
    void authenticatedPrincipalMustFitTheLedgerOwnerAndIdempotencyKeyColumns() {
        for (String subject : new String[] {"", " ", "x".repeat(101), "bad" + (char) 0 + "name"}) {
            var claims = base().subject(subject).issuer(TokenService.ISSUER)
                    .expiresAt(Instant.now().plusSeconds(600)).build();
            assertThatThrownBy(() -> decoder.decode(sign(claims))).isInstanceOf(JwtException.class);
        }
        assertThat(decoder.decode(new TokenService(encoder, props).issue("x".repeat(100), List.of("USER")))
                .getSubject()).hasSize(100);
    }

    @Test
    void rolesMustBeAnArrayOfRecognizedAuthorities() {
        for (Object roles : List.of("ADMIN", List.of(), List.of("USER", "UNKNOWN"), List.of(123))) {
            var claims = base().claim("roles", roles).issuer(TokenService.ISSUER)
                    .expiresAt(Instant.now().plusSeconds(600)).build();
            assertThatThrownBy(() -> decoder.decode(sign(claims))).isInstanceOf(JwtException.class);
        }
        assertThat(decoder.decode(new TokenService(encoder, props).issue("admin", List.of("USER", "ADMIN")))
                .getSubject()).isEqualTo("admin");
    }

    private JwtClaimsSet.Builder base() {
        return JwtClaimsSet.builder().subject("alice").claim("roles", List.of("USER"));
    }

    private String sign(JwtClaimsSet claims) {
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
