package coolparking.booking;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.postgresql.util.PSQLException;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static coolparking.booking.BookingRejected.Reason.INVALID_REQUEST;
import static coolparking.booking.BookingRejected.Reason.RESERVATION_CANCELLED;
import static coolparking.booking.BookingRejected.Reason.RESERVATION_CONFLICT;
import static coolparking.booking.BookingRejected.Reason.RESERVATION_EXPIRED;
import static coolparking.booking.BookingRejected.Reason.RESERVATION_NOT_FOUND;
import static coolparking.booking.BookingRejected.Reason.SPOT_INCOMPATIBLE;
import static coolparking.booking.BookingRejected.Reason.SPOT_NOT_FOUND;

@Service
@Profile("booking")
class BookingService {

    private static final String PERIOD_EXCLUSION = "reservations_spot_period_exclusion";

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;

    BookingService(JdbcClient jdbc, PlatformTransactionManager transactions, Clock clock) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    Reservation reserve(SpotRequest spot, TimeWindow period) {
        if (period.start().isBefore(clock.instant())) {
            throw new BookingRejected(INVALID_REQUEST);
        }

        return writeReservation(() -> saveReservation(spot, period));
    }

    Reservation extend(UUID id, Instant end) {
        if (!TimeWindow.isSupported(end)) {
            throw new BookingRejected(INVALID_REQUEST);
        }

        return writeReservation(() -> {
            Reservation reservation = lockReservation(id);
            if (reservation.cancelled()) {
                throw new BookingRejected(RESERVATION_CANCELLED);
            }
            requireUnexpired(reservation);
            Instant currentEnd = reservation.period().end();
            if (end.isBefore(currentEnd)) {
                throw new BookingRejected(INVALID_REQUEST);
            }
            if (end.equals(currentEnd)) {
                return reservation;
            }

            jdbc.sql("""
                    UPDATE reservations SET period = tstzrange(lower(period), :end, '[)') WHERE id = :id
                    """)
                    .param("id", id)
                    .param("end", end.atOffset(ZoneOffset.UTC))
                    .update();
            return new Reservation(id, reservation.spot(), new TimeWindow(reservation.period().start(), end));
        });
    }

    void cancel(UUID id) {
        transaction.executeWithoutResult(status -> {
            Reservation reservation = lockReservation(id);
            if (reservation.cancelled()) {
                return;
            }
            requireUnexpired(reservation);
            jdbc.sql("UPDATE reservations SET cancelled = true WHERE id = :id").param("id", id).update();
        });
    }

    private Reservation writeReservation(Supplier<Reservation> write) {
        try {
            return transaction.execute(status -> write.get());
        } catch (RuntimeException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof PSQLException postgres
                        && "23P01".equals(postgres.getSQLState())
                        && postgres.getServerErrorMessage() != null
                        && PERIOD_EXCLUSION.equals(postgres.getServerErrorMessage().getConstraint())) {
                    throw new BookingRejected(RESERVATION_CONFLICT, failure);
                }
            }
            throw failure;
        }
    }

    Optional<Reservation> findReservation(UUID id) {
        return jdbc.sql("""
                SELECT spot_id, lower(period) AS starts_at, upper(period) AS ends_at,
                       vehicle_length_mm, vehicle_width_mm, charging_connector, cancelled
                FROM reservations WHERE id = :id
                """)
                .param("id", id)
                .query((row, index) -> new Reservation(id,
                        new SpotRequest(row.getString("spot_id"),
                                new Vehicle(row.getInt("vehicle_length_mm"), row.getInt("vehicle_width_mm")),
                                row.getString("charging_connector")),
                        new TimeWindow(row.getObject("starts_at", OffsetDateTime.class).toInstant(),
                                row.getObject("ends_at", OffsetDateTime.class).toInstant()),
                        row.getBoolean("cancelled")))
                .optional();
    }

    private Reservation lockReservation(UUID id) {
        String spotId = jdbc.sql("SELECT spot_id FROM reservations WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new BookingRejected(RESERVATION_NOT_FOUND));
        lockSpot(spotId);
        return findReservation(id).orElseThrow(() -> new BookingRejected(RESERVATION_NOT_FOUND));
    }

    private void requireUnexpired(Reservation reservation) {
        if (!clock.instant().isBefore(reservation.period().end())) {
            throw new BookingRejected(RESERVATION_EXPIRED);
        }
    }

    private ParkingSpot lockSpot(String spotId) {
        // Serialize writes for this spot before the exclusion check can deadlock.
        return jdbc.sql("""
                SELECT id, max_length_mm, max_width_mm, charging_connector
                FROM parking_spots WHERE id = :id
                FOR NO KEY UPDATE
                """)
                .param("id", spotId)
                .query((row, index) -> new ParkingSpot(row.getString("id"), row.getInt("max_length_mm"),
                        row.getInt("max_width_mm"), row.getString("charging_connector")))
                .optional()
                .orElseThrow(() -> new BookingRejected(SPOT_NOT_FOUND));
    }

    private Reservation saveReservation(SpotRequest spot, TimeWindow period) {
        // PostgreSQL text cannot contain NUL, so this identifier cannot occur in the catalog.
        if (spot.spotId().indexOf(0) >= 0) {
            throw new BookingRejected(SPOT_NOT_FOUND);
        }
        ParkingSpot parkingSpot = lockSpot(spot.spotId());
        SpotSpecification specification = new VehicleSizeSpecification(spot.vehicle());
        if (spot.chargingConnector() != null) {
            specification = specification.and(new ChargingConnectorSpecification(spot.chargingConnector()));
        }
        if (!specification.isSatisfiedBy(parkingSpot)) {
            throw new BookingRejected(SPOT_INCOMPATIBLE);
        }

        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO reservations (id, spot_id, period, vehicle_length_mm, vehicle_width_mm, charging_connector)
                VALUES (:id, :spotId, tstzrange(:start, :end, '[)'), :length, :width, :connector)
                """)
                .param("id", id)
                .param("spotId", spot.spotId())
                .param("start", period.start().atOffset(ZoneOffset.UTC))
                .param("end", period.end().atOffset(ZoneOffset.UTC))
                .param("length", spot.vehicle().lengthMm().intValueExact())
                .param("width", spot.vehicle().widthMm().intValueExact())
                .param("connector", spot.chargingConnector())
                .update();
        return new Reservation(id, spot, period);
    }
}
