package coolparking.billing;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Profile("booking")
class SimulatedPaymentProvider implements PaymentGateway {

    enum Mode {
        APPROVE,
        DECLINE,
        LOSE_FIRST_APPROVAL
    }

    private final JdbcClient jdbc;
    private final Mode mode;
    private final TransactionTemplate transaction;

    SimulatedPaymentProvider(JdbcClient jdbc, PlatformTransactionManager transactions,
                             @Value("${parking.payment.simulation:APPROVE}") Mode mode) {
        this.jdbc = jdbc;
        this.mode = mode;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Result charge(BigDecimal amount, UUID paymentKey) {
        Result proposed = mode == Mode.DECLINE ? Result.DECLINED : Result.CONFIRMED;
        boolean created = Boolean.TRUE.equals(transaction.execute(status -> jdbc.sql("""
                INSERT INTO simulated_payment_results (payment_key, amount, result) VALUES (:key, :amount, :result)
                ON CONFLICT (payment_key) DO NOTHING
                """).param("key", paymentKey).param("amount", amount).param("result", proposed.name()).update() == 1));
        if (created) {
            if (mode == Mode.LOSE_FIRST_APPROVAL) {
                throw new ResponseLost();
            }
            return proposed;
        }

        return jdbc.sql("SELECT amount, result FROM simulated_payment_results WHERE payment_key = :key")
                .param("key", paymentKey).query((row, index) -> {
                    if (amount.compareTo(row.getBigDecimal("amount")) != 0) {
                        throw new IllegalArgumentException("Payment key was used with a different amount: " + paymentKey);
                    }
                    return Result.valueOf(row.getString("result"));
                }).single();
    }
}
