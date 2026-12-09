package coolparking.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

interface Tariff {

    BigDecimal calculateFee(Instant start, Instant end);

    record HourlyTariff(BigDecimal rate) implements Tariff {
        @Override
        public BigDecimal calculateFee(Instant start, Instant end) {
            return forSeconds(Duration.between(start, end), rate)
                    .divide(BigDecimal.valueOf(3600), 2, RoundingMode.HALF_UP);
        }
    }

    record EveningTariff(BigDecimal hourlyRate, BigDecimal eveningRate) implements Tariff {
        private static final long EVENING_START_SECONDS = 18 * 3600;
        private static final long EVENING_SECONDS_PER_DAY = 6 * 3600;

        @Override
        public BigDecimal calculateFee(Instant start, Instant end) {
            Duration evening = eveningTimeBefore(end).minus(eveningTimeBefore(start));
            Duration daytime = Duration.between(start, end).minus(evening);
            return forSeconds(daytime, hourlyRate).add(forSeconds(evening, eveningRate))
                    .divide(BigDecimal.valueOf(3600), 2, RoundingMode.HALF_UP);
        }

        private static Duration eveningTimeBefore(Instant time) {
            Instant midnight = time.truncatedTo(ChronoUnit.DAYS);
            long daysSinceEpoch = ChronoUnit.DAYS.between(Instant.EPOCH, midnight);
            Instant eveningStart = midnight.plusSeconds(EVENING_START_SECONDS);
            Duration fullEvenings = Duration.ofSeconds(daysSinceEpoch * EVENING_SECONDS_PER_DAY);
            return time.isAfter(eveningStart) ? fullEvenings.plus(Duration.between(eveningStart, time)) : fullEvenings;
        }
    }

    private static BigDecimal forSeconds(Duration duration, BigDecimal hourlyRate) {
        BigDecimal seconds = BigDecimal.valueOf(duration.getSeconds())
                .add(BigDecimal.valueOf(duration.getNano(), 9));
        return seconds.multiply(hourlyRate);
    }
}
