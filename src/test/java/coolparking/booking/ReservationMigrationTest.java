package coolparking.booking;

import java.math.BigDecimal;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class ReservationMigrationTest {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void preservesExistingReservationAndExcludesOnlyUncancelledReservations() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword());
        var jdbc = JdbcClient.create(dataSource);
        Flyway.configure().dataSource(dataSource).target("1").load().migrate();
        jdbc.sql("INSERT INTO parking_spots VALUES ('A', 5000, 2000, NULL)").update();
        UUID existing = UUID.randomUUID();
        UUID replacement = UUID.randomUUID();
        insertReservation(jdbc, existing);

        Flyway.configure().dataSource(dataSource).target("2").load().migrate();

        assertThat(jdbc.sql("SELECT cancelled FROM reservations WHERE id = :id")
                .param("id", existing).query(Boolean.class).single()).isFalse();
        assertThatThrownBy(() -> insertReservation(jdbc, replacement))
                .rootCause().isInstanceOfSatisfying(PSQLException.class, failure -> {
                    assertThat(failure.getSQLState()).isEqualTo("23P01");
                    assertThat(failure.getServerErrorMessage().getConstraint())
                            .isEqualTo("reservations_spot_period_exclusion");
                });

        assertThat(jdbc.sql("UPDATE reservations SET cancelled = true WHERE id = :id")
                .param("id", existing).update()).isEqualTo(1);
        insertReservation(jdbc, replacement);

        assertThat(jdbc.sql("SELECT id FROM reservations").query(UUID.class).list())
                .containsExactlyInAnyOrder(existing, replacement);
        assertThat(jdbc.sql("SELECT id FROM reservations WHERE NOT cancelled").query(UUID.class).single())
                .isEqualTo(replacement);

        Flyway.configure().dataSource(dataSource).target("3").load().migrate();

        assertThat(jdbc.sql("SELECT id FROM reservations WHERE NOT admitted AND assignment_start IS NULL")
                .query(UUID.class).list()).containsExactlyInAnyOrder(existing, replacement);
        assertThat(jdbc.sql("SELECT id FROM reservations WHERE cancelled").query(UUID.class).single())
                .isEqualTo(existing);
        jdbc.sql("INSERT INTO parking_spots VALUES ('C', 5000, 2000, NULL)").update();
        UUID expired = UUID.randomUUID();
        insertReservation(jdbc, expired, "C", "10:00", "10:15");
        assertThatThrownBy(() -> moveReservation(jdbc, replacement, "11:00"))
                .rootCause().isInstanceOfSatisfying(PSQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("23514"));
        moveReservation(jdbc, replacement, "10:15");
        insertReservation(jdbc, UUID.randomUUID(), "C", "11:00", "12:00");
        assertThatThrownBy(() -> insertReservation(jdbc, UUID.randomUUID(), "C", "10:14", "10:16"))
                .rootCause().isInstanceOfSatisfying(PSQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("23P01"));

        insertSession(jdbc, replacement, "C");
        assertThatThrownBy(() -> insertSession(jdbc, replacement, "A"))
                .rootCause().isInstanceOfSatisfying(PSQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("23505"));
        assertThatThrownBy(() -> insertSession(jdbc, expired, "C"))
                .rootCause().isInstanceOfSatisfying(PSQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("23505"));
        jdbc.sql("UPDATE parking_sessions SET exited_at = entered_at").update();
        insertSession(jdbc, expired, "C");

        Flyway.configure().dataSource(dataSource).load().migrate();

        assertThat(jdbc.sql("""
                SELECT t.hourly_rate FROM parking_sessions s JOIN tariff_versions t ON s.tariff_version_id = t.id
                WHERE s.reservation_id = :reservation AND s.exited_at IS NULL AND t.id = 'initial-v1'
                """).param("reservation", expired).query(BigDecimal.class).single())
                .isEqualByComparingTo("120.00");
        assertThatThrownBy(() -> jdbc.sql("UPDATE tariff_versions SET hourly_rate = 180 WHERE id = 'initial-v1'")
                .update()).rootCause().isInstanceOfSatisfying(PSQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("23514"));
    }

    private static void insertReservation(JdbcClient jdbc, UUID id) {
        insertReservation(jdbc, id, "A", "10:00", "11:00");
    }

    private static void insertReservation(JdbcClient jdbc, UUID id, String spot, String start, String end) {
        jdbc.sql("""
                INSERT INTO reservations (id, spot_id, period, vehicle_length_mm, vehicle_width_mm)
                VALUES (:id, :spot, tstzrange(CAST(:start AS timestamptz), CAST(:end AS timestamptz), '[)'), 4500, 1800)
                """).param("id", id).param("spot", spot)
                .param("start", "2030-01-01T" + start + ":00Z").param("end", "2030-01-01T" + end + ":00Z").update();
    }

    private static void moveReservation(JdbcClient jdbc, UUID id, String start) {
        jdbc.sql("""
                UPDATE reservations SET spot_id = 'C', admitted = true,
                    assignment_start = CAST(:start AS timestamptz) WHERE id = :id
                """).param("id", id).param("start", "2030-01-01T" + start + ":00Z").update();
    }

    private static void insertSession(JdbcClient jdbc, UUID reservation, String spot) {
        jdbc.sql("""
                INSERT INTO parking_sessions (id, reservation_id, original_spot_id, spot_id, entered_at, tariff_version_id)
                VALUES (:id, :reservation, 'A', :spot, '2030-01-01T10:15:00Z', 'initial-v1')
                """).param("id", UUID.randomUUID()).param("reservation", reservation).param("spot", spot).update();
    }
}
