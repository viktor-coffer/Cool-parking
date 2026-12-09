package coolparking.parking;

import java.math.BigDecimal;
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

@RestController
@Profile("booking")
class ExitController {

    private final ExitService exit;

    ExitController(ExitService exit) {
        this.exit = exit;
    }

    @PostMapping("/parking-sessions/{sessionId}/exit")
    ResponseEntity<?> recordExit(@PathVariable("sessionId") String sessionId) {
        UUID id;
        try {
            id = UUID.fromString(sessionId);
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("code", "invalid_request"));
        }
        if (!id.toString().equalsIgnoreCase(sessionId)) {
            return ResponseEntity.badRequest().body(Map.of("code", "invalid_request"));
        }

        ExitService.Confirmation confirmation = exit.recordExit(id);
        ParkingSession session = confirmation.session();
        var invoice = confirmation.invoice();
        HttpStatus status = confirmation.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(new ExitResponse(session.id(), session.spotId(),
                session.enteredAt(), confirmation.exitedAt(), session.tariffVersionId(),
                invoice.id(), invoice.amount(), invoice.currency()));
    }

    @ExceptionHandler(ExitService.Rejected.class)
    ResponseEntity<Map<String, String>> rejected(ExitService.Rejected failure) {
        HttpStatus status = switch (failure.reason()) {
            case SESSION_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case EXIT_BEFORE_ENTRY -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(Map.of("code", failure.reason().name().toLowerCase(Locale.ROOT)));
    }

    record ExitResponse(UUID sessionId, String spotId, Instant enteredAt, Instant exitedAt, String tariffVersionId,
                        UUID invoiceId, BigDecimal amount, String currency) {
    }
}
