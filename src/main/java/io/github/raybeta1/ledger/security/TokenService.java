package io.github.raybeta1.ledger.security;

import io.github.raybeta1.ledger.config.LedgerProperties;
import java.time.Instant;
import java.util.List;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Issues HS256 tokens. In production an identity provider would do this. */
@Service
public class TokenService {

    static final String ISSUER = "payments-ledger-service";

    private final JwtEncoder encoder;
    private final LedgerProperties props;

    public TokenService(JwtEncoder encoder, LedgerProperties props) {
        this.encoder = encoder;
        this.props = props;
    }

    public String issue(String subject, List<String> roles) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(subject)
                .issuedAt(now)
                .expiresAt(now.plus(props.security().tokenTtl()))
                .claim("roles", roles)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
