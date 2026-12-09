package coolparking.booking;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import coolparking.billing.BillingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "parking.payment.dispatch-enabled=false")
@ActiveProfiles("booking")
@Testcontainers
class BookingDatabaseTest {

    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");
    private static final TimeWindow PERIOD = new TimeWindow(NOW, NOW.plusSeconds(3600));

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private BookingService booking;

    @Autowired
    private BillingService billing;

    @Autowired
    private PlatformTransactionManager transactions;

    @AfterEach
    void clearDatabase() {
        jdbc.sql("TRUNCATE payment_outbox, payments, invoices, parking_sessions, reservations, parking_spots").update();
        jdbc.sql("DELETE FROM tariff_versions WHERE id <> 'initial-v1'").update();
    }

    @Test
    void migratesAnEmptyDatabase() {
        assertThat(jdbc.sql("SELECT extname FROM pg_extension WHERE extname = 'btree_gist'")
                .query(String.class).single()).isEqualTo("btree_gist");
        assertThat(jdbc.sql("SELECT count(*) FROM parking_spots").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM reservations").query(Long.class).single()).isZero();
    }

    @Test
    void savesAndReadsReservationAtTheCurrentInstant() {
        addSpot("A");
        SpotRequest spot = new SpotRequest("A", new Vehicle(5000, 2000), "Type2");

        Reservation reservation = booking.reserve(spot, PERIOD);

        assertThat(reservation.id()).isNotNull();
        assertThat(reservation.spot()).isEqualTo(spot);
        assertThat(reservation.period()).isEqualTo(PERIOD);
        assertThat(booking.findReservation(reservation.id())).contains(reservation);
    }

    @Test
    void readsPreviouslySavedReservationAfterItsStart() {
        addSpot("A");
        Instant earlier = NOW.minusSeconds(60);
        BookingService earlierBooking = new BookingService(jdbc, transactions, Clock.fixed(earlier, ZoneOffset.UTC));
        TimeWindow period = new TimeWindow(earlier, NOW.plusSeconds(60));

        Reservation reservation = earlierBooking.reserve(spot("A"), period);

        assertThat(booking.findReservation(reservation.id())).contains(reservation);
    }

    @Test
    void selectsTariffVersionAtItsEffectiveInstant() {
        jdbc.sql("INSERT INTO tariff_versions (id, effective_at, hourly_rate) VALUES ('next-v2', :at, 180)")
                .param("at", OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC)).update();

        assertThat(billing.tariffVersionAt(NOW.minusNanos(1_000))).isEqualTo("initial-v1");
        assertThat(billing.tariffVersionAt(NOW)).isEqualTo("next-v2");
        assertThat(billing.tariffVersionAt(NOW.plusSeconds(1))).isEqualTo("next-v2");
        assertThat(jdbc.sql("SELECT id FROM tariff_versions").query(String.class).list())
                .containsExactlyInAnyOrder("initial-v1", "next-v2");
    }

    @Test
    void extendsOnTheCurrentSpotAfterReassignment() {
        addSpot("A");
        addSpot("B");
        Reservation original = booking.reserve(spot("A"), PERIOD);
        Instant nextStart = PERIOD.end().plusSeconds(60);
        booking.reserve(spot("B"), new TimeWindow(nextStart, nextStart.plusSeconds(60)));
        jdbc.sql("""
                UPDATE reservations SET spot_id = 'B', assignment_start = lower(period), admitted = true
                WHERE id = :id
                """).param("id", original.id()).update();

        Reservation extended = booking.extend(original.id(), nextStart);
        assertThat(extended.spot().spotId()).isEqualTo("B");
        assertThat(extended.period()).isEqualTo(new TimeWindow(PERIOD.start(), nextStart));
        assertThatThrownBy(() -> booking.extend(original.id(), nextStart.plusSeconds(1)))
                .isInstanceOfSatisfying(BookingRejected.class,
                        rejection -> assertThat(rejection.reason()).isEqualTo(BookingRejected.Reason.RESERVATION_CONFLICT));
        assertThat(booking.findReservation(original.id()).orElseThrow().period()).isEqualTo(extended.period());
    }

