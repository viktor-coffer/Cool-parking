package coolparking.billing;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("booking")
public class BillingService {

    private final JdbcClient jdbc;

    BillingService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public String tariffVersionAt(Instant enteredAt) {
        return jdbc.sql("""
                SELECT id FROM tariff_versions WHERE effective_at <= :enteredAt
                ORDER BY effective_at DESC LIMIT 1
                """).param("enteredAt", enteredAt.atOffset(ZoneOffset.UTC)).query(String.class).single();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public InvoiceDetails issueInvoice(SessionSummary session) {
        Tariff tariff = jdbc.sql("SELECT hourly_rate, evening_rate FROM tariff_versions WHERE id = :id")
                .param("id", session.tariffVersionId())
                .<Tariff>query((row, index) -> {
                    BigDecimal hourlyRate = row.getBigDecimal("hourly_rate");
                    BigDecimal eveningRate = row.getBigDecimal("evening_rate");
                    return eveningRate == null ? new Tariff.HourlyTariff(hourlyRate)
                            : new Tariff.EveningTariff(hourlyRate, eveningRate);
                }).single();
        UUID invoiceId = UUID.randomUUID();
        UUID paymentKey = UUID.randomUUID();
        BigDecimal amount = tariff.calculateFee(session.enteredAt(), session.exitedAt());
        jdbc.sql("INSERT INTO invoices (id, session_id, amount, status) VALUES (:id, :session, :amount, 'UNPAID')")
                .param("id", invoiceId).param("session", session.id()).param("amount", amount).update();
        jdbc.sql("INSERT INTO payments (payment_key, invoice_id, status) VALUES (:key, :invoice, 'PENDING')")
                .param("key", paymentKey).param("invoice", invoiceId).update();
        jdbc.sql("INSERT INTO payment_outbox (payment_key) VALUES (:key)").param("key", paymentKey).update();
        return new InvoiceDetails(invoiceId, amount);
    }

    public InvoiceDetails invoiceForSession(UUID sessionId) {
        return jdbc.sql("SELECT id, amount FROM invoices WHERE session_id = :session")
                .param("session", sessionId)
                .query((row, index) -> new InvoiceDetails(row.getObject("id", UUID.class),
                        row.getBigDecimal("amount"))).single();
    }

    public record SessionSummary(UUID id, Instant enteredAt, Instant exitedAt, String tariffVersionId) {
    }

    public record InvoiceDetails(UUID id, BigDecimal amount) {
        public String currency() {
            return "RUB";
        }
    }
}
