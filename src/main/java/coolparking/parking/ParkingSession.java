package coolparking.parking;

import java.time.Instant;
import java.util.UUID;

record ParkingSession(UUID id, UUID reservationId, String originalSpotId, String spotId, Instant enteredAt,
                      String tariffVersionId, Instant exitedAt) {

    String assignmentReason() {
        return originalSpotId.equals(spotId) ? "reserved_spot_available" : "reserved_spot_occupied";
    }
}
