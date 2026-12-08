package coolparking.booking;

import java.util.UUID;

record Reservation(UUID id, SpotRequest spot, TimeWindow period, boolean cancelled, boolean admitted) {

    Reservation(UUID id, SpotRequest spot, TimeWindow period, boolean cancelled) {
        this(id, spot, period, cancelled, false);
    }

    Reservation(UUID id, SpotRequest spot, TimeWindow period) {
        this(id, spot, period, false);
    }
}
