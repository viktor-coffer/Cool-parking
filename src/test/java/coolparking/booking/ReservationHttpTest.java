package coolparking.booking;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import coolparking.CoolParkingApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

@Testcontainers
@SpringBootTest(webEnvironment = RANDOM_PORT, properties = "server.address=127.0.0.1")
@ActiveProfiles("booking")
@DirtiesContext
class ReservationHttpTest {

    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");
    private static final String VALID_REQUEST = """
            {
                "spotId": "A",
                "start": "2030-01-01T13:00:00+03:00",
                "end": "2030-01-01T14:00:00.123456+03:00",
                "vehicleLengthMm": 5000,
                "vehicleWidthMm": 2000,
                "chargingConnector": "Type2"
            }
            """;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private BookingService booking;

    @Autowired
    private PlatformTransactionManager transactions;

    @MockitoBean
    private Clock clock;

    @BeforeEach
    void seedSpots() {
        when(clock.instant()).thenReturn(NOW);
        jdbc.sql("INSERT INTO parking_spots VALUES ('A', 5000, 2000, 'Type2'), ('B', 5000, 2000, NULL)").update();
    }

    @AfterEach
    void clearDatabase() {
        jdbc.sql("""
                TRUNCATE payment_outbox, payments, invoices, parking_sessions, reservations, parking_spots,
                    simulated_payment_results
                """).update();
        jdbc.sql("DELETE FROM tariff_versions WHERE id <> 'initial-v1'").update();
    }

    @Test
    void confirmsAndPersistsReservationAtTheCurrentInstant() throws Exception {
        HttpResponse<String> response = post(VALID_REQUEST);

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode body = JSON.readTree(response.body());
        UUID reservationId = UUID.fromString(body.get("reservationId").stringValue());
        assertThat(body.size()).isEqualTo(4);
        assertThat(body.get("spotId").stringValue()).isEqualTo("A");
        assertThat(body.get("start").stringValue()).isEqualTo("2030-01-01T10:00:00Z");
        assertThat(body.get("end").stringValue()).isEqualTo("2030-01-01T11:00:00.123456Z");

        TimeWindow period = new TimeWindow(Instant.parse("2030-01-01T10:00:00Z"),
                Instant.parse("2030-01-01T11:00:00.123456Z"));
        assertThat(booking.findReservation(reservationId)).contains(
                new Reservation(reservationId, new SpotRequest("A", new Vehicle(5000, 2000), "Type2"), period));
        assertThat(reservationCount()).isEqualTo(1);
    }

