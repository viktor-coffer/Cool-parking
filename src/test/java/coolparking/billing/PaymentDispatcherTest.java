package coolparking.billing;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "parking.payment.dispatch-enabled=false")
@ActiveProfiles("booking")
@Testcontainers
class PaymentDispatcherTest {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private BillingService billing;

    @Autowired
    private PlatformTransactionManager transactions;

    private UUID invoiceId;
    private UUID paymentKey;

    @BeforeEach
    void issueInvoice() {
        UUID reservation = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        jdbc.sql("INSERT INTO parking_spots VALUES ('A', 5000, 2000, NULL)").update();
        jdbc.sql("""
                INSERT INTO reservations (id, spot_id, period, vehicle_length_mm, vehicle_width_mm, admitted)
                VALUES (:id, 'A', '[2030-01-01 10:00:00+00,2030-01-01 11:00:00+00)', 4500, 1800, true)
                """).param("id", reservation).update();
        invoiceId = new TransactionTemplate(transactions).execute(status -> {
            jdbc.sql("""
                    INSERT INTO parking_sessions
                        (id, reservation_id, original_spot_id, spot_id, entered_at, exited_at, tariff_version_id)
                    VALUES (:id, :reservation, 'A', 'A', '2030-01-01 10:00:00+00', '2030-01-01 11:00:00+00', 'initial-v1')
                    """).param("id", session).param("reservation", reservation).update();
            return billing.issueInvoice(new BillingService.SessionSummary(session,
                    Instant.parse("2030-01-01T10:00:00Z"), Instant.parse("2030-01-01T11:00:00Z"), "initial-v1")).id();
        });
        paymentKey = jdbc.sql("SELECT payment_key FROM payments WHERE invoice_id = :id")
                .param("id", invoiceId).query(UUID.class).single();
    }

    @AfterEach
    void clearDatabase() {
        jdbc.sql("""
                TRUNCATE payment_outbox, payments, invoices, parking_sessions, reservations, parking_spots,
                    simulated_payment_results
                """).update();
    }

    @Test
    void retriesWithTheSameAmountAndKeyAfterRestartAndLostResponse() {
        List<Charge> calls = new ArrayList<>();
        dispatcher(SimulatedPaymentProvider.Mode.LOSE_FIRST_APPROVAL, calls).dispatchPending();

        assertLocalResult("PENDING", "UNPAID", false);
        assertProviderResult("CONFIRMED");
        PaymentDispatcher restarted = dispatcher(SimulatedPaymentProvider.Mode.LOSE_FIRST_APPROVAL, calls);
        restarted.dispatchPending();
        assertThat(calls).containsExactly(new Charge(paymentKey, new BigDecimal("120.00")));

        expireClaim();
        restarted.dispatchPending();

        Charge expected = new Charge(paymentKey, new BigDecimal("120.00"));
        assertThat(calls).containsExactly(expected, expected);
        assertProviderResult("CONFIRMED");
        assertLocalResult("CONFIRMED", "PAID", true);
    }

    @Test
    void recordsExplicitDeclineAndStopsDelivery() {
        List<Charge> calls = new ArrayList<>();
        PaymentDispatcher dispatcher = dispatcher(SimulatedPaymentProvider.Mode.DECLINE, calls);

        dispatcher.dispatchPending();
        expireClaim();
        dispatcher.dispatchPending();

        assertThat(calls).containsExactly(new Charge(paymentKey, new BigDecimal("120.00")));
        assertProviderResult("DECLINED");
        assertLocalResult("DECLINED", "UNPAID", true);
    }

    @Test
    void rollsBackLocalConfirmationAndAppliesTheSameProviderResultOnRetry() {
        List<Charge> calls = new ArrayList<>();
        PaymentDispatcher dispatcher = dispatcher(SimulatedPaymentProvider.Mode.APPROVE, calls);
        jdbc.sql("""
                CREATE FUNCTION reject_test_payment_completion() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'Test payment completion failure';
                END;
                $$;
                """).update();
        jdbc.sql("""
                CREATE CONSTRAINT TRIGGER reject_test_payment_completion AFTER UPDATE ON payment_outbox
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.processed_at IS NOT NULL)
                EXECUTE FUNCTION reject_test_payment_completion()
                """).update();
        try {
            assertThatThrownBy(dispatcher::dispatchPending).hasStackTraceContaining("Test payment completion failure");
            assertLocalResult("PENDING", "UNPAID", false);
            assertProviderResult("CONFIRMED");
        } finally {
            jdbc.sql("DROP TRIGGER reject_test_payment_completion ON payment_outbox").update();
            jdbc.sql("DROP FUNCTION reject_test_payment_completion()").update();
        }

        expireClaim();
        dispatcher.dispatchPending();
        Charge expected = new Charge(paymentKey, new BigDecimal("120.00"));
        assertThat(calls).containsExactly(expected, expected);
        assertProviderResult("CONFIRMED");
        assertLocalResult("CONFIRMED", "PAID", true);
    }

    private PaymentDispatcher dispatcher(SimulatedPaymentProvider.Mode mode, List<Charge> calls) {
        var provider = new SimulatedPaymentProvider(jdbc, transactions, mode);
        PaymentGateway gateway = (amount, key) -> {
            calls.add(new Charge(key, amount));
            return provider.charge(amount, key);
        };
        return new PaymentDispatcher(jdbc, gateway, transactions);
    }

    private void expireClaim() {
        jdbc.sql("UPDATE payment_outbox SET next_attempt_at = CURRENT_TIMESTAMP WHERE payment_key = :key")
                .param("key", paymentKey).update();
    }

    private void assertLocalResult(String payment, String invoice, boolean processed) {
        assertThat(jdbc.sql("""
                SELECT p.status AS payment_status, i.status AS invoice_status, o.processed_at IS NOT NULL AS processed
                FROM invoices i JOIN payments p ON i.id = p.invoice_id
                JOIN payment_outbox o ON o.payment_key = p.payment_key
                WHERE i.id = :invoice AND p.payment_key = :key
                """).param("invoice", invoiceId).param("key", paymentKey)
                .query((row, index) -> new LocalResult(row.getString("payment_status"),
                        row.getString("invoice_status"), row.getBoolean("processed"))).single())
                .isEqualTo(new LocalResult(payment, invoice, processed));
    }

    private void assertProviderResult(String result) {
        assertThat(jdbc.sql("SELECT payment_key, amount, result FROM simulated_payment_results")
                .query((row, index) -> new ProviderResult(row.getObject("payment_key", UUID.class),
                        row.getBigDecimal("amount"), row.getString("result"))).list())
                .containsExactly(new ProviderResult(paymentKey, new BigDecimal("120.00"), result));
    }

    private record Charge(UUID key, BigDecimal amount) {
    }

    private record LocalResult(String payment, String invoice, boolean processed) {
    }

    private record ProviderResult(UUID key, BigDecimal amount, String result) {
    }
}
