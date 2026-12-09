package coolparking.billing;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@Profile("booking")
@ConditionalOnProperty(name = "parking.payment.dispatch-enabled", matchIfMissing = true)
@EnableScheduling
class PaymentScheduling {
}
