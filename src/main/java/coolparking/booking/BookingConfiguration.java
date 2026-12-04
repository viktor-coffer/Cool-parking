package coolparking.booking;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("booking")
class BookingConfiguration {

    @Bean
    Clock bookingClock() {
        return Clock.systemUTC();
    }
}