    @Test
    void acceptsRequestWithoutCharging() throws Exception {
        String request = VALID_REQUEST.replace(",\n    \"chargingConnector\": \"Type2\"", "")
                .replace("\"A\"", "\"B\"");

        assertThat(post(request).statusCode()).isEqualTo(201);
        assertThat(reservationCount()).isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void rejectsMalformedRequestsAndInvalidValues(String request) throws Exception {
        assertError(post(request), 400, "invalid_request");

        assertThat(reservationCount()).isZero();
    }

    static Stream<String> invalidRequests() {
        return Stream.of(
                "{",
                "[]",
                "{}",
                VALID_REQUEST + "{}",
                VALID_REQUEST.replace("\"spotId\": \"A\",", ""),
                VALID_REQUEST.replace("\"A\"", "null"),
                VALID_REQUEST.replace("\"A\"", "42"),
                VALID_REQUEST.replace("\"A\"", "\" \""),
                VALID_REQUEST.replace("5000", "\"5000\""),
                VALID_REQUEST.replace("5000", "5000.0"),
                VALID_REQUEST.replace("5000", "0"),
                VALID_REQUEST.replace("2000", "-1"),
                VALID_REQUEST.replace("\"Type2\"", "null"),
                VALID_REQUEST.replace("\"Type2\"", "true"),
                VALID_REQUEST.replace("\"Type2\"", "\"\""),
                VALID_REQUEST.replace("2030-01-01T13:00:00+03:00", "2030-01-01T13:00:00"),
                VALID_REQUEST.replace("2030-01-01T14:00:00.123456+03:00", "2030-01-01T10:00:00Z"),
                VALID_REQUEST.replace("2030-01-01T14:00:00.123456+03:00", "2030-01-01T09:00:00Z"),
                VALID_REQUEST.replace("2030-01-01T13:00:00+03:00", "0001-01-01T00:00:00+01:00"),
                VALID_REQUEST.replace("2030-01-01T14:00:00.123456+03:00", "9999-12-31T23:59:59-01:00"),
                VALID_REQUEST.replace(".123456", ".1234567"));
    }

    @Test
    void rejectsPastStartWithFutureEnd() throws Exception {
        assertError(post(VALID_REQUEST.replace("13:00:00", "12:59:59")), 400, "invalid_request");

        assertThat(reservationCount()).isZero();
    }

    @Test
    void rejectsUnknownSpot() throws Exception {
        assertError(post(VALID_REQUEST.replace("\"A\"", "\"missing\"")), 404, "spot_not_found");

        assertThat(reservationCount()).isZero();
    }

    @Test
    void rejectsIncompatibleDimensionsAndConnector() throws Exception {
        assertError(post(VALID_REQUEST.replace("5000", "5001")), 422, "spot_incompatible");
        assertError(post(VALID_REQUEST.replace("2000", "3000000000")), 422, "spot_incompatible");
        assertError(post(VALID_REQUEST.replace("\"Type2\"", "\"type2\"")), 422, "spot_incompatible");

        assertThat(reservationCount()).isZero();
    }

    @Test
    void rejectsAnOverlapAndARetryAfterSuccessfulCreation() throws Exception {
        HttpResponse<String> created = post(VALID_REQUEST);
        assertThat(created.statusCode()).isEqualTo(201);
        UUID id = UUID.fromString(JSON.readTree(created.body()).get("reservationId").stringValue());

        String overlap = VALID_REQUEST.replace("13:00:00", "13:59:00").replace("14:00:00", "14:30:00");
        assertError(post(overlap), 409, "reservation_conflict");
        assertError(post(VALID_REQUEST), 409, "reservation_conflict");

        assertThat(reservationCount()).isEqualTo(1);
        assertThat(booking.findReservation(id)).isPresent();
    }

    @Test
    void extendsToTheStartOfTheNextReservationAndPreservesOriginalData() throws Exception {
        Reservation original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T11:00:00Z");
        Reservation next = seedReservation("2030-01-01T11:15:00Z", "2030-01-01T12:00:00Z");
        Instant end = Instant.parse("2030-01-01T11:15:00Z");

        JsonNode confirmation = assertExtended(extend(original.id(), "2030-01-01T14:15:00+03:00"), original, end);

        assertThat(booking.findReservation(original.id())).contains(new Reservation(original.id(), original.spot(),
                new TimeWindow(original.period().start(), end)));
        assertThat(booking.findReservation(next.id())).contains(next);
        assertThat(reservationCount()).isEqualTo(2);
        String version = reservationVersion(original.id());
        assertThat(assertExtended(extend(original.id(), "2030-01-01T06:15:00-05:00"), original, end))
                .isEqualTo(confirmation);
        assertThat(reservationVersion(original.id())).isEqualTo(version);
    }

    @Test
    void extendsAfterScheduledStart() throws Exception {
        Reservation original = seedReservation("2030-01-01T09:00:00Z", "2030-01-01T11:00:00Z");

        assertExtended(extend(original.id(), "2030-01-01T11:15:00Z"), original,
                Instant.parse("2030-01-01T11:15:00Z"));
    }

    @Test
    void rejectsShorteningAndInvalidExtensionRequests() throws Exception {
        Reservation original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T11:00:00Z");

        assertError(extend(original.id(), "2030-01-01T10:30:00Z"), 400, "invalid_request");
        for (String invalid : List.of("{", "{}", "{\"end\":42}", "{\"end\":null}", "{\"end\":\"invalid\"}",
                "{\"end\":\"2030-01-01T11:15:00\"}", "{\"end\":\"2030-01-01T11:15:00.1234567Z\"}",
                "{\"end\":\"9999-12-31T23:59:59-01:00\"}")) {
            assertError(putEnd(original.id().toString(), invalid), 400, "invalid_request");
        }
        assertError(putEnd("1-1-1-1-1", "{\"end\":\"2030-01-01T11:15:00Z\"}"), 400, "invalid_request");
        assertError(putEnd(UUID.randomUUID().toString(), "{}"), 400, "invalid_request");
        assertThat(booking.findReservation(original.id())).contains(original);
    }

    @Test
    void rejectsExtensionForUnknownOrExpiredReservation() throws Exception {
        Reservation expired = seedReservation("2030-01-01T09:00:00Z", "2030-01-01T10:00:00Z");
        String end = "2030-01-01T11:15:00Z";

        assertError(extend(UUID.randomUUID(), end), 404, "reservation_not_found");
        assertError(extend(expired.id(), end), 409, "reservation_expired");
        assertThat(booking.findReservation(expired.id())).contains(expired);
    }

    @Test
    void cancelsBeforeStartFreesTheIntervalAndAcceptsRetryAfterTheEnd() throws Exception {
        Reservation original = seedReservation("2030-01-01T10:15:00Z", "2030-01-01T11:00:00.123456Z");

        assertCancelled(cancel(original.id().toString()));
        assertThat(booking.findReservation(original.id())).contains(
                new Reservation(original.id(), original.spot(), original.period(), true));
        String version = reservationVersion(original.id());
        HttpResponse<String> replacement = post(VALID_REQUEST.replace("13:00:00", "13:15:00"));
        assertThat(replacement.statusCode()).isEqualTo(201);
        UUID replacementId = UUID.fromString(JSON.readTree(replacement.body()).get("reservationId").stringValue());
        assertThat(replacementId).isNotEqualTo(original.id());

        when(clock.instant()).thenReturn(original.period().end().plusSeconds(1));
        assertCancelled(cancel(original.id().toString()));
        assertError(extend(original.id(), "2030-01-01T11:15:00Z"), 409, "reservation_cancelled");
        assertThat(reservationVersion(original.id())).isEqualTo(version);
        assertThat(booking.findReservation(replacementId)).contains(
                new Reservation(replacementId, original.spot(), original.period()));
        assertThat(reservationCount()).isEqualTo(2);
    }

    @Test
    void cancelsAfterScheduledStart() throws Exception {
        Reservation original = seedReservation("2030-01-01T09:00:00Z", "2030-01-01T11:00:00Z");

        assertCancelled(cancel(original.id().toString()));
        assertError(extend(original.id(), "2030-01-01T11:15:00Z"), 409, "reservation_cancelled");
        assertThat(booking.findReservation(original.id())).contains(
                new Reservation(original.id(), original.spot(), original.period(), true));
    }

    @Test
    void rejectsCancellationForInvalidUnknownOrExpiredId() throws Exception {
        Reservation expired = seedReservation("2030-01-01T09:00:00Z", "2030-01-01T10:00:00Z");

        assertError(cancel("not-a-uuid"), 400, "invalid_request");
        assertError(cancel(UUID.randomUUID().toString()), 404, "reservation_not_found");
        assertError(cancel(expired.id().toString()), 409, "reservation_expired");
        assertThat(booking.findReservation(expired.id())).contains(expired);
    }

    @Test
    void retriesConflictingExtensionAfterCancellingTheNextReservation() throws Exception {
        UUID firstId = assertCreated(post(VALID_REQUEST.replace(".123456", "")));
        UUID nextId = assertCreated(post(VALID_REQUEST.replace("13:00:00", "14:00:00")
                .replace("14:00:00.123456", "15:00:00")));
        Reservation first = booking.findReservation(firstId).orElseThrow();
        String extendedEnd = "2030-01-01T11:15:00Z";

        assertError(extend(firstId, extendedEnd), 409, "reservation_conflict");
        assertThat(booking.findReservation(firstId).orElseThrow().period().end())
                .isEqualTo(Instant.parse("2030-01-01T11:00:00Z"));

        assertCancelled(cancel(nextId.toString()));
        Instant end = Instant.parse(extendedEnd);
        assertExtended(extend(firstId, extendedEnd), first, end);
        assertThat(booking.findReservation(firstId)).contains(new Reservation(firstId, first.spot(),
                new TimeWindow(first.period().start(), end)));
    }

    @Test
    void rollsBackExtensionWhenCommitFailsAndAcceptsRetry() throws Exception {
        Reservation original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T11:00:00Z");
        String extendedEnd = "2030-01-01T11:15:00Z";
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        fixtures.failAtCommit();
        try {
            assertStorageFailure(extend(original.id(), extendedEnd));
            assertThat(booking.findReservation(original.id())).contains(original);
            assertError(post(VALID_REQUEST), 409, "reservation_conflict");
        } finally {
            fixtures.restoreCommits();
        }

        Instant end = Instant.parse(extendedEnd);
        assertExtended(extend(original.id(), extendedEnd), original, end);
        assertThat(booking.findReservation(original.id())).contains(new Reservation(original.id(), original.spot(),
                new TimeWindow(original.period().start(), end)));
    }

    @Test
    void rollsBackCancellationWhenCommitFailsAndAcceptsRetry() throws Exception {
        Reservation original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T11:00:00Z");
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        fixtures.failAtCommit();
        try {
            assertStorageFailure(cancel(original.id().toString()));
            assertThat(booking.findReservation(original.id())).contains(original);
            assertError(post(VALID_REQUEST), 409, "reservation_conflict");
        } finally {
            fixtures.restoreCommits();
        }

        assertCancelled(cancel(original.id().toString()));
        assertThat(booking.findReservation(original.id())).contains(
                new Reservation(original.id(), original.spot(), original.period(), true));
        assertCreated(post(VALID_REQUEST));
    }

    @Test
    void reportsDatabaseConflictForOneOfTwoConcurrentRequests() throws Exception {
        List<HttpResponse<String>> responses = race(() -> post(VALID_REQUEST), () -> post(VALID_REQUEST));

        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
        for (HttpResponse<String> response : responses) {
            if (response.statusCode() == 409) {
                assertError(response, 409, "reservation_conflict");
            } else {
                assertThat(booking.findReservation(assertCreated(response))).isPresent();
            }
        }
        assertThat(reservationCount()).isEqualTo(1);
    }

    @Test
    void serializesCreationAndExtensionForTheSameSpot() throws Exception {
        Reservation original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T11:00:00Z");
        String extendedEnd = "2030-01-01T11:15:00Z";
        String adjacent = VALID_REQUEST.replace("13:00:00", "14:00:00").replace("14:00:00.123456", "15:00:00");

        List<HttpResponse<String>> responses = race(() -> extend(original.id(), extendedEnd), () -> post(adjacent));
        HttpResponse<String> extension = responses.getFirst();
        HttpResponse<String> creation = responses.getLast();

        if (extension.statusCode() == 200) {
            Instant end = Instant.parse(extendedEnd);
            assertExtended(extension, original, end);
            assertError(creation, 409, "reservation_conflict");
            assertThat(booking.findReservation(original.id())).contains(new Reservation(original.id(), original.spot(),
                    new TimeWindow(original.period().start(), end)));
            assertThat(reservationCount()).isEqualTo(1);
        } else {
            assertError(extension, 409, "reservation_conflict");
            UUID nextId = assertCreated(creation);
            assertThat(booking.findReservation(original.id())).contains(original);
            assertThat(booking.findReservation(nextId)).contains(new Reservation(nextId, original.spot(),
                    new TimeWindow(original.period().end(), Instant.parse("2030-01-01T12:00:00Z"))));
            assertThat(reservationCount()).isEqualTo(2);
        }
    }

    @Test
    void serializesExtensionAndCancellationAndFreesTheInterval() throws Exception {
        Reservation original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T11:00:00Z");
        String extendedEnd = "2030-01-01T11:15:00Z";

        List<HttpResponse<String>> responses = race(() -> extend(original.id(), extendedEnd),
                () -> cancel(original.id().toString()));
        HttpResponse<String> extension = responses.getFirst();

        assertCancelled(responses.getLast());
        Instant savedEnd;
        if (extension.statusCode() == 200) {
            savedEnd = Instant.parse(extendedEnd);
            assertExtended(extension, original, savedEnd);
        } else {
            assertError(extension, 409, "reservation_cancelled");
            savedEnd = original.period().end();
        }
        assertThat(booking.findReservation(original.id())).contains(new Reservation(original.id(), original.spot(),
                new TimeWindow(original.period().start(), savedEnd), true));
        assertThat(reservationCount()).isEqualTo(1);
        assertCreated(post(VALID_REQUEST.replace("14:00:00.123456", "14:15:00")));
    }

    @Test
    void reportsServerErrorWithoutReservationIdWhenCommitFails() throws Exception {
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        fixtures.failAtCommit();
        try {
            assertStorageFailure(post(VALID_REQUEST));
            assertThat(reservationCount()).isZero();
        } finally {
            fixtures.restoreCommits();
        }

        assertThat(post(VALID_REQUEST).statusCode()).isEqualTo(201);
        assertThat(reservationCount()).isEqualTo(1);
    }

    @Test
    void registersEntryOnTheOriginalSpotAtTheScheduledStart() throws Exception {
        UUID id = assertCreated(post(VALID_REQUEST));

        JsonNode body = assertEntered(enter(id), id, "A", "A");
        assertThat(body.get("enteredAt").stringValue()).isEqualTo(NOW.toString());
        assertThat(body.get("tariffVersionId").stringValue()).isEqualTo("initial-v1");
        assertThat(body.get("assignmentReason").stringValue()).isEqualTo("reserved_spot_available");
        assertThat(jdbc.sql("""
                SELECT id, spot_id, original_spot_id, entered_at, tariff_version_id FROM parking_sessions
                WHERE reservation_id = :id AND exited_at IS NULL
                """).param("id", id).query((row, index) -> List.of(row.getObject("id").toString(),
                        row.getString("spot_id"), row.getString("original_spot_id"),
                        row.getObject("entered_at", OffsetDateTime.class).toInstant().toString(),
                        row.getString("tariff_version_id"))).single())
                .containsExactly(body.get("sessionId").stringValue(), "A", "A", NOW.toString(), "initial-v1");
    }

    @Test
    void rejectsInvalidUnknownEarlyExpiredAndCancelledEntry() throws Exception {
        Reservation active = seedReservation("2030-01-01T10:15:00Z", "2030-01-01T11:00:00Z");
        assertError(enter("1-1-1-1-1"), 400, "invalid_request");
        assertError(enter(UUID.randomUUID()), 404, "reservation_not_found");
        assertError(enter(active.id()), 409, "reservation_not_started");
        when(clock.instant()).thenReturn(active.period().end());
        assertError(enter(active.id()), 409, "reservation_expired");
        when(clock.instant()).thenReturn(NOW);
        assertCancelled(cancel(active.id().toString()));
        assertError(enter(active.id()), 409, "reservation_cancelled");
        assertThat(sessionCount()).isZero();
    }

    @Test
    void repeatsOriginalConfirmationAfterExpiryAndTariffChange() throws Exception {
        UUID id = assertCreated(post(VALID_REQUEST));
        JsonNode original = assertEntered(enter(id), id, "A", "A");
        Instant afterEnd = NOW.plusSeconds(7200);
        when(clock.instant()).thenReturn(afterEnd);
        jdbc.sql("INSERT INTO tariff_versions (id, effective_at, hourly_rate) VALUES ('next-v2', :at, 180)")
                .param("at", afterEnd.atOffset(ZoneOffset.UTC)).update();

        HttpResponse<String> repeat = enter(id);
        assertThat(repeat.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(repeat.body())).isEqualTo(original);
        assertThat(sessionCount()).isEqualTo(1);
    }

    @Test
    void createsExactlyOneSessionForConcurrentRequestsForOneReservation() throws Exception {
        UUID id = assertCreated(post(VALID_REQUEST));
        List<HttpResponse<String>> responses = race(() -> enter(id), () -> enter(id));

        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 201);
        assertThat(JSON.readTree(responses.getFirst().body())).isEqualTo(JSON.readTree(responses.getLast().body()));
        assertThat(sessionCount()).isEqualTo(1);
    }

