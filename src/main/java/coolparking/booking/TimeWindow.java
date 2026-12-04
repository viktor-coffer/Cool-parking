package coolparking.booking;

import java.time.Instant;

record TimeWindow(Instant start, Instant end) {

    private static final Instant FIRST_SUPPORTED = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant LAST_SUPPORTED = Instant.parse("9999-12-31T23:59:59.999999Z");

    TimeWindow {
        if (!isSupported(start) || !isSupported(end) || !start.isBefore(end)) {
            throw new IllegalArgumentException("Invalid reservation interval");
        }
    }

    boolean overlaps(TimeWindow other) {
        return start.isBefore(other.end) && other.start.isBefore(end);
    }

    private static boolean isSupported(Instant boundary) {
        return boundary != null
                && !boundary.isBefore(FIRST_SUPPORTED)
                && !boundary.isAfter(LAST_SUPPORTED)
                && boundary.getNano() % 1_000 == 0;
    }
}
