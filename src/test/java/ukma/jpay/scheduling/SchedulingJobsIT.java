package ukma.jpay.scheduling;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import ukma.jpay.support.IntegrationTest;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class SchedulingJobsIT {

    @Autowired
    private PaymentReportJob paymentReportJob;
    @Autowired
    private StalePaymentMonitorJob stalePaymentMonitorJob;
    @Autowired
    private AuditLogRetentionJob auditLogRetentionJob;
    @Autowired
    private JdbcClient jdbc;

    @Test
    void paymentReportSummarisesByStatus() {
        insertPayment("PROCESSING", OffsetDateTime.now(ZoneOffset.UTC).minusHours(2));
        insertPayment("REFUNDED", OffsetDateTime.now(ZoneOffset.UTC).minusHours(2));

        assertThat(paymentReportJob.buildReport().split(", "))
                .contains("PROCESSING=" + paymentsIn("PROCESSING"), "REFUNDED=" + paymentsIn("REFUNDED"));
    }

    @Test
    void staleMonitorCountsOnlyProcessingPaymentsPastThreshold() {
        long baseline = stalePaymentMonitorJob.countStale();

        // Default threshold is 30 minutes: an old PROCESSING payment counts, a fresh one does not.
        insertPayment("PROCESSING", OffsetDateTime.now(ZoneOffset.UTC).minusHours(1));
        assertThat(stalePaymentMonitorJob.countStale()).isEqualTo(baseline + 1);

        insertPayment("PROCESSING", OffsetDateTime.now(ZoneOffset.UTC));
        assertThat(stalePaymentMonitorJob.countStale()).isEqualTo(baseline + 1);
    }

    @Test
    void auditRetentionDeletesOnlyOldEntries() {
        jdbc.sql("DELETE FROM audit_log").update();
        insertAudit(OffsetDateTime.now(ZoneOffset.UTC).minusDays(60));  // older than 30d retention
        insertAudit(OffsetDateTime.now(ZoneOffset.UTC).minusDays(1));   // recent

        int removed = auditLogRetentionJob.purgeOlderThanRetention();

        assertThat(removed).isEqualTo(1);
        Long remaining = jdbc.sql("SELECT count(*) FROM audit_log").query(Long.class).single();
        assertThat(remaining).isEqualTo(1);
    }

    private void insertPayment(String status, OffsetDateTime createdAt) {
        jdbc.sql("""
                INSERT INTO payments (id, version, status, amount, currency, merchant_reference, provider_id, created_at)
                VALUES (?, 0, ?, ?, 'USD', ?, 'stripe', ?)
                """)
                .param(UUID.randomUUID())
                .param(status)
                .param(new BigDecimal("10.00"))
                .param("sched-" + UUID.randomUUID())
                .param(createdAt)
                .update();
    }

    private long paymentsIn(String status) {
        return jdbc.sql("SELECT count(*) FROM payments WHERE status = ?").param(status).query(Long.class).single();
    }

    private void insertAudit(OffsetDateTime occurredAt) {
        jdbc.sql("""
                INSERT INTO audit_log (occurred_at, duration_ms, username, action, method_name, exception_thrown)
                VALUES (?, 1, 'tester', 'TEST', 'SchedulingJobsIT.insertAudit', false)
                """)
                .param(occurredAt)
                .update();
    }
}
