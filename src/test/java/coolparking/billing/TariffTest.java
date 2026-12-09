package coolparking.billing;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class TariffTest {

    @Test
    void proratesHourlyRate() {
        Tariff tariff = new Tariff.HourlyTariff(new BigDecimal("120.00"));
        assertThat(tariff.calculateFee(Instant.parse("2030-01-01T10:00:00Z"),
                Instant.parse("2030-01-01T11:15:00Z"))).isEqualTo(new BigDecimal("150.00"));
    }

    @Test
    void roundsOnlyAtTheEndAndAllowsZeroDuration() {
        Tariff tariff = new Tariff.HourlyTariff(new BigDecimal("1.00"));
        Instant start = Instant.parse("2030-01-01T10:00:00Z");
        assertThat(tariff.calculateFee(start, start)).isEqualTo(new BigDecimal("0.00"));
        assertThat(tariff.calculateFee(start, start.plusSeconds(18).minusNanos(1_000)))
                .isEqualTo(new BigDecimal("0.00"));
        assertThat(tariff.calculateFee(start, start.plusSeconds(18))).isEqualTo(new BigDecimal("0.01"));
        var evening = new Tariff.EveningTariff(new BigDecimal("3.00"), new BigDecimal("2.00"));
        Instant boundary = Instant.parse("2030-01-01T18:00:00Z");
        assertThat(evening.calculateFee(boundary.minusSeconds(6), boundary.plusSeconds(9)))
                .isEqualTo(new BigDecimal("0.01"));
    }

    @ParameterizedTest
    @CsvSource({
            "2030-01-01T17:30:00Z, 2030-01-01T18:00:00Z, 60.00",
            "2030-01-01T18:00:00Z, 2030-01-02T00:00:00Z, 360.00",
            "2030-01-02T00:00:00Z, 2030-01-02T00:30:00Z, 60.00",
            "2030-01-01T17:30:00Z, 2030-01-02T00:30:00Z, 480.00",
            "2030-01-01T17:30:00Z, 2030-01-03T00:30:00Z, 3000.00"
    })
    void proratesDailyEveningWindow(Instant start, Instant end, BigDecimal expected) {
        Tariff tariff = new Tariff.EveningTariff(new BigDecimal("120.00"), new BigDecimal("60.00"));
        assertThat(tariff.calculateFee(start, end)).isEqualTo(expected);
    }
}
