package coolparking.booking;

import java.time.OffsetDateTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class TimeWindowTest {

    @ParameterizedTest
    @CsvSource({
        "2030-01-01T10:00Z, 2030-01-01T10:00Z",
        "2030-01-01T10:01Z, 2030-01-01T10:00Z",
        "2030-01-01T13:00+03:00, 2030-01-01T10:00Z",
        "2030-01-01T10:00:00.000000001Z, 2030-01-01T11:00Z",
        "2030-01-01T10:00Z, 2030-01-01T11:00:00.000000001Z",
        "0001-01-01T00:00+01:00, 2030-01-01T11:00Z",
        "2030-01-01T10:00Z, 9999-12-31T23:59-01:00"
    })
    void rejectsInvalidBoundaries(String start, String end) {
        assertThatIllegalArgumentException().isThrownBy(() -> window(start, end));
    }

    @Test
    void acceptsMicrosecondsAndUtcYearLimits() {
        TimeWindow period = window("0001-01-01T01:00+01:00", "9999-12-31T23:59:59.999999Z");

        assertThat(period.start().toString()).isEqualTo("0001-01-01T00:00:00Z");
        assertThat(period.end().toString()).isEqualTo("9999-12-31T23:59:59.999999Z");
    }

    @Test
    void comparesHalfOpenIntervalsByInstant() {
        TimeWindow first = window("2030-01-01T10:00Z", "2030-01-01T11:00Z");
        TimeWindow adjacent = window("2030-01-01T14:00+03:00", "2030-01-01T15:00+03:00");
        TimeWindow overlapping = window("2030-01-01T10:59Z", "2030-01-01T11:30Z");

        assertThat(first.overlaps(adjacent)).isFalse();
        assertThat(adjacent.overlaps(first)).isFalse();
        assertThat(first.overlaps(overlapping)).isTrue();
        assertThat(overlapping.overlaps(first)).isTrue();
    }

    private static TimeWindow window(String start, String end) {
        return new TimeWindow(OffsetDateTime.parse(start).toInstant(), OffsetDateTime.parse(end).toInstant());
    }
}
