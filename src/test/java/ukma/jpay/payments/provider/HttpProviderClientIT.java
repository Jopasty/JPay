package ukma.jpay.payments.provider;

import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ukma.jpay.payments.domain.Payment;
import ukma.jpay.payments.domain.TransactionStatus;
import ukma.jpay.payments.error.ProviderRejectedException;
import ukma.jpay.payments.error.ProviderTimeoutException;
import ukma.jpay.payments.error.ProviderUnavailableException;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpProviderClientIT {

    /**
     * Only a slow provider should ever hit the read timeout. The first request of a run also loads and warms up the
     * HTTP client and WireMock, which takes over 300 ms on a busy CI runner, so the other tests wait much longer.
     */
    private static final Duration PATIENT = Duration.ofSeconds(30);
    private static final Duration IMPATIENT = Duration.ofMillis(300);

    @RegisterExtension
    static WireMockExtension provider = WireMockExtension.newInstance()
            .options(options().dynamicPort())
            .build();

    private final UUID paymentId = UUID.randomUUID();
    private final Payment payment = new Payment(paymentId, TransactionStatus.INITIATED,
            new BigDecimal("12.34"), "USD", "ref-1", "stripe", Instant.now());

    @Test
    void successfulResponseSendsPaymentAsJson() {
        provider.stubFor(post(urlEqualTo("/v1/payments")).willReturn(aResponse().withStatus(200)));

        assertThatCode(() -> client(provider.baseUrl()).submit(payment)).doesNotThrowAnyException();

        provider.verify(1, postRequestedFor(urlEqualTo("/v1/payments"))
                .withHeader("Content-Type", equalTo("application/json"))
                .withRequestBody(equalToJson("""
                        {"paymentId": "%s", "amount": 12.34, "currency": "USD", "merchantReference": "ref-1"}
                        """.formatted(paymentId))));
    }

    @Test
    void createdResponseCountsAsSuccess() {
        provider.stubFor(post(urlEqualTo("/v1/payments")).willReturn(aResponse().withStatus(201)));

        assertThatCode(() -> client(provider.baseUrl()).submit(payment)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 502, 503})
    void serverErrorBecomesProviderUnavailable(int status) {
        provider.stubFor(post(urlEqualTo("/v1/payments")).willReturn(aResponse().withStatus(status)));

        assertThatThrownBy(() -> client(provider.baseUrl()).submit(payment))
                .isInstanceOf(ProviderUnavailableException.class)
                .hasMessageContaining("stripe")
                .hasMessageContaining("HTTP " + status);
    }

    @Test
    void clientErrorBecomesProviderRejected() {
        provider.stubFor(post(urlEqualTo("/v1/payments")).willReturn(aResponse().withStatus(402)));

        assertThatThrownBy(() -> client(provider.baseUrl()).submit(payment))
                .isInstanceOf(ProviderRejectedException.class)
                .hasMessageContaining("402");
    }

    @Test
    void slowResponseBecomesProviderTimeout() {
        // The answer would be a success, so a timeout can only come from the configured read timeout.
        provider.stubFor(post(urlEqualTo("/v1/payments"))
                .willReturn(aResponse().withStatus(200).withFixedDelay(2000)));

        assertThatThrownBy(() -> client(provider.baseUrl(), IMPATIENT).submit(payment))
                .isInstanceOf(ProviderTimeoutException.class);
    }

    @Test
    void connectionResetBecomesProviderUnavailable() {
        provider.stubFor(post(urlEqualTo("/v1/payments"))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> client(provider.baseUrl()).submit(payment))
                .isInstanceOf(ProviderUnavailableException.class);
    }

    @Test
    void unreachableHostBecomesProviderUnavailable() throws IOException {
        assertThatThrownBy(() -> client("http://localhost:" + freePort()).submit(payment))
                .isInstanceOf(ProviderUnavailableException.class);
    }

    @Test
    void supportsOnlyItsOwnCurrencies() {
        HttpProviderClient client = client(provider.baseUrl());

        assertThat(client.providerId()).isEqualTo("stripe");
        assertThat(client.supports("USD")).isTrue();
        assertThat(client.supports("EUR")).isTrue();
        assertThat(client.supports("UAH")).isFalse();
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static HttpProviderClient client(String baseUrl) {
        return client(baseUrl, PATIENT);
    }

    private static HttpProviderClient client(String baseUrl, Duration readTimeout) {
        var endpoint = new ProviderHttpProperties.Endpoint("http", baseUrl, PATIENT, readTimeout);
        return new StripeHttpProviderClient(ProviderHttpConfig.restClient(endpoint));
    }
}
