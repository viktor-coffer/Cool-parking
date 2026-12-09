package coolparking.parking;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import coolparking.billing.BillingService;
import coolparking.booking.BookingService;
import coolparking.booking.BookingService.EntryReservation;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static coolparking.parking.EntryRejected.Reason.NO_REPLACEMENT_AVAILABLE;
import static coolparking.parking.EntryRejected.Reason.RESERVATION_CANCELLED;
import static coolparking.parking.EntryRejected.Reason.RESERVATION_EXPIRED;
import static coolparking.parking.EntryRejected.Reason.RESERVATION_NOT_FOUND;
import static coolparking.parking.EntryRejected.Reason.RESERVATION_NOT_STARTED;

@Service
@Profile("booking")
class EntryService {

    private final BookingService booking;
    private final BillingService billing;
    private final ParkingSessions sessions;
    private final Clock clock;
    private final TransactionTemplate transaction;

    EntryService(BookingService booking, BillingService billing, ParkingSessions sessions, Clock clock,
                 PlatformTransactionManager transactions) {
        this.booking = booking;
        this.billing = billing;
        this.sessions = sessions;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    Confirmation admitVehicle(UUID id) {
        Attempt first = attempt(id, null);
        if (first instanceof Confirmation confirmation) {
            return confirmation;
        }
        Search search = (Search) first;
        for (String candidate : search.candidates()) {
            if (attempt(id, candidate) instanceof Confirmation confirmation) {
                return confirmation;
            }
        }
        throw new EntryRejected(NO_REPLACEMENT_AVAILABLE, search.originalSpotId());
    }

    private Attempt attempt(UUID id, String candidate) {
        return transaction.execute(status -> {
            EntryReservation reservation = booking.lockForEntry(id)
                    .orElseThrow(() -> new EntryRejected(RESERVATION_NOT_FOUND));
            Optional<ParkingSession> previous = sessions.findByReservation(id);
            if (previous.isPresent()) {
                return new Confirmation(previous.orElseThrow(), false);
            }
            booking.lockSpotsForParking(reservation.spotId(), candidate);
            Instant enteredAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            requireActive(reservation, enteredAt);
            Set<String> occupied = sessions.occupiedSpots(reservation.spotId(), candidate);
            Optional<String> assignment = booking.assignForEntry(reservation, occupied, candidate, enteredAt);
            if (assignment.isEmpty()) {
                List<String> candidates = candidate == null ? booking.replacementCandidates(reservation) : List.of();
                return new Search(reservation.spotId(), candidates);
            }

            ParkingSession session = new ParkingSession(UUID.randomUUID(), id, reservation.spotId(),
                    assignment.orElseThrow(), enteredAt, billing.tariffVersionAt(enteredAt), null);
            sessions.insert(session);
            return new Confirmation(session, true);
        });
    }

    private static void requireActive(EntryReservation reservation, Instant enteredAt) {
        if (reservation.cancelled()) {
            throw new EntryRejected(RESERVATION_CANCELLED);
        }
        if (enteredAt.isBefore(reservation.start())) {
            throw new EntryRejected(RESERVATION_NOT_STARTED);
        }
        if (!enteredAt.isBefore(reservation.end())) {
            throw new EntryRejected(RESERVATION_EXPIRED);
        }
    }

    private sealed interface Attempt permits Confirmation, Search {
    }

    record Confirmation(ParkingSession session, boolean created) implements Attempt {
    }

    private record Search(String originalSpotId, List<String> candidates) implements Attempt {
    }
}
