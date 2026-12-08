package coolparking.booking;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;

final class SpotFinder {

    private final JdbcClient jdbc;

    SpotFinder(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<String> candidates(String original, SpotSpecification specification) {
        return jdbc.sql("""
                SELECT id, max_length_mm, max_width_mm, charging_connector
                FROM parking_spots WHERE id <> :original ORDER BY id
                """).param("original", original).query(SpotFinder::readSpot).list().stream()
                .filter(specification::isSatisfiedBy).map(ParkingSpot::id).toList();
    }

    boolean isAvailable(String candidate, TimeWindow period, SpotSpecification specification) {
        return jdbc.sql("""
                SELECT id, max_length_mm, max_width_mm, charging_connector
                FROM parking_spots spot
                WHERE id = :candidate AND NOT EXISTS (
                    SELECT 1 FROM reservations
                    WHERE spot_id = spot.id AND NOT cancelled
                      AND assignment_period && tstzrange(:start, :end, '[)')
                )
                """).param("candidate", candidate).param("start", period.start().atOffset(ZoneOffset.UTC))
                .param("end", period.end().atOffset(ZoneOffset.UTC))
                .query(SpotFinder::readSpot).optional().filter(specification::isSatisfiedBy).isPresent();
    }

    static ParkingSpot readSpot(ResultSet row, int index) throws SQLException {
        return new ParkingSpot(row.getString("id"), row.getInt("max_length_mm"),
                row.getInt("max_width_mm"), row.getString("charging_connector"));
    }
}
