package coolparking.booking;

import java.math.BigInteger;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import static coolparking.booking.BookingRejected.Reason.INVALID_REQUEST;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

@RestController
@Profile("booking")
class ReservationController {

    private final BookingService booking;

    ReservationController(BookingService booking) {
        this.booking = booking;
    }

    @PostMapping(path = "/reservations", consumes = APPLICATION_JSON_VALUE, produces = APPLICATION_JSON_VALUE)
    ResponseEntity<Confirmation> reserve(@RequestBody JsonNode body) {
        SpotRequest spot;
        TimeWindow period;
        try {
            String id = requiredText(body, "spotId");
            String connector = body.has("chargingConnector") ? requiredText(body, "chargingConnector") : null;
            Vehicle vehicle = new Vehicle(requiredInteger(body, "vehicleLengthMm"),
                    requiredInteger(body, "vehicleWidthMm"));
            spot = new SpotRequest(id, vehicle, connector);
            period = new TimeWindow(
                    OffsetDateTime.parse(requiredText(body, "start")).toInstant(),
                    OffsetDateTime.parse(requiredText(body, "end")).toInstant());
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            throw new BookingRejected(INVALID_REQUEST, invalid);
        }

        return ResponseEntity.status(HttpStatus.CREATED).body(confirmation(booking.reserve(spot, period)));
    }

    @PutMapping(path = "/reservations/{reservationId}/end", consumes = APPLICATION_JSON_VALUE,
            produces = APPLICATION_JSON_VALUE)
    Confirmation extend(@PathVariable("reservationId") String reservationId, @RequestBody JsonNode body) {
        UUID id = parseId(reservationId);
        Instant end;
        try {
            end = OffsetDateTime.parse(requiredText(body, "end")).toInstant();
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            throw new BookingRejected(INVALID_REQUEST, invalid);
        }
        return confirmation(booking.extend(id, end));
    }

    @DeleteMapping("/reservations/{reservationId}")
    ResponseEntity<Void> cancel(@PathVariable("reservationId") String reservationId) {
        booking.cancel(parseId(reservationId));
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(BookingRejected.class)
    ResponseEntity<ErrorResponse> rejected(BookingRejected rejection) {
        int status = switch (rejection.reason()) {
            case INVALID_REQUEST -> 400;
            case SPOT_NOT_FOUND, RESERVATION_NOT_FOUND -> 404;
            case SPOT_INCOMPATIBLE -> 422;
            case RESERVATION_CONFLICT, RESERVATION_EXPIRED, RESERVATION_CANCELLED, RESERVATION_ALREADY_USED -> 409;
        };
        return ResponseEntity.status(status).body(new ErrorResponse(rejection.reason().name().toLowerCase(Locale.ROOT)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> malformedJson() {
        return ResponseEntity.badRequest().body(new ErrorResponse("invalid_request"));
    }

    private static UUID parseId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            throw new BookingRejected(INVALID_REQUEST, invalid);
        }
        throw new BookingRejected(INVALID_REQUEST);
    }

    private static Confirmation confirmation(Reservation reservation) {
        return new Confirmation(reservation.id(), reservation.spot().spotId(),
                reservation.period().start(), reservation.period().end());
    }

    private static String requiredText(JsonNode body, String property) {
        JsonNode value = body.path(property);
        if (!value.isString() || value.stringValue().isBlank()) {
            throw new IllegalArgumentException("Expected a nonblank string for " + property);
        }
        return value.stringValue();
    }

    private static BigInteger requiredInteger(JsonNode body, String property) {
        JsonNode value = body.path(property);
        if (!value.isIntegralNumber()) {
            throw new IllegalArgumentException("Expected an integer for " + property);
        }
        return value.bigIntegerValue();
    }

    record Confirmation(UUID reservationId, String spotId, Instant start, Instant end) {
    }

    record ErrorResponse(String code) {
    }
}
