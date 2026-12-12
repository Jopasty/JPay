package ukma.jpay.payments.web;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;
import ukma.jpay.payments.web.dto.PaymentResponse;
import ukma.jpay.support.TestcontainersConfiguration;

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.stat=OFF"
})
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("demo")
@Import(TestcontainersConfiguration.class)
class PaymentPersistenceIntegrationTest {

    /** The demo payment that Stripe didn't answer and LiqPay took. */
    private static final String FAILOVER = "$[?(@.merchantReference == 'chips-7077')]";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcClient jdbc;

    @Test
    void startsWithDemoDataReturnsDtosInOneQueryAndPreservesPaymentAndWebhookFlow() throws Exception {
        // A payment whose merchant is unknown still has to be in the list.
        jdbc.sql("""
                INSERT INTO payments (id, version, status, amount, currency, provider_id, created_at)
                VALUES (gen_random_uuid(), 0, 'PROCESSING', 5.00, 'EUR', 'stripe', '2026-01-03T12:00:00Z')
                """).update();
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        mockMvc.perform(get("/api/v1/payments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(17))
                // Oldest first, so the payment from above comes before the demo ones.
                .andExpect(jsonPath("$[0].merchant").isEmpty())
                .andExpect(jsonPath("$[0].attempts").isEmpty())
                .andExpect(jsonPath("$[1].merchant.name").value("Nordlys Travel"))
                .andExpect(jsonPath("$[1].provider.name").value("Stripe"))
                .andExpect(jsonPath("$[1].status").value("SUCCEEDED"))
                .andExpect(jsonPath(FAILOVER + ".provider.name").value("LiqPay"))
                .andExpect(jsonPath(FAILOVER + ".attempts[*].provider.name").value(contains("Stripe", "LiqPay")))
                .andExpect(jsonPath(FAILOVER + ".attempts[*].attemptNumber").value(contains(1, 2)));
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);

        var response = mockMvc.perform(post("/api/v1/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId": "10000000-0000-0000-0000-000000000001", "amount": 19.99,
                                 "currency": "USD", "merchantReference": "http-order"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PROCESSING"))
                .andReturn().getResponse().getContentAsString();
        String paymentId = objectMapper.readValue(response, PaymentResponse.class).id().toString();

        mockMvc.perform(post("/api/v1/providers/stripe/webhook-events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId": "integration-event", "paymentId": "%s", "type": "PAYMENT_SUCCEEDED"}
                                """.formatted(paymentId)))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/v1/providers/stripe/webhook-events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId": "integration-event", "paymentId": "%s", "type": "PAYMENT_SUCCEEDED"}
                                """.formatted(paymentId)))
                .andExpect(status().isAccepted());

        mockMvc.perform(get("/api/v1/payments/{id}", paymentId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.merchantReference").value("http-order"));

        mockMvc.perform(get("/api/v1/payments/{id}/attempts", paymentId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].attemptNumber").value(1))
                .andExpect(jsonPath("$[0].result").value("SUCCEEDED"))
                .andExpect(jsonPath("$[0].providerId").value("stripe"));
    }
}
