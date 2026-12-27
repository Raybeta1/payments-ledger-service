package io.github.raybeta1.ledger.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.raybeta1.ledger.config.LedgerProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitAvailabilityTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void followsTheConfiguredAvailabilityPolicyWhenRedisIsUnavailable(boolean failOpen) throws Exception {
        var bucket = mock(RedisTokenBucket.class);
        when(bucket.tryConsume(anyString(), eq(10), eq(1.0), eq(1)))
                .thenThrow(new IllegalStateException("Redis unavailable"));
        var request = new MockHttpServletRequest("GET", "/api/accounts");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        var meters = new SimpleMeterRegistry();
        try {
            new RateLimitFilter(bucket, new LedgerProperties.RateLimit(true, 10, 1, failOpen), meters)
                    .doFilter(request, response, chain);
            assertThat(response.getStatus()).isEqualTo(failOpen ? 200 : 503);
            assertThat(response.getHeader("Retry-After")).isNull();
            if (failOpen) {
                verify(chain).doFilter(request, response);
            } else {
                verifyNoInteractions(chain);
                assertThat(response.getContentType()).startsWith("application/problem+json");
                var problem = new ObjectMapper().readTree(response.getContentAsString());
                assertThat(problem.get("status").asInt()).isEqualTo(503);
                assertThat(problem.get("type").asText()).endsWith("/rate-limiter-unavailable");
                assertThat(response.getContentAsString()).doesNotContain("Redis unavailable");
            }
            assertThat(meters.get("ledger.ratelimit.rejected").counter().count()).isZero();
            assertThat(meters.get("ledger.ratelimit.unavailable").counter().count()).isEqualTo(1);
        } finally {
            meters.close();
        }
    }
}
