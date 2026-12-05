package coolparking.booking;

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

        Flyway.configure().dataSource(dataSource).load().migrate();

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
    }

    private static void insertReservation(JdbcClient jdbc, UUID id) {
        jdbc.sql("""
                INSERT INTO reservations (id, spot_id, period, vehicle_length_mm, vehicle_width_mm)
                VALUES (:id, 'A', tstzrange('2030-01-01 10:00:00+00', '2030-01-01 11:00:00+00', '[)'), 4500, 1800)
                """).param("id", id).update();
    }
}
