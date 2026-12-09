package coolparking.billing;

import java.math.BigDecimal;
import java.util.UUID;

interface PaymentGateway {

    Result charge(BigDecimal amount, UUID paymentKey);

    enum Result {
        CONFIRMED,
        DECLINED
    }

    final class ResponseLost extends RuntimeException {
        ResponseLost() {
            super("Payment provider response was lost");
        }
    }
}
