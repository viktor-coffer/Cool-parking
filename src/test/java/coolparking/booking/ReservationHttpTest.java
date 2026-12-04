package coolparking.booking;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

@SpringBootTest(webEnvironment = RANDOM_PORT, properties = "server.address=127.0.0.1")
@ActiveProfiles("booking")
@Import(BookingDatabaseTest.FixedClockConfiguration.class)
@Testcontainers
class ReservationHttpTest {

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

    @BeforeEach
    void seedSpots() {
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
    void reportsDatabaseConflictForOneOfTwoConcurrentRequests() throws Exception {
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        List<Future<HttpResponse<String>>> attempts = new ArrayList<>();

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            fixtures.synchronizeReservationsForSpot(transactions, "A", () -> {
                attempts.add(workers.submit(() -> post(VALID_REQUEST)));
                attempts.add(workers.submit(() -> post(VALID_REQUEST)));
            });
            List<HttpResponse<String>> responses = List.of(attempts.getFirst().get(15, TimeUnit.SECONDS),
                    attempts.getLast().get(15, TimeUnit.SECONDS));

            assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
            for (HttpResponse<String> response : responses) {
                if (response.statusCode() == 409) {
                    assertError(response, 409, "reservation_conflict");
                } else {
                    UUID id = UUID.fromString(JSON.readTree(response.body()).get("reservationId").stringValue());
                    assertThat(booking.findReservation(id)).isPresent();
                }
            }
        }
        assertThat(reservationCount()).isEqualTo(1);
    }

    @Test
    void reportsServerErrorWithoutReservationIdWhenCommitFails() throws Exception {
        BookingDatabaseFixtures fixtures = new BookingDatabaseFixtures(jdbc);
        fixtures.failAtCommit();
        try {
            HttpResponse<String> failed = post(VALID_REQUEST);

            assertThat(failed.statusCode()).isBetween(500, 599);
            assertThat(JSON.readTree(failed.body()).has("reservationId")).isFalse();
            assertThat(reservationCount()).isZero();
        } finally {
            fixtures.restoreCommits();
        }

        assertThat(post(VALID_REQUEST).statusCode()).isEqualTo(201);
        assertThat(reservationCount()).isEqualTo(1);
    }

    private HttpResponse<String> post(String body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/reservations"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static void assertError(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isEqualTo(status);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("code").stringValue()).isEqualTo(code);
        assertThat(body.has("reservationId")).isFalse();
    }

    private long reservationCount() {
        return jdbc.sql("SELECT count(*) FROM reservations").query(Long.class).single();
    }
}
