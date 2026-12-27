package io.github.raybeta1.ledger.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Mints tokens for local development and load tests. Disabled unless explicitly enabled. */
@RestController
@ConditionalOnProperty(prefix = "ledger.security", name = "dev-token-endpoint", havingValue = "true")
public class DevTokenController {

    public record TokenRequest(@NotBlank @Size(max = 100) @Pattern(regexp = "[^\\x00]+") String subject,
                               @NotEmpty List<@NotBlank @Pattern(regexp = "USER|ADMIN") String> roles) {}

    public record TokenResponse(String token) {}

    private final TokenService tokens;

    public DevTokenController(TokenService tokens) {
        this.tokens = tokens;
    }

    @PostMapping("/auth/token")
    public TokenResponse token(@Valid @RequestBody TokenRequest req) {
        return new TokenResponse(tokens.issue(req.subject(), req.roles()));
    }
}