    @Test
    void rejectsPastStartEvenWhenEndIsInTheFuture() {
        addSpot("A");
        TimeWindow period = new TimeWindow(NOW.minusSeconds(1), NOW.plusSeconds(1));

        assertThatThrownBy(() -> booking.reserve(spot("A"), period))
                .isInstanceOfSatisfying(BookingRejected.class,
                        rejection -> assertThat(rejection.reason()).isEqualTo(BookingRejected.Reason.INVALID_REQUEST));
        assertThat(reservationCount()).isZero();
    }

    @Test
    void acceptsAdjacentIntervalsAndOverlapsAcrossDifferentSpots() {
        addSpot("A");
        addSpot("B");

        booking.reserve(spot("A"), PERIOD);
        booking.reserve(spot("A"), new TimeWindow(PERIOD.end(), PERIOD.end().plusSeconds(3600)));
        booking.reserve(spot("B"), PERIOD);

        assertThat(reservationCount()).isEqualTo(3);
    }

    @Test
    void rejectsOverlapsOnTheSameSpotAndPreservesTheExistingReservation() {
        addSpot("A");
        Reservation existing = booking.reserve(spot("A"), PERIOD);
        TimeWindow overlapping = new TimeWindow(PERIOD.end().minusSeconds(60), PERIOD.end().plusSeconds(1));

        assertThatThrownBy(() -> booking.reserve(spot("A"), overlapping))
                .isInstanceOfSatisfying(BookingRejected.class,
                        rejection -> assertThat(rejection.reason()).isEqualTo(BookingRejected.Reason.RESERVATION_CONFLICT));
        assertThat(reservationCount()).isEqualTo(1);
        assertThat(booking.findReservation(existing.id())).contains(existing);
    }

    @Test
    void commitsExactlyOneOfTwoConcurrentTransactions() throws Exception {
        addSpot("A");
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        List<Future<Object>> attempts = new ArrayList<>();

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            fixtures.synchronizeReservationsForSpot(transactions, "A", () -> {
                attempts.add(workers.submit(this::attemptReservation));
                attempts.add(workers.submit(this::attemptReservation));
            });
            List<Object> outcomes = List.of(attempts.getFirst().get(15, TimeUnit.SECONDS),
                    attempts.getLast().get(15, TimeUnit.SECONDS));

            assertThat(outcomes).contains(BookingRejected.Reason.RESERVATION_CONFLICT)
                    .filteredOn(Reservation.class::isInstance).hasSize(1);
        }
        assertThat(reservationCount()).isEqualTo(1);
    }

    @Test
    void rollsBackFailedCommitAndAcceptsRetry() {
        addSpot("A");
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        fixtures.failAtCommit();
        try {
            assertThatThrownBy(() -> booking.reserve(spot("A"), PERIOD))
                    .isInstanceOf(RuntimeException.class)
                    .isNotInstanceOf(BookingRejected.class)
                    .hasStackTraceContaining("booking_test_reject_commit");
            assertThat(reservationCount()).isZero();
        } finally {
            fixtures.restoreCommits();
        }

        Reservation reservation = booking.reserve(spot("A"), PERIOD);

        assertThat(booking.findReservation(reservation.id())).contains(reservation);
        assertThat(reservationCount()).isEqualTo(1);
    }

    private Object attemptReservation() {
        try {
            return booking.reserve(spot("A"), PERIOD);
        } catch (BookingRejected rejection) {
            return rejection.reason();
        }
    }

    private void addSpot(String id) {
        jdbc.sql("INSERT INTO parking_spots VALUES (:id, 5000, 2000, 'Type2')").param("id", id).update();
    }

    private static SpotRequest spot(String id) {
        return new SpotRequest(id, new Vehicle(4500, 1800), null);
    }

    private long reservationCount() {
        return jdbc.sql("SELECT count(*) FROM reservations").query(Long.class).single();
    }

    @TestConfiguration
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
