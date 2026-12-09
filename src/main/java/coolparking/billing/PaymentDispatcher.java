package coolparking.billing;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Profile("booking")
class PaymentDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentDispatcher.class);

    private final JdbcClient jdbc;
    private final PaymentGateway gateway;
    private final TransactionTemplate transaction;

    PaymentDispatcher(JdbcClient jdbc, PaymentGateway gateway, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.gateway = gateway;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Scheduled(fixedDelay = 1000)
    void dispatchPending() {
        Optional<Delivery> claimed = transaction.execute(status -> claim());
        if (claimed.isEmpty()) {
            return;
        }
        Delivery delivery = claimed.orElseThrow();
        PaymentGateway.Result result;
        try {
            result = gateway.charge(delivery.amount(), delivery.paymentKey());
        } catch (PaymentGateway.ResponseLost failure) {
            LOG.warn("Payment response lost for key {}; delivery will be retried", delivery.paymentKey());
            return;
        }
        transaction.executeWithoutResult(status -> complete(delivery, result));
    }

    private Optional<Delivery> claim() {
        Optional<Delivery> ready = jdbc.sql("""
                SELECT o.payment_key, p.invoice_id, i.amount
                FROM payment_outbox o
                JOIN payments p ON p.payment_key = o.payment_key
                JOIN invoices i ON i.id = p.invoice_id
                WHERE o.processed_at IS NULL AND o.next_attempt_at <= CURRENT_TIMESTAMP
                ORDER BY o.next_attempt_at, o.payment_key LIMIT 1
                FOR UPDATE OF o SKIP LOCKED
                """).query((row, index) -> new Delivery(row.getObject("payment_key", UUID.class),
                        row.getObject("invoice_id", UUID.class), row.getBigDecimal("amount"))).optional();
        ready.ifPresent(delivery -> jdbc.sql("""
                UPDATE payment_outbox SET next_attempt_at = CURRENT_TIMESTAMP + INTERVAL '5 seconds'
                WHERE payment_key = :key
                """).param("key", delivery.paymentKey()).update());
        return ready;
    }

    private void complete(Delivery delivery, PaymentGateway.Result result) {
        int completed = jdbc.sql("""
                UPDATE payment_outbox SET processed_at = CURRENT_TIMESTAMP
                WHERE payment_key = :key AND processed_at IS NULL
                """).param("key", delivery.paymentKey()).update();
        if (completed == 0) {
            return;
        }
        jdbc.sql("UPDATE payments SET status = :result WHERE payment_key = :key")
                .param("result", result.name()).param("key", delivery.paymentKey()).update();
        if (result == PaymentGateway.Result.CONFIRMED) {
            jdbc.sql("UPDATE invoices SET status = 'PAID' WHERE id = :id").param("id", delivery.invoiceId()).update();
        }
    }

    private record Delivery(UUID paymentKey, UUID invoiceId, BigDecimal amount) {
    }
}
