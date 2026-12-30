package io.github.raybeta1.ledger.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.github.raybeta1.ledger.config.LedgerProperties;
import io.github.raybeta1.ledger.ratelimit.RateLimitFilter;
import io.github.raybeta1.ledger.ratelimit.RedisTokenBucket;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.DispatcherType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Stateless JWT (HS256) authentication. Roles come from the "roles" claim:
 * USER can manage their own accounts and transfers; ADMIN can also fund
 * accounts and run ledger checks.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, RedisTokenBucket bucket, LedgerProperties props, MeterRegistry meters)
            throws Exception {
        http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        // Allow the container's internal error dispatch to render the
                        // original status. Direct requests to /error remain denied.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers(HttpMethod.POST, "/auth/token").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/**").hasAnyRole("USER", "ADMIN")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(jwtAuthenticationConverter())))
                .addFilterAfter(new RateLimitFilter(bucket, props.rateLimit(), meters),
                        BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    static SecretKey key(LedgerProperties props) {
        String configured = props.security().jwtSecret();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("ledger.security.jwt-secret must be configured");
        }
        if (!props.security().devTokenEndpoint()
                && (configured.equals("change-me-change-me-change-me-change-me")
                    || configured.equals("local-dev-secret-local-dev-secret-0123"))) {
            throw new IllegalStateException("ledger.security.jwt-secret must not be a published demo key");
        }
        byte[] secret = configured.getBytes(StandardCharsets.UTF_8);
        if (secret.length < 32) {
            throw new IllegalStateException("ledger.security.jwt-secret must be at least 32 bytes");
        }
        return new SecretKeySpec(secret, "HmacSHA256");
    }

    @Bean
    JwtDecoder jwtDecoder(LedgerProperties props) {
        var decoder = NimbusJwtDecoder.withSecretKey(key(props)).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefault(), jwt -> {
            if (!TokenService.ISSUER.equals(jwt.getClaimAsString("iss")) || jwt.getExpiresAt() == null) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                        "token issuer or expiration is invalid", null));
            }
            String subject = jwt.getSubject();
            if (subject == null || subject.isBlank() || subject.length() > 100 || subject.indexOf(0) >= 0) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                        "token subject is invalid", null));
            }
            Object roles = jwt.getClaims().get("roles");
            if (!(roles instanceof List<?> values) || values.isEmpty()
                    || values.stream().anyMatch(role -> !"USER".equals(role) && !"ADMIN".equals(role))) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                        "token roles are invalid", null));
            }
            return OAuth2TokenValidatorResult.success();
        }));
        return decoder;
    }

    @Bean
    JwtEncoder jwtEncoder(LedgerProperties props) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key(props)));
    }

    private static JwtAuthenticationConverter jwtAuthenticationConverter() {
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("ROLE_");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        return converter;
    }
}
