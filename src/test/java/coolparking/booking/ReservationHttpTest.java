package coolparking.booking;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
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

@SpringBootTest(webEnvironment = RANDOM_PORT, properties = "server.address=127.0.0.1")
@ActiveProfiles("booking")
@Testcontainers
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
        jdbc.sql("TRUNCATE reservations, parking_spots").update();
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
        TimeWindow period = new TimeWindow(Instant.parse(start), Instant.parse(end));
        BookingService earlierBooking = new BookingService(jdbc, transactions, Clock.fixed(period.start(), ZoneOffset.UTC));
        return earlierBooking.reserve(new SpotRequest("A", new Vehicle(5000, 2000), "Type2"), period);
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
}
