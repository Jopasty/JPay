package ukma.jpay.integration;

import jakarta.validation.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.TransactionSystemException;
import ukma.jpay.payments.error.DuplicateProviderException;
import ukma.jpay.payments.error.UnsupportedCurrencyException;
import ukma.jpay.payments.service.MerchantService;
import ukma.jpay.payments.service.PaymentService;
import ukma.jpay.payments.service.ProviderService;
import ukma.jpay.support.AuthTokens;
import ukma.jpay.support.IntegrationTest;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Exercises the audited services directly and asserts on the rows written to the {@code audit_log} table.
 * No {@code @Transactional} on the class: each service call must commit (or roll back) on its own so the test
 * sees the real audit behaviour, including that audit rows survive a rolled-back business operation.
 */
@IntegrationTest
class AuditLogIT {

    @Autowired
    private ProviderService providers;
    @Autowired
    private MerchantService merchants;
    @Autowired
    private PaymentService payments;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcClient jdbc;

    @BeforeEach
    void cleanAuditLog() {
        // The Spring context (and its database) is shared with the other *IT classes, which also write audit
        // rows. Start each test from an empty table so the assertions below see only their own rows.
        jdbc.sql("DELETE FROM audit_log").update();
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void successfulOperationIsAudited() {
        String id = uniqueId();

        providers.create(id, "Audit OK", 5);

        Map<String, Object> row = auditRow("PROVIDER_CREATE");
        assertThat(row.get("username")).isEqualTo("admin");
        assertThat(row.get("method_name")).isEqualTo("ProviderServiceImpl.create");
        assertThat((String) row.get("arguments")).contains(id).contains("Audit OK");
        assertThat((String) row.get("result")).isNotNull().contains(id);
        assertThat(row.get("exception_thrown")).isEqualTo(false);
        assertThat(row.get("exception_type")).isNull();
        assertThat(row.get("occurred_at")).isNotNull();
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void businessRuleViolationIsAuditedAndExceptionIsNotMasked() {
        // "stripe" is seeded by data.sql, so a second create is a duplicate.
        assertThatThrownBy(() -> providers.create("stripe", "Again", 1))
                .isInstanceOf(DuplicateProviderException.class)
                .hasMessageContaining("stripe");

        Map<String, Object> row = auditRow("PROVIDER_CREATE");
        assertThat(row.get("exception_thrown")).isEqualTo(true);
        assertThat(row.get("exception_type")).isEqualTo(DuplicateProviderException.class.getName());
        assertThat((String) row.get("exception_message")).contains("stripe");
        assertThat(row.get("result")).isNull();
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void failingTransactionalOperationRollsBackBusinessDataButKeepsAuditRow() {
        UUID merchantId = merchants
                .create("Audit Shop", uniqueId() + "@shop.test", "USD", List.of("stripe"))
                .id();

        // stripe supports USD/EUR only, so JPY has no provider for this merchant.
        assertThatThrownBy(() -> payments.create(merchantId, new BigDecimal("12.50"), "JPY", "order-audit"))
                .isInstanceOf(UnsupportedCurrencyException.class);

        // Business data rolled back: no payment stored for the merchant.
        Long paymentCount = jdbc.sql("SELECT count(*) FROM payments WHERE merchant_id = ?")
                .param(merchantId).query(Long.class).single();
        assertThat(paymentCount).isZero();

        // Audit row for the failed attempt survived in its own transaction.
        Map<String, Object> row = auditRow("PAYMENT_CREATE");
        assertThat(row.get("exception_thrown")).isEqualTo(true);
        assertThat(row.get("exception_type")).isEqualTo(UnsupportedCurrencyException.class.getName());
        assertThat((String) row.get("arguments")).contains("JPY");
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void validationErrorIsAuditedAndExceptionIsNotMasked() {
        // Blank name and priority 0 violate @NotBlank / @Min(1) on PaymentProviderEntity.
        assertThatThrownBy(() -> providers.create(uniqueId(), "", 0))
                .isInstanceOf(TransactionSystemException.class)
                .hasRootCauseInstanceOf(ConstraintViolationException.class);

        Map<String, Object> row = auditRow("PROVIDER_CREATE");
        assertThat(row.get("exception_thrown")).isEqualTo(true);
        assertThat(row.get("exception_type")).isEqualTo(TransactionSystemException.class.getName());
        assertThat(row.get("result")).isNull();
    }

    @Test
    @WithAnonymousUser
    void callWithoutAuthenticatedUserIsAuditedAsAnonymous() {
        providers.create(uniqueId(), "Anon Created", 2);

        Map<String, Object> row = auditRow("PROVIDER_CREATE");
        assertThat(row.get("username")).isEqualTo("anonymous");
    }

    @Test
    void duplicateProviderOverHttpStillReturns409AndIsAudited() throws Exception {
        String token = AuthTokens.bearer(mockMvc, "admin", "admin123");

        mockMvc.perform(post("/api/v1/providers")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"id": "stripe", "name": "Again", "priority": 1}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:jpay:problem:duplicate-provider"));

        Map<String, Object> row = auditRow("PROVIDER_CREATE");
        assertThat(row.get("username")).isEqualTo("admin");
        assertThat(row.get("exception_thrown")).isEqualTo(true);
        assertThat(row.get("exception_type")).isEqualTo(DuplicateProviderException.class.getName());
    }

    private Map<String, Object> auditRow(String action) {
        return jdbc.sql("SELECT * FROM audit_log WHERE action = ? ORDER BY id DESC")
                .param(action)
                .query()
                .singleRow();
    }

    private static String uniqueId() {
        return "audit-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
