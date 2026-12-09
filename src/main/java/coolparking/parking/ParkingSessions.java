package coolparking.parking;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@Profile("booking")
class ParkingSessions {

    private final JdbcClient jdbc;

    ParkingSessions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<ParkingSession> findByReservation(UUID id) {
        return jdbc.sql("""
                SELECT id, reservation_id, original_spot_id, spot_id, entered_at, tariff_version_id, exited_at
                FROM parking_sessions WHERE reservation_id = :id
                """).param("id", id).query(ParkingSessions::readSession).optional();
    }

    Optional<ParkingSession> lockById(UUID id) {
        return jdbc.sql("""
                SELECT id, reservation_id, original_spot_id, spot_id, entered_at, tariff_version_id, exited_at
                FROM parking_sessions WHERE id = :id FOR NO KEY UPDATE
                """).param("id", id).query(ParkingSessions::readSession).optional();
    }

    private static ParkingSession readSession(ResultSet row, int index) throws SQLException {
        OffsetDateTime exitedAt = row.getObject("exited_at", OffsetDateTime.class);
        return new ParkingSession(row.getObject("id", UUID.class), row.getObject("reservation_id", UUID.class),
                row.getString("original_spot_id"), row.getString("spot_id"),
                row.getObject("entered_at", OffsetDateTime.class).toInstant(),
                row.getString("tariff_version_id"), exitedAt == null ? null : exitedAt.toInstant());
    }

    void close(UUID id, Instant exitedAt) {
        jdbc.sql("UPDATE parking_sessions SET exited_at = :exitedAt WHERE id = :id")
                .param("id", id).param("exitedAt", exitedAt.atOffset(ZoneOffset.UTC)).update();
    }

    Set<String> occupiedSpots(String original, String candidate) {
        List<String> spots = candidate == null ? List.of(original) : List.of(original, candidate);
        return Set.copyOf(jdbc.sql("""
                SELECT spot_id FROM parking_sessions WHERE exited_at IS NULL AND spot_id IN (:spots)
                """).param("spots", spots).query(String.class).list());
    }

    void insert(ParkingSession session) {
        jdbc.sql("""
                INSERT INTO parking_sessions (id, reservation_id, original_spot_id, spot_id, entered_at, tariff_version_id)
                VALUES (:id, :reservationId, :original, :spotId, :enteredAt, :tariffVersionId)
                """).param("id", session.id()).param("reservationId", session.reservationId())
                .param("original", session.originalSpotId()).param("spotId", session.spotId())
                .param("enteredAt", session.enteredAt().atOffset(ZoneOffset.UTC))
                .param("tariffVersionId", session.tariffVersionId()).update();
    }
}
