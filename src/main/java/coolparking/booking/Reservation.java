package coolparking.booking;

import java.util.UUID;

record Reservation(UUID id, SpotRequest spot, TimeWindow period) {
}