    @Test
    void exitsAfterReservationEndUsingTariffAtEntryAndReleasesTheSpot() throws Exception {
        UUID reservation = assertCreated(post(VALID_REQUEST));
        String session = assertEntered(enter(reservation), reservation, "A", "A").get("sessionId").stringValue();
        Reservation next = seedReservation("2030-01-01T11:01:00Z", "2030-01-01T12:00:00Z");
        jdbc.sql("""
                INSERT INTO tariff_versions (id, effective_at, hourly_rate) VALUES ('next-v2', :at, 180)
                """).param("at", NOW.plusSeconds(60).atOffset(ZoneOffset.UTC)).update();
        Instant exitTime = NOW.plusSeconds(4500).plusNanos(123_456_789);
        when(clock.instant()).thenReturn(exitTime);

        HttpResponse<String> response = recordExit(session);
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isEqualTo(201);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.size()).isEqualTo(8);
        assertThat(body.get("sessionId").stringValue()).isEqualTo(session);
        assertThat(body.get("spotId").stringValue()).isEqualTo("A");
        assertThat(body.get("enteredAt").stringValue()).isEqualTo(NOW.toString());
        assertThat(body.get("exitedAt").stringValue()).isEqualTo("2030-01-01T11:15:00.123456Z");
        assertThat(body.get("tariffVersionId").stringValue()).isEqualTo("initial-v1");
        assertThat(body.get("amount").decimalValue()).isEqualByComparingTo("150.00");
        assertThat(body.get("currency").stringValue()).isEqualTo("RUB");
        UUID invoiceId = UUID.fromString(body.get("invoiceId").stringValue());
        assertThat(jdbc.sql("SELECT session_id FROM invoices WHERE id = :id")
                .param("id", invoiceId).query(UUID.class).single()).isEqualTo(UUID.fromString(session));
        assertThat(jdbc.sql("SELECT exited_at FROM parking_sessions WHERE id = :id")
                .param("id", UUID.fromString(session)).query(OffsetDateTime.class).single().toInstant().toString())
                .isEqualTo("2030-01-01T11:15:00.123456Z");
        assertThat(booking.findReservation(reservation).orElseThrow().period().end())
                .isEqualTo(Instant.parse("2030-01-01T11:00:00.123456Z"));
        assertEntered(enter(next.id()), next.id(), "A", "A");
    }

    @Test
    void usesTheSavedEveningTariffAcrossMidnight() throws Exception {
        Instant start = Instant.parse("2030-01-01T17:30:00Z");
        jdbc.sql("""
                INSERT INTO tariff_versions (id, effective_at, hourly_rate, evening_rate)
                VALUES ('evening-v1', :at, 120, 60)
                """).param("at", start.atOffset(ZoneOffset.UTC)).update();
        when(clock.instant()).thenReturn(start);
        Reservation reservation = seedReservation(start.toString(), "2030-01-01T19:00:00Z");
        String session = assertEntered(enter(reservation.id()), reservation.id(), "A", "A")
                .get("sessionId").stringValue();
        when(clock.instant()).thenReturn(Instant.parse("2030-01-02T00:30:00Z"));

        HttpResponse<String> response = recordExit(session);
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(JSON.readTree(response.body()).get("amount").decimalValue()).isEqualByComparingTo("480.00");
    }

    @Test
    void rejectsInvalidUnknownAndPrematureExit() throws Exception {
        UUID reservation = assertCreated(post(VALID_REQUEST));
        String session = assertEntered(enter(reservation), reservation, "A", "A").get("sessionId").stringValue();
        assertError(recordExit("1-1-1-1-1"), 400, "invalid_request");
        assertError(recordExit(UUID.randomUUID().toString()), 404, "session_not_found");
        when(clock.instant()).thenReturn(NOW.minusNanos(1000));
        assertError(recordExit(session), 409, "exit_before_entry");
        assertThat(jdbc.sql("SELECT count(*) FROM parking_sessions WHERE exited_at IS NULL")
                .query(Long.class).single()).isEqualTo(1);
        assertBillingRecordCounts(0);
    }

    @Test
    void replaysConcurrentExitAndPreservesTheConfirmationAfterPayment() throws Exception {
        UUID reservation = assertCreated(post(VALID_REQUEST));
        String session = assertEntered(enter(reservation), reservation, "A", "A").get("sessionId").stringValue();
        when(clock.instant()).thenReturn(NOW.plusSeconds(1800));
        List<HttpResponse<String>> responses = race(() -> recordExit(session), () -> recordExit(session));

        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 201);
        assertThat(responses.getFirst().body()).isEqualTo(responses.getLast().body());
        assertBillingRecordCounts(1);
        Instant deadline = Instant.now().plusSeconds(10);
        int processed;
        do {
            processed = jdbc.sql("""
                    SELECT count(*) FROM payment_outbox o JOIN payments p USING (payment_key)
                    JOIN invoices i ON i.id = p.invoice_id
                    JOIN simulated_payment_results s ON s.payment_key = o.payment_key
                    WHERE o.processed_at IS NOT NULL AND p.status = 'CONFIRMED'
                        AND i.status = 'PAID' AND s.result = 'CONFIRMED' AND s.amount = i.amount
                    """).query(Integer.class).single();
            if (processed == 0) {
                Thread.sleep(Duration.ofMillis(50));
            }
        } while (processed == 0 && Instant.now().isBefore(deadline));
        assertThat(processed).isEqualTo(1);
        when(clock.instant()).thenReturn(NOW.plusSeconds(3600));
        HttpResponse<String> replay = recordExit(session);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(responses.getFirst().body());
    }

    @Test
    void rollsBackExitAndBillingIfTheOutboxWriteFails() throws Exception {
        UUID reservation = assertCreated(post(VALID_REQUEST));
        String session = assertEntered(enter(reservation), reservation, "A", "A").get("sessionId").stringValue();
        when(clock.instant()).thenReturn(NOW.plusSeconds(900));
        jdbc.sql("""
                ALTER TABLE payment_outbox ADD CONSTRAINT reject_test_payment CHECK (false)
                """).update();
        try {
            assertStorageFailure(recordExit(session));
            assertThat(jdbc.sql("SELECT count(*) FROM parking_sessions WHERE exited_at IS NULL")
                    .query(Long.class).single()).isEqualTo(1);
            assertBillingRecordCounts(0);
        } finally {
            jdbc.sql("ALTER TABLE payment_outbox DROP CONSTRAINT reject_test_payment").update();
        }
        assertThat(recordExit(session).statusCode()).isEqualTo(201);
        assertBillingRecordCounts(1);
    }

    @Test
    void rejectsCancellationAfterEntryAndCanStillExtendTheReservation() throws Exception {
        Reservation original = seedReservation("2030-01-01T09:00:00Z", "2030-01-01T11:00:00Z");
        assertEntered(enter(original.id()), original.id(), "A", "A");

        assertError(cancel(original.id().toString()), 409, "reservation_already_used");
        assertExtended(extend(original.id(), "2030-01-01T11:15:00Z"), original,
                Instant.parse("2030-01-01T11:15:00Z"));
        assertThat(sessionCount()).isEqualTo(1);
        assertThat(booking.findReservation(original.id()).orElseThrow().cancelled()).isFalse();
    }

    @Test
    void answersRepeatedEntryFromAFreshApplicationContext() throws Exception {
        UUID id = assertCreated(post(VALID_REQUEST));
        JsonNode original = assertEntered(enter(id), id, "A", "A");

        try (var restarted = new SpringApplicationBuilder(CoolParkingApplication.class)
                .profiles("booking").run("--server.port=0", "--server.address=127.0.0.1",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword())) {
            int restartedPort = restarted.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
            HttpResponse<String> repeat = send(restartedPort, "POST", "/reservations/" + id + "/entry",
                    HttpRequest.BodyPublishers.noBody());
            assertThat(repeat.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(repeat.body())).isEqualTo(original);
        }
        assertThat(sessionCount()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void serializesCancellationWithFirstEntry(boolean entryFirst) throws Exception {
        UUID id = assertCreated(post(VALID_REQUEST));
        List<HttpResponse<String>> responses = orderedRace("A", entryFirst, () -> enter(id),
                () -> cancel(id.toString()));

        if (entryFirst) {
            assertEntered(responses.getFirst(), id, "A", "A");
            assertError(responses.getLast(), 409, "reservation_already_used");
            assertThat(booking.findReservation(id).orElseThrow().cancelled()).isFalse();
            assertThat(sessionCount()).isEqualTo(1);
        } else {
            assertError(responses.getFirst(), 409, "reservation_cancelled");
            assertCancelled(responses.getLast());
            assertCancelled(cancel(id.toString()));
            assertThat(booking.findReservation(id).orElseThrow().cancelled()).isTrue();
            assertThat(sessionCount()).isZero();
        }
    }

    @Test
    void choosesOnlyTheFreeCompatibleSpotForTheRemainderAndPreservesPlannedDates() throws Exception {
        addSpot("B-occupied", 5000, "Type2");
        addSpot("C-too-small", 4999, "Type2");
        addSpot("D-conflict", 5000, "Type2");
        addSpot("E-replacement", 5000, "Type2");
        occupyBeforeEntry("A");
        occupyBeforeEntry("B-occupied");
        var original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T12:00:00Z");
        seedReservation("D-conflict", "2030-01-01T11:30:00Z", "2030-01-01T13:00:00Z");
        seedReservation("E-replacement", "2030-01-01T09:00:00Z", "2030-01-01T10:15:00.123456Z");
        seedReservation("E-replacement", "2030-01-01T12:00:00Z", "2030-01-01T13:00:00Z");
        when(clock.instant()).thenReturn(Instant.parse("2030-01-01T10:15:00.123456789Z"));

        JsonNode entry = assertEntered(enter(original.id()), original.id(), "A", "E-replacement");
        assertThat(entry.get("enteredAt").stringValue()).isEqualTo("2030-01-01T10:15:00.123456Z");
        assertThat(entry.get("assignmentReason").stringValue()).isEqualTo("reserved_spot_occupied");
        assertThat(booking.findReservation(original.id()).orElseThrow().period()).isEqualTo(original.period());
        assertThat(jdbc.sql("SELECT lower(assignment_period) FROM reservations WHERE id = :id")
                .param("id", original.id()).query(OffsetDateTime.class).single().toInstant())
                .isEqualTo(Instant.parse("2030-01-01T10:15:00.123456Z"));
        HttpResponse<String> repeat = enter(original.id());
        assertThat(repeat.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(repeat.body())).isEqualTo(entry);
        assertCreated(post(requestFor("A", "2030-01-01T10:16:00Z", "2030-01-01T12:00:00Z")));
        assertThat(sessionCount()).isEqualTo(3);
    }

    @Test
    void reportsNoReplacementAndPreservesTheReservation() throws Exception {
        occupyBeforeEntry("A");
        UUID id = assertCreated(post(VALID_REQUEST));
        Reservation original = booking.findReservation(id).orElseThrow();

        assertNoReplacement(enter(id), "A");

        assertThat(booking.findReservation(id)).contains(original);
        assertThat(sessionCount()).isEqualTo(1);
    }

    @Test
    void extendsOnTheReplacementSpotUpToTheNextReservation() throws Exception {
        addSpot("C", 5000, "Type2");
        occupyBeforeEntry("A");
        var original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T12:00:00Z");
        seedReservation("C", "2030-01-01T12:15:00Z", "2030-01-01T13:00:00Z");
        assertEntered(enter(original.id()), original.id(), "A", "C");
        var moved = booking.findReservation(original.id()).orElseThrow();

        assertExtended(extend(original.id(), "2030-01-01T12:15:00Z"), moved,
                Instant.parse("2030-01-01T12:15:00Z"));
        assertError(extend(original.id(), "2030-01-01T12:16:00Z"), 409, "reservation_conflict");
        assertThat(booking.findReservation(original.id()).orElseThrow().period())
                .isEqualTo(new TimeWindow(original.period().start(), Instant.parse("2030-01-01T12:15:00Z")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void handlesCompetingEntriesWithOrWithoutAnotherCandidate(boolean anotherCandidate) throws Exception {
        addSpot("B-original", 5000, "Type2");
        addSpot("C", 5000, "Type2");
        if (anotherCandidate) {
            addSpot("D", 5000, "Type2");
        }
        occupyBeforeEntry("A");
        occupyBeforeEntry("B-original");
        var first = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T11:00:00Z");
        var second = seedReservation("B-original", "2030-01-01T10:00:00Z", "2030-01-01T11:00:00Z");

        var responses = orderedRace("C", true, () -> enter(first.id()), () -> enter(second.id()));

        assertEntered(responses.getFirst(), first.id(), "A", "C");
        if (anotherCandidate) {
            assertEntered(responses.getLast(), second.id(), "B-original", "D");
            assertThat(sessionCount()).isEqualTo(4);
        } else {
            assertNoReplacement(responses.getLast(), "B-original");
            assertThat(booking.findReservation(second.id())).contains(second);
            assertThat(sessionCount()).isEqualTo(3);
        }
        assertThat(jdbc.sql("SELECT count(*) FROM parking_sessions WHERE spot_id = 'C' AND exited_at IS NULL")
                .query(Long.class).single()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void serializesReplacementWithCreation(boolean entryFirst) throws Exception {
        addSpot("C", 5000, "Type2");
        occupyBeforeEntry("A");
        var original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T12:00:00Z");
        String overlap = requestFor("C", "2030-01-01T11:30:00Z", "2030-01-01T13:00:00Z");

        var responses = orderedRace("C", entryFirst, () -> enter(original.id()), () -> post(overlap));

        if (entryFirst) {
            assertEntered(responses.getFirst(), original.id(), "A", "C");
            assertError(responses.getLast(), 409, "reservation_conflict");
            assertThat(sessionCount()).isEqualTo(2);
        } else {
            assertNoReplacement(responses.getFirst(), "A");
            assertCreated(responses.getLast());
            assertThat(booking.findReservation(original.id())).contains(original);
            assertThat(sessionCount()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void serializesReplacementWithExtension(boolean entryFirst) throws Exception {
        addSpot("C", 5000, "Type2");
        occupyBeforeEntry("A");
        var original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T12:00:00Z");
        seedReservation("C", "2030-01-01T12:00:00Z", "2030-01-01T13:00:00Z");
        String extendedEnd = "2030-01-01T12:15:00Z";

        var responses = orderedRace(entryFirst ? "C" : "A", entryFirst, () -> enter(original.id()),
                () -> extend(original.id(), extendedEnd));

        var saved = booking.findReservation(original.id()).orElseThrow();
        if (entryFirst) {
            assertEntered(responses.getFirst(), original.id(), "A", "C");
            assertError(responses.getLast(), 409, "reservation_conflict");
            assertThat(saved.spot().spotId()).isEqualTo("C");
            assertThat(saved.period()).isEqualTo(original.period());
            assertThat(sessionCount()).isEqualTo(2);
        } else {
            assertNoReplacement(responses.getFirst(), "A");
            assertExtended(responses.getLast(), original, Instant.parse(extendedEnd));
            assertThat(saved.spot()).isEqualTo(original.spot());
            assertThat(saved.period().end()).isEqualTo(Instant.parse(extendedEnd));
            assertThat(sessionCount()).isEqualTo(1);
        }
    }

    @Test
    void rollsBackReassignmentIfSessionInsertFailsAndAllowsRetry() throws Exception {
        addSpot("C", 5000, "Type2");
        occupyBeforeEntry("A");
        var original = seedReservation("2030-01-01T10:00:00Z", "2030-01-01T12:00:00Z");
        jdbc.sql("""
                CREATE FUNCTION reject_test_reassignment() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF EXISTS (SELECT 1 FROM reservations WHERE id = NEW.reservation_id AND spot_id = 'C') THEN
                        RAISE EXCEPTION 'Test session write failure after reassignment';
                    END IF;
                    RETURN NEW;
                END;
                $$
                """).update();
        jdbc.sql("""
                CREATE TRIGGER reject_test_session BEFORE INSERT ON parking_sessions
                FOR EACH ROW EXECUTE FUNCTION reject_test_reassignment()
                """).update();
        try {
            HttpResponse<String> failed = enter(original.id());
            assertStorageFailure(failed);
            assertThat(JSON.readTree(failed.body()).has("sessionId")).isFalse();
            assertThat(booking.findReservation(original.id())).contains(original);
            assertThat(sessionCount()).isEqualTo(1);
        } finally {
            jdbc.sql("DROP TRIGGER reject_test_session ON parking_sessions").update();
            jdbc.sql("DROP FUNCTION reject_test_reassignment()").update();
        }
        JsonNode retry = assertEntered(enter(original.id()), original.id(), "A", "C");
        HttpResponse<String> repeated = enter(original.id());
        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(repeated.body())).isEqualTo(retry);
        assertThat(sessionCount()).isEqualTo(2);
    }

    private void occupyBeforeEntry(String spot) throws Exception {
        Reservation prior = seedReservation(spot, "2030-01-01T09:00:00Z", "2030-01-01T10:00:00Z");
        when(clock.instant()).thenReturn(NOW.minusSeconds(1));
        assertEntered(enter(prior.id()), prior.id(), spot, spot);
        when(clock.instant()).thenReturn(NOW);
    }

    private void addSpot(String id, int length, String connector) {
        jdbc.sql("INSERT INTO parking_spots VALUES (:id, :length, 2000, :connector)")
                .param("id", id).param("length", length).param("connector", connector).update();
    }

    private static String requestFor(String spot, String start, String end) {
        return VALID_REQUEST.replace("\"A\"", "\"" + spot + "\"")
                .replace("2030-01-01T13:00:00+03:00", start).replace("2030-01-01T14:00:00.123456+03:00", end);
    }

    private static void assertNoReplacement(HttpResponse<String> response, String spot) {
        assertError(response, 409, "no_replacement_available");
        assertThat(JSON.readTree(response.body()).get("originalSpotId").stringValue()).isEqualTo(spot);
    }

    private HttpResponse<String> enter(UUID id) throws IOException, InterruptedException {
        return enter(id.toString());
    }

    private HttpResponse<String> enter(String id) throws IOException, InterruptedException {
        return send("POST", "/reservations/" + id + "/entry", HttpRequest.BodyPublishers.noBody());
    }

    private HttpResponse<String> recordExit(String id) throws IOException, InterruptedException {
        return send("POST", "/parking-sessions/" + id + "/exit", HttpRequest.BodyPublishers.noBody());
    }

    private void assertBillingRecordCounts(int expected) {
        assertThat(jdbc.sql("""
                SELECT (SELECT count(*) FROM invoices), (SELECT count(*) FROM payments),
                    (SELECT count(*) FROM payment_outbox)
                """).query((row, index) -> List.of(row.getInt(1), row.getInt(2), row.getInt(3))).single())
                .containsExactly(expected, expected, expected);
    }

    private static JsonNode assertEntered(HttpResponse<String> response, UUID id, String originalSpot, String spot) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isEqualTo(201);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.size()).isEqualTo(7);
        assertThat(UUID.fromString(body.get("sessionId").stringValue())).isNotNull();
        assertThat(body.get("reservationId").stringValue()).isEqualTo(id.toString());
        assertThat(body.get("originalSpotId").stringValue()).isEqualTo(originalSpot);
        assertThat(body.get("spotId").stringValue()).isEqualTo(spot);
        return body;
    }

    private HttpResponse<String> post(String body) throws IOException, InterruptedException {
        return send("POST", "/reservations", HttpRequest.BodyPublishers.ofString(body));
    }

    private HttpResponse<String> extend(UUID id, String end) throws IOException, InterruptedException {
        return putEnd(id.toString(), "{\"end\":\"" + end + "\"}");
    }

    private HttpResponse<String> putEnd(String id, String body) throws IOException, InterruptedException {
        return send("PUT", "/reservations/" + id + "/end", HttpRequest.BodyPublishers.ofString(body));
    }

    private HttpResponse<String> cancel(String id) throws IOException, InterruptedException {
        return send("DELETE", "/reservations/" + id, HttpRequest.BodyPublishers.noBody());
    }

    private HttpResponse<String> send(String method, String path, HttpRequest.BodyPublisher body)
            throws IOException, InterruptedException {
        return send(port, method, path, body);
    }

    private static HttpResponse<String> send(int port, String method, String path, HttpRequest.BodyPublisher body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .method(method, body)
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private Reservation seedReservation(String start, String end) {
        return seedReservation("A", start, end);
    }

    private Reservation seedReservation(String spot, String start, String end) {
        TimeWindow period = new TimeWindow(Instant.parse(start), Instant.parse(end));
        BookingService earlierBooking = new BookingService(jdbc, transactions, Clock.fixed(period.start(), ZoneOffset.UTC));
        return earlierBooking.reserve(new SpotRequest(spot, new Vehicle(5000, 2000), "Type2"), period);
    }

    private List<HttpResponse<String>> race(Callable<HttpResponse<String>> first, Callable<HttpResponse<String>> second)
            throws Exception {
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<String>>> attempts = new ArrayList<>();
            fixtures.synchronizeReservationsForSpot(transactions, "A", () -> {
                attempts.add(workers.submit(first));
                attempts.add(workers.submit(second));
            });
            return List.of(attempts.getFirst().get(15, TimeUnit.SECONDS), attempts.getLast().get(15, TimeUnit.SECONDS));
        }
    }

    private List<HttpResponse<String>> orderedRace(String lockedSpot, boolean firstWins,
                                                   Callable<HttpResponse<String>> first,
                                                   Callable<HttpResponse<String>> second) throws Exception {
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<String>>> attempts = new ArrayList<>();
            fixtures.synchronizeReservationsForSpot(transactions, lockedSpot, () -> {
                attempts.add(workers.submit(firstWins ? first : second));
                fixtures.awaitWaitingTransactions(1);
                attempts.add(workers.submit(firstWins ? second : first));
            });
            HttpResponse<String> earliest = attempts.getFirst().get(15, TimeUnit.SECONDS);
            HttpResponse<String> latest = attempts.getLast().get(15, TimeUnit.SECONDS);
            return firstWins ? List.of(earliest, latest) : List.of(latest, earliest);
        }
    }

    private String reservationVersion(UUID id) {
        return jdbc.sql("SELECT xmin::text FROM reservations WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    private static JsonNode assertExtended(HttpResponse<String> response, Reservation reservation, Instant end) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.size()).isEqualTo(4);
        assertThat(body.get("reservationId").stringValue()).isEqualTo(reservation.id().toString());
        assertThat(body.get("spotId").stringValue()).isEqualTo(reservation.spot().spotId());
        assertThat(body.get("start").stringValue()).isEqualTo(reservation.period().start().toString());
        assertThat(body.get("end").stringValue()).isEqualTo(end.toString());
        return body;
    }

    private static void assertError(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isEqualTo(status);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("code").stringValue()).isEqualTo(code);
        assertThat(body.has("reservationId")).isFalse();
    }

    private static void assertCancelled(HttpResponse<String> response) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
    }

    private static UUID assertCreated(HttpResponse<String> response) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isEqualTo(201);
        return UUID.fromString(JSON.readTree(response.body()).get("reservationId").stringValue());
    }

    private static void assertStorageFailure(HttpResponse<String> response) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isBetween(500, 599);
        assertThat(JSON.readTree(response.body()).has("reservationId")).isFalse();
    }

    private long reservationCount() {
        return jdbc.sql("SELECT count(*) FROM reservations").query(Long.class).single();
    }

    private long sessionCount() {
        return jdbc.sql("SELECT count(*) FROM parking_sessions").query(Long.class).single();
    }
}
