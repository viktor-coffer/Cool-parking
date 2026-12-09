package coolparking.parking;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import coolparking.billing.BillingService;
import coolparking.billing.BillingService.InvoiceDetails;
import coolparking.billing.BillingService.SessionSummary;
import coolparking.booking.BookingService;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static coolparking.parking.ExitService.Rejected.Reason.EXIT_BEFORE_ENTRY;
import static coolparking.parking.ExitService.Rejected.Reason.SESSION_NOT_FOUND;

@Service
@Profile("booking")
class ExitService {

    private final ParkingSessions sessions;
    private final BookingService booking;
    private final BillingService billing;
    private final Clock clock;
    private final TransactionTemplate transaction;

    ExitService(ParkingSessions sessions, BookingService booking, BillingService billing, Clock clock,
                PlatformTransactionManager transactions) {
        this.sessions = sessions;
        this.booking = booking;
        this.billing = billing;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    Confirmation recordExit(UUID id) {
        return transaction.execute(status -> {
            ParkingSession session = sessions.lockById(id).orElseThrow(() -> new Rejected(SESSION_NOT_FOUND));
            if (session.exitedAt() != null) {
                return new Confirmation(session, session.exitedAt(), billing.invoiceForSession(id), false);
            }
            booking.lockSpotsForParking(session.spotId(), null);
            Instant exitedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            if (exitedAt.isBefore(session.enteredAt())) {
                throw new Rejected(EXIT_BEFORE_ENTRY);
            }
            sessions.close(id, exitedAt);
            InvoiceDetails invoice = billing.issueInvoice(
                    new SessionSummary(id, session.enteredAt(), exitedAt, session.tariffVersionId()));
            return new Confirmation(session, exitedAt, invoice, true);
        });
    }

    record Confirmation(ParkingSession session, Instant exitedAt, InvoiceDetails invoice, boolean created) {
    }

    static final class Rejected extends RuntimeException {
        enum Reason {
            SESSION_NOT_FOUND,
            EXIT_BEFORE_ENTRY
        }

        private final Reason reason;

        Rejected(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }
}
