package coolparking.parking;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static coolparking.parking.EntryRejected.Reason.INVALID_REQUEST;

@RestController
@Profile("booking")
class EntryController {

    private final EntryService entry;

    EntryController(EntryService entry) {
        this.entry = entry;
    }

    @PostMapping("/reservations/{reservationId}/entry")
    ResponseEntity<EntryResponse> admit(@PathVariable("reservationId") String reservationId) {
        EntryService.Confirmation confirmation = entry.admitVehicle(parseId(reservationId));
        ParkingSession session = confirmation.session();
        HttpStatus status = confirmation.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(new EntryResponse(session.id(), session.reservationId(),
                session.spotId(), session.originalSpotId(), session.enteredAt(), session.tariffVersionId(),
                session.assignmentReason()));
    }

    @ExceptionHandler(EntryRejected.class)
    ResponseEntity<Map<String, String>> rejected(EntryRejected failure) {
        String code = failure.reason().name().toLowerCase(Locale.ROOT);
        Map<String, String> body = failure.originalSpotId() == null ? Map.of("code", code)
                : Map.of("code", code, "originalSpotId", failure.originalSpotId());
        return ResponseEntity.status(failure.reason().status()).body(body);
    }

    private static UUID parseId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            throw new EntryRejected(INVALID_REQUEST);
        }
        throw new EntryRejected(INVALID_REQUEST);
    }

    record EntryResponse(UUID sessionId, UUID reservationId, String spotId, String originalSpotId,
                         Instant enteredAt, String tariffVersionId, String assignmentReason) {
    }
}
