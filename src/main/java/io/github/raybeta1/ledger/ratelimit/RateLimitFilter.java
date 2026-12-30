package io.github.raybeta1.ledger.ratelimit;

import io.github.raybeta1.ledger.config.LedgerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Applies a per-principal token bucket to /api/** after authentication.
 * Registered inside the security filter chain only (see SecurityConfig).
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private final RedisTokenBucket bucket;
    private final LedgerProperties.RateLimit props;
    private final Counter rejected;
    private final Counter unavailable;

    public RateLimitFilter(RedisTokenBucket bucket, LedgerProperties.RateLimit props, MeterRegistry meters) {
        this.bucket = bucket;
        this.props = props;
        this.rejected = Counter.builder("ledger.ratelimit.rejected").register(meters);
        this.unavailable = Counter.builder("ledger.ratelimit.unavailable").register(meters);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !props.enabled() || !path.startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        // Unauthenticated requests must reach the security entry point, not
        // receive a bucket response that masks missing or invalid credentials.
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            chain.doFilter(req, res);
            return;
        }
        String key = "user:" + auth.getName();
        RedisTokenBucket.Decision d;
        try {
            d = bucket.tryConsume(key, props.capacity(), props.refillPerSecond(), 1);
        } catch (RuntimeException e) {
            unavailable.increment();
            // Redis exceptions may contain command arguments or principal keys.
            // Record the failure category and policy, not the raw exception text.
            log.warn("rate limiter unavailable ({}), fail-open={}", e.getClass().getSimpleName(), props.failOpen());
            if (props.failOpen()) {
                chain.doFilter(req, res);
                return;
            }
            res.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            res.getWriter().write("""
                    {"type":"https://ledger.example/problems/rate-limiter-unavailable",
                     "title":"rate limiter unavailable","status":503,
                     "detail":"allowance check unavailable"}""");
            return;
        }
        res.setHeader("X-RateLimit-Remaining", String.valueOf(d.remaining()));
        if (d.allowed()) {
            chain.doFilter(req, res);
            return;
        }
        rejected.increment();
        long retrySeconds = Math.max(1, (d.retryAfterMillis() + 999) / 1000);
        res.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        res.setHeader("Retry-After", String.valueOf(retrySeconds));
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getWriter().write("""
                {"type":"https://ledger.example/problems/rate-limited","title":"rate limited","status":429,\
                "detail":"too many requests, retry after %d s"}""".formatted(retrySeconds));
    }
}
