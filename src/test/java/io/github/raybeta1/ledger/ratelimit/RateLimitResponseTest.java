package io.github.raybeta1.ledger.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.raybeta1.ledger.config.LedgerProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitResponseTest {
    @BeforeEach
    void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "alice", "", AuthorityUtils.createAuthorityList("ROLE_USER")));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }


    @Test
    void apiIsStillThrottledWhenTheServiceRunsBelowAContextPath() throws Exception {
        var bucket = mock(RedisTokenBucket.class);
        when(bucket.tryConsume(anyString(), eq(10), eq(1.0), eq(1)))
                .thenReturn(new RedisTokenBucket.Decision(false, 1000, 0));
        var request = new MockHttpServletRequest("GET", "/ledger/api/accounts");
        request.setContextPath("/ledger");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        var meters = new SimpleMeterRegistry();
        try {
            new RateLimitFilter(bucket, new LedgerProperties.RateLimit(true, 10, 1, true), meters)
                    .doFilter(request, response, chain);
            assertThat(response.getStatus()).isEqualTo(429);
            verifyNoInteractions(chain);
        } finally {
            meters.close();
        }
    }

    @Test
    void roundsTheRetryDelayUpAndReportsTheDenialWithoutCallingTheHandler() throws Exception {
        var bucket = mock(RedisTokenBucket.class);
        when(bucket.tryConsume(anyString(), eq(10), eq(1.0), eq(1)))
                .thenReturn(new RedisTokenBucket.Decision(false, 1001, 0));
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        var meters = new SimpleMeterRegistry();
        try {
            var filter = new RateLimitFilter(bucket, new LedgerProperties.RateLimit(true, 10, 1, true), meters);
            filter.doFilter(new MockHttpServletRequest("GET", "/api/accounts"), response, chain);
            assertThat(response.getStatus()).isEqualTo(429);
            assertThat(response.getHeader("Retry-After")).isEqualTo("2");
            assertThat(response.getHeader("X-RateLimit-Remaining")).isEqualTo("0");
            assertThat(response.getContentType()).startsWith("application/problem+json");
            var problem = new ObjectMapper().readTree(response.getContentAsString());
            assertThat(problem.get("status").asInt()).isEqualTo(429);
            assertThat(problem.get("type").asText()).endsWith("/rate-limited");
            verifyNoInteractions(chain);
            assertThat(meters.get("ledger.ratelimit.rejected").counter().count()).isEqualTo(1);
        } finally {
            meters.close();
        }
    }
}
