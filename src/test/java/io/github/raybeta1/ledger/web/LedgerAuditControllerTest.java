package io.github.raybeta1.ledger.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.mockito.ArgumentMatchers;

class LedgerAuditControllerTest {
    @Test
    void acceptsBalancedCumulativePostingTotalsLargerThanOneAccountCanHold() {
        var jdbc = mock(JdbcTemplate.class);
        var total = new BigDecimal("18446744073709551614");
        when(jdbc.query(contains("with balances"), ArgumentMatchers.<RowMapper<LedgerAuditController.CurrencyTotals>>any()))
                .thenReturn(List.of(new LedgerAuditController.CurrencyTotals("USD", BigDecimal.ZERO, total, total)));
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        var report = new LedgerAuditController(jdbc).verify();
        assertThat(report.consistent()).isTrue();
        assertThat(report.totalDebits()).isEqualByComparingTo(total);
        assertThat(report.totalCredits()).isEqualByComparingTo(total);
    }
}
